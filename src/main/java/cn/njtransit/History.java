package cn.njtransit;

import static cn.njtransit.Model.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.annotation.PreDestroy;
import java.io.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.*;
import org.springframework.stereotype.Component;

/** One row per ten-minute bucket. Only the current hour-specific series is queried.
 * Published daily aggregates are immutable. Readers never wait for storage I/O. */
@Component
class History implements AutoCloseable {
    private static final org.slf4j.Logger LOG=LoggerFactory.getLogger(History.class);
    record Sample(Instant at,String kind,String line,String from,String to,String direction,int seconds) {
        long bucket() { return Math.floorDiv(at.getEpochSecond(),600); }
    }
    record Estimate(int seconds,int days,int snapshots) {}
    private record Series(String kind,String line,String from,String to,String direction,int hour,String group) {}
    private record Unique(Series series,long bucket) {}
    private record Day(List<Sample> rows,int median) {
        static Day of(List<Sample> rows) {
            return new Day(List.copyOf(rows),History.median(rows.stream().map(Sample::seconds).toList()));
        }
        boolean has(long bucket) { return rows.stream().anyMatch(r->r.bucket()==bucket); }
    }

    private final ConcurrentMap<Series,ConcurrentNavigableMap<LocalDate,Day>> index=new ConcurrentHashMap<>();
    private final ReentrantLock writer=new ReentrantLock();
    private final ThreadPoolExecutor queue=new ThreadPoolExecutor(1,1,10,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(128),Thread.ofPlatform().daemon().name("observation-writer").factory());
    private final ObservationStore store;
    private final MeterRegistry metrics;
    private final Clock clock;
    private LocalDate lastCleanup;

    History(ObjectMapper json,String path) {
        this(new JsonlStore(json,path),new SimpleMeterRegistry(),null);
    }

    @Autowired
    History(ObjectMapper json,MeterRegistry metrics,Clock clock,
            @Value("${transit.history-file:data/observations.jsonl}") String path,
            @Value("${transit.mysql-url:}") String url,
            @Value("${transit.mysql-user:}") String user,
            @Value("${transit.mysql-password:}") String password,
            @Value("${transit.import-jsonl:false}") boolean migrate,
            @Value("${transit.demo:false}") boolean demo) {
        this(demo ? new ObservationStore() {
            public void restore(Instant oldest,java.util.function.Consumer<Sample> accept) {}
            public List<Sample> append(List<Sample> batch) { return List.of(); }
        } : open(json,path,url,user,password,migrate),metrics,clock);
    }

    private static ObservationStore open(ObjectMapper json,String path,String url,String user,String password,boolean migrate) {
        var local=new JsonlStore(json,path);
        if(url.isBlank())return local;
        var mysql=new MySqlStore(url,user,password);
        if(migrate) {
            try { mysql.importFrom(local); }
            catch(IOException|RuntimeException e) { mysql.close(); throw new IllegalStateException("迁移历史观测失败",e); }
        }
        return mysql;
    }

    History(ObservationStore store,MeterRegistry metrics,Clock clock) {
        this.store=store;
        this.metrics=metrics;
        this.clock=clock;
        queue.allowCoreThreadTimeOut(true);
        metrics.gauge("transit.history.queued",queue.getQueue(),Collection::size);
        try {
            store.restore(clock==null?Instant.MIN:clock.instant().minus(Duration.ofDays(730)),this::publish);
        } catch(IOException|RuntimeException e) {
            store.close();
            throw new IllegalStateException("读取历史观测失败",e);
        }
    }

    static boolean valid(Sample r) {
        return r!=null && r.at()!=null && r.kind()!=null && Set.of("wait","ride","headway").contains(r.kind())
                && r.seconds()>=0 && r.seconds()<=10800 && r.line()!=null && r.from()!=null
                && r.to()!=null && r.direction()!=null;
    }

    private static Series key(Sample r,ZonedDateTime t) {
        return new Series(r.kind(),r.line(),r.from(),r.kind().equals("ride")?r.to():"",r.direction(),
                t.getHour(),TravelDay.of(t.toLocalDate()).sampleGroup());
    }

    private void publish(Sample r) {
        var t=r.at().atZone(Planner.ZONE);
        var series=index.computeIfAbsent(key(r,t),k->new ConcurrentSkipListMap<>());
        var old=series.get(t.toLocalDate());
        if(old!=null && old.has(r.bucket()))return;
        var rows=new ArrayList<Sample>(6);
        if(old!=null)rows.addAll(old.rows());
        rows.add(r);
        series.put(t.toLocalDate(),Day.of(rows));
    }

    void submit(List<Sample> batch) {
        if(batch.isEmpty())return;
        var copy=List.copyOf(batch);
        try { queue.execute(()->recordBatch(copy)); }
        catch(RejectedExecutionException e) { metrics.counter("transit.history.dropped").increment(copy.size()); }
    }

    void record(Sample sample) { recordBatch(List.of(sample)); }

    private void recordBatch(List<Sample> samples) {
        writer.lock();
        try {
            var fresh=new LinkedHashMap<Unique,Sample>();
            for(var r:samples) {
                if(!valid(r))continue;
                var t=r.at().atZone(Planner.ZONE);
                var key=key(r,t);
                var series=index.get(key);
                var day=series==null?null:series.get(t.toLocalDate());
                if(day==null || !day.has(r.bucket()))fresh.putIfAbsent(new Unique(key,r.bucket()),r);
            }
            if(!fresh.isEmpty())store.append(List.copyOf(fresh.values())).forEach(this::publish);
            if(clock!=null) {
                var today=clock.instant().atZone(Planner.ZONE).toLocalDate();
                if(!today.equals(lastCleanup)) {
                    index.values().forEach(s->s.headMap(today.minusDays(730)).clear());
                    index.values().removeIf(Map::isEmpty);
                    lastCleanup=today;
                }
            }
        } catch(IOException|RuntimeException e) {
            metrics.counter("transit.history.failed").increment();
            LOG.warn("未能保存本批交通观测",e);
        } finally { writer.unlock(); }
    }

    Optional<Estimate> estimate(String kind,Leg leg,Instant time,Instant cutoff) {
        var at=time.atZone(Planner.ZONE);
        var group=TravelDay.of(at.toLocalDate());
        var series=index.get(new Series(kind,leg.line(),leg.from(),kind.equals("ride")?leg.to():"",
                leg.direction(),at.getHour(),group.sampleGroup()));
        if(series==null)return Optional.empty();
        var oldest=cutoff.minus(Duration.ofDays(group.holiday()?730:180));
        var start=oldest.atZone(Planner.ZONE).toLocalDate();
        var end=cutoff.atZone(Planner.ZONE).toLocalDate();
        int count=0;
        var medians=new ArrayList<Integer>();
        for(var item:series.subMap(start,true,end,true).entrySet()) {
            var day=item.getValue();
            if(item.getKey().equals(start) || item.getKey().equals(end)) {
                var eligible=day.rows.stream().filter(r->r.at().isBefore(cutoff)&&!r.at().isBefore(oldest))
                        .map(Sample::seconds).toList();
                if(eligible.isEmpty()) continue;
                count+=eligible.size();
                medians.add(median(eligible));
            } else {
                medians.add(day.median);
                count+=day.rows.size();
            }
        }
        if(medians.size()<3)return Optional.empty();
        return Optional.of(new Estimate(median(medians),medians.size(),count));
    }

    private static int median(List<Integer> input) {
        var sorted=input.stream().mapToInt(Integer::intValue).sorted().toArray();
        return (sorted[(sorted.length-1)/2]+sorted[sorted.length/2])/2;
    }

    @Override @PreDestroy public void close() {
        queue.close();
        store.close();
    }
}
