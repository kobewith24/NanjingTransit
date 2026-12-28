package cn.njtransit;

import static cn.njtransit.Model.*;
import jakarta.annotation.PreDestroy;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;

@Service
class TransitService {
    private final Forecast forecast;
    private final LocalNetwork local;
    private final History history;
    private final Amap amap;
    private final Feeds feeds;
    private final Clock clock;
    private final boolean traffic;
    private final ExecutorService io = Executors.newVirtualThreadPerTaskExecutor();
    private MeterRegistry metrics = new SimpleMeterRegistry();
    @Autowired private CalendarStore calendars;
    @Autowired private RailService railway;
    @Value("${transit.demo:false}") private boolean demo;
    private long budgetMillis=4500;
    private Semaphore cpu=new Semaphore(Math.clamp(Runtime.getRuntime().availableProcessors()/2,1,4));

    @Autowired
    void configure(MeterRegistry registry, @Value("${transit.live-budget-ms:4500}") long budget,
                   @Value("${transit.search-concurrency:0}") int concurrency) {
        if(budget<1 || budget>60000 || concurrency<0)throw new IllegalArgumentException("查询预算或并发数无效");
        metrics=registry;
        budgetMillis=budget;
        if(concurrency>0)cpu=new Semaphore(concurrency);
    }

    List<Candidate> search(String start,String end,int maxWalk,Instant when,Forecast model,
                                   Set<String> notes,String preference,CoachCalendar calendar,RailTimetable rail,
                                   boolean railOnly) {
        return search(start,end,maxWalk,when,model,notes,preference,calendar,rail,railOnly,new Taxi.Request("off"));
    }

    List<Candidate> search(String start,String end,int maxWalk,Instant when,Forecast model,
                           Set<String> notes,String preference,CoachCalendar calendar,RailTimetable rail,
                           boolean railOnly,Taxi.Request taxi) {
        if(!cpu.tryAcquire()) {
            metrics.counter("transit.search.rejected").increment();
            throw new SearchBusy();
        }
        try {
            var result=metrics.timer("transit.search.duration","mode",model==null?"live":"forecast")
                    .record(()->local.routes(start,end,maxWalk,when,model,notes,preference,calendar,rail,railOnly,taxi));
            metrics.summary("transit.search.candidates").record(result.size());
            return result;
        } finally { cpu.release(); }
    }

    TransitService(Amap amap, Feeds feeds, Clock clock,@Value("${transit.traffic}") boolean traffic,Forecast forecast,LocalNetwork local,History history) {
        this.forecast=forecast; this.local=local; this.history=history;
        this.amap=amap; this.feeds=feeds; this.clock=clock; this.traffic=traffic;
    }
    @PreDestroy void close() { io.shutdownNow(); }

    RailService.Schedule trains(String origin,String destination,String day) {
        Instant now=clock.instant();
        LocalDate date;
        try { date=day.isBlank()?now.atZone(Planner.ZONE).toLocalDate():LocalDate.parse(day); }
        catch(DateTimeException ex) { throw new IllegalArgumentException("乘车日期格式应为 YYYY-MM-DD"); }
        var notes=new LinkedHashSet<String>();
        try(var budget=new LiveQuery(io,budgetMillis,notes)) {
            return railway.schedule(origin,destination,date,now,budget,notes);
        }
    }

    private RailTimetable trainsFor(String start,String end,String policy,LocalDate day,Instant observed,
                                    Set<String> notes,LiveQuery live) {
        if(railway==null || policy.equals("off"))return RailTimetable.EMPTY;
        if(!local.crossCityIfKnown(start,end)) {
            if(policy.equals("only"))throw new IllegalArgumentException("国铁方案需要两个可定位的跨市地点");
            return RailTimetable.EMPTY;
        }
        var key=local.railKey(start,end,day);
        if(live!=null)return railway.find(key,observed,live,notes).table();
        try(var budget=new LiveQuery(io,budgetMillis,notes)) {
            return railway.find(key,observed,budget,notes).table();
        }
    }

    Result plan(String start,String end,String mode,String departure,int maxWalk,String preference) {
        return plan(start,end,mode,departure,maxWalk,preference,"auto");
    }

    Result plan(String start,String end,String mode,String departure,int maxWalk,String preference,String policy) {
        return plan(start,end,mode,departure,maxWalk,preference,policy,Planner.Limits.NONE);
    }

    Result plan(String start,String end,String mode,String departure,int maxWalk,String preference,String policy,
                Planner.Limits limits) {
        return plan(start,end,mode,departure,maxWalk,preference,policy,limits,"off");
    }

    Result plan(String start,String end,String mode,String departure,int maxWalk,String preference,String policy,
                Planner.Limits limits,String taxiPolicy) {
        var taxi=new Taxi.Request(taxiPolicy);
        if(!Set.of("auto","only","off").contains(policy))throw new IllegalArgumentException("铁路偏好无效");
        if (start.isBlank() || end.isBlank() || start.length()>80 || end.length()>80 || start.equals(end))
            throw new IllegalArgumentException("请输入两个不同的区域内地点，每个最多 80 个字符");
        if (maxWalk<0 || maxWalk>50000 || !Set.of("fast","walk","transfers").contains(preference))
            throw new IllegalArgumentException("步行上限或排序方式无效");
        if (!Set.of("live","forecast","morning").contains(mode)) throw new IllegalArgumentException("查询模式无效");
        if(demo && mode.equals("live")) throw new IllegalArgumentException("历史演示模式仅支持指定时间预测");
        var notes=new LinkedHashSet<String>();
        if(demo) notes.add("历史演示 · 使用内置班表，不代表当前运营情况。");
        Instant observed=clock.instant();
        var calendar=calendars==null?Coaches.calendar:calendars.snapshot();
        if (mode.equals("morning")) return morning(start,end,maxWalk,preference,departure,observed,calendar,policy,limits,taxi);
        if(mode.equals("forecast") || !amap.configured())
            notes.add("本地公交以 2025 年站序为底，叠加已核对的 2026 年运营变更、公交班表及分季规则。跨市行程最多 9 段乘车，按所选交通方式比较。跨界公交使用归档城市的路况，低频线路、临时停运及末班衔接请向运营方核实。");
        if (mode.equals("forecast")) {
            Instant when;
            try { when=LocalDateTime.parse(departure).atZone(Planner.ZONE).toInstant(); }
            catch(DateTimeException e){ throw new IllegalArgumentException("请选择当地出发日期和时间"); }
            if (when.isBefore(observed.minusSeconds(60))) throw new IllegalArgumentException("预测出发时间应为现在或未来");
            limits.validate(when);
            var trains=trainsFor(start,end,policy,when.atZone(Planner.ZONE).toLocalDate(),observed,notes,null);
            var candidates=search(start,end,maxWalk,when,forecast,notes,preference,calendar,trains,policy.equals("only"),taxi);
            var options=Planner.rank(candidates,when,Map.of(),Map.of(),maxWalk,preference,forecast,observed,false,calendar,limits);
            notes.add("公交线路历史不足时，南京、扬州、镇江、常州分别采用本市 2026 年 11 月 26 日至 12 月 6 日及 2025 年同期道路指数。滁州、马鞍山、宣城缺少分时指数，按基础车程估算。");
            notes.add("南京地铁按站点和方向核对常规首末班，日间按分时班距估算候车。节假日调整、临时加班车和排队时间请另行核实。");
            notes.add("公交按同线路、同方向、同站点、同小时匹配至少 3 个工作日、周末或同名节日的观测。假期缺样时借用周末路况，地铁用平峰班距。");
            notes.add("地面步行按 OSM 路网计算。站内通道和接路距离为估算，未计信号灯等待。首尾接驳不足 50 米忽略，换乘时间照计。");
            if(options.isEmpty()) notes.add("现有线网与班表中未找到满足全部条件的路线，跨市接驳记录可能不完整。");
            return new Result("forecast",when,start,end,options,List.copyOf(notes));
        }
        try (var live=new LiveQuery(io,budgetMillis,notes)) {
            limits.validate(observed);
            return realtime(start,end,maxWalk,preference,observed,notes,live,calendar,policy,limits,taxi);
        }
    }

    private Result realtime(String start,String end,int maxWalk,String preference,Instant observed,
                            Set<String> notes,LiveQuery live,CoachCalendar calendar,String policy,Planner.Limits limits,Taxi.Request taxi) {
        List<Candidate> candidates=List.of();
        boolean onlineRoutes=!policy.equals("only") && amap.configured() && !local.requiresLocal(start) && !local.requiresLocal(end)
                && !local.crossCityIfKnown(start,end);
        if(onlineRoutes) {
            if(taxi.enabled())notes.add("打车仅用于跨市列车或城际客车接驳。同城行程沿用公共交通。");
            try { candidates=cityRoutes(start,end,notes,live); }
            catch(ProviderError failure) {
                // A bare Amap coordinate is GCJ-02. Never reinterpret it as local WGS84.
                if(!local.canResolve(start) || !local.canResolve(end)) throw failure;
                onlineRoutes=false;
                notes.add("高德暂不可用，已改用本地线网。");
                metrics.counter("transit.live.fallback").increment();
            }
        }
        if(!onlineRoutes) {
            var trains=trainsFor(start,end,policy,observed.atZone(Planner.ZONE).toLocalDate(),observed,notes,live);
            candidates=search(start,end,maxWalk,observed,null,notes,preference,calendar,trains,policy.equals("only"),taxi);
            notes.add("本地线网结合当前公交预报，步行按 OSM 路网计算。站内通道和接路距离为估算，首尾接驳不足 50 米忽略。");
        }
        var arrivals=new HashMap<BusKey,List<Instant>>();
        var roads=new HashMap<Leg,Road>();
        var jobs=new LinkedHashMap<BusKey,Future<List<Instant>>>();
        var roadJobs=new LinkedHashMap<Leg,Future<Road>>();
        var observations=new ArrayList<History.Sample>();
        var busLegs=candidates.stream().flatMap(c -> c.legs().stream()).filter(l -> l.mode()==Mode.BUS && !Coaches.paid(l.line())).distinct().toList();
        var keys=busLegs.stream().map(l -> new BusKey(l.from(),l.line(),l.direction())).distinct().toList();
        int feedLimit=Objects.toString(System.getenv("APIZERO_KEY"),"").isBlank()?5:16;
        if(keys.size()>feedLimit) notes.add("部分候选超出单次实时站点查询预算，使用估算候车。");
        for(var key:keys.stream().limit(feedLimit).toList())
            jobs.put(key,live.submit(()->feeds.arrivals(key,observed)));
        if(traffic && onlineRoutes) {
            if(busLegs.size()>16) notes.add("部分候选超出路况查询预算，沿用路线耗时。");
            for(var leg:busLegs.stream().limit(16).toList())
                roadJobs.put(leg,live.submit(()->feeds.road(leg)));
        }
        for(var key:jobs.keySet()) {
            var times=live.await(jobs.get(key),"公交到站查询失败，相关路线使用估算候车。");
            if(times==null)continue;
            if (!times.isEmpty()) {
                arrivals.put(key,times);
                int wait=Math.toIntExact(Duration.between(observed,times.getFirst()).toSeconds());
                observations.add(new History.Sample(observed,"wait",key.line(),key.station(),"",key.direction(),wait));
                var gaps=new ArrayList<Integer>();
                for (int i=1;i<times.size();i++) {
                    int gap=Math.toIntExact(Duration.between(times.get(i-1),times.get(i)).toSeconds());
                    if(gap>=30 && gap<=3600) gaps.add(gap);
                }
                if(!gaps.isEmpty()) {
                    gaps.sort(Integer::compare);
                    int typical=(gaps.get((gaps.size()-1)/2)+gaps.get(gaps.size()/2))/2;
                    observations.add(new History.Sample(observed,"headway",key.line(),key.station(),"",key.direction(),typical));
                }
            }
            else notes.add("部分公交缺少可匹配的到站预报，候车采用估算。");
        }
        for(var l:roadJobs.keySet()) {
            var road=live.await(roadJobs.get(l),"实时路况不可用，相关路段沿用路线耗时。");
            if(road!=null) {
                roads.put(l,road);
                observations.add(new History.Sample(observed,"ride",l.line(),l.from(),l.to(),l.direction(),road.seconds()));
            } else notes.add("部分路段未匹配到同方向路速，沿用路线耗时。");
        }
        if(live.timedOut()) {
            notes.add("实时数据查询已达时间上限，未返回的预报按班表或估算处理。");
            metrics.counter("transit.live.timeout").increment();
        }
        history.submit(observations);
        if(!keys.isEmpty() && arrivals.isEmpty()) notes.add("本次未取得可用的实时公交班次。公交候车按参考班次或班距估算。");
        if (!traffic || !onlineRoutes) notes.add("独立道路路速未启用。");
        notes.add("公交优先参考可赶上的到站预报和班表，缺少资料时默认候车 6 分钟。");
        if (!onlineRoutes) notes.add("本地地铁按分时班距估算候车，南京地铁按站点和方向核对常规首末班。节假日及临时调整请另行核实。");
        // Start from response-time rather than an already elapsed upstream-fetch instant.
        Instant now=clock.instant();
        var options=Planner.rank(candidates,now,arrivals,roads,maxWalk,preference,null,now,!onlineRoutes,calendar,limits);
        if (options.isEmpty()) notes.add("请检查运营时段、步行上限和点位是否接近已覆盖道路。");
        return new Result("live",now,start,end,options,List.copyOf(notes),onlineRoutes?"GCJ02":"WGS84");
    }

    // Compare absolute arrival times across morning departures while keeping time spent at home
    // outside the journey. All future legs use the local forecast and their own service dates.
    private Result morning(String start,String end,int maxWalk,String preference,String reference,Instant observed,CoachCalendar calendar,String policy,Planner.Limits limits,Taxi.Request taxi) {
        ZonedDateTime requested;
        try { requested=LocalDateTime.parse(reference).atZone(Planner.ZONE); }
        catch(DateTimeException e){ throw new IllegalArgumentException("请选择查询时刻"); }
        var date=requested.getHour()<6 ? requested.toLocalDate() : requested.toLocalDate().plusDays(1);
        var earliest=requested.toInstant().isAfter(observed) ? requested.toInstant() : observed;
        if (date.atTime(9,0).atZone(Planner.ZONE).toInstant().isBefore(earliest))
            throw new IllegalArgumentException("该清晨时段已经过去，请重新查询");
        limits.validate(earliest);
        var railNotes=new LinkedHashSet<String>();
        var trains=trainsFor(start,end,policy,date,observed,railNotes,null);
        Result best=null;
        var compare=Comparator.comparing(Option::arrival).thenComparingInt(Option::transfers);
        if (preference.equals("walk")) compare=Comparator.comparingInt(Option::walkMeters).thenComparing(compare);
        if (preference.equals("transfers")) compare=Comparator.comparingInt(Option::transfers).thenComparing(compare);
        var starts=new TreeSet<Instant>();
        for (int hour=4;hour<=8;hour++) starts.add(date.atTime(hour,30).atZone(Planner.ZONE).toInstant());
        var nextMinute=earliest.truncatedTo(java.time.temporal.ChronoUnit.MINUTES);
        if (nextMinute.isBefore(earliest)) nextMinute=nextMinute.plusSeconds(60);
        if (!nextMinute.isBefore(starts.first()) && !nextMinute.isAfter(starts.last())) starts.add(nextMinute);
        for (var when:starts) {
            if (when.isBefore(earliest)) continue;
            var notes=new LinkedHashSet<>(railNotes);
            var candidates=search(start,end,maxWalk,when,forecast,notes,preference,calendar,trains,policy.equals("only"),taxi);
            var options=Planner.rank(candidates,when,Map.of(),Map.of(),maxWalk,preference,forecast,observed,false,calendar,limits);
            if (options.isEmpty()) continue;
            var first=options.getFirst().steps().stream().filter(s->s.mode()!=Mode.WALK).findFirst();
            if (first.isPresent()) {
                int buffer=first.get().railConnection()!=null?first.get().railConnection().entrySeconds()+60:
                        Coaches.paid(first.get().line()) ? Coaches.ENTRY_SECONDS+60 : 300;
                int shift=first.get().waitSeconds()-buffer;
                if (shift>=60) {
                    var later=when.plusSeconds(shift/60*60);
                    if (later.atZone(Planner.ZONE).getHour() >= 9) continue;
                    var adjusted=Planner.rank(candidates,later,Map.of(),Map.of(),maxWalk,preference,forecast,observed,false,calendar,limits);
                    if (!adjusted.isEmpty() && compare.compare(adjusted.getFirst(),options.getFirst())<=0) {
                        when=later;
                        options=adjusted;
                    }
                }
            }
            if (best==null || compare.compare(options.getFirst(),best.routes().getFirst())<0
                    || compare.compare(options.getFirst(),best.routes().getFirst())==0 && when.isAfter(best.asOf())) {
                notes.add("清晨方案按出发日班表和预测车程计算。行程从离开起点开始，城际车票余量需核对。");
                best=new Result("forecast",when,start,end,options,List.copyOf(notes));
            }
            if (best!=null && preference.equals("fast") && !when.isBefore(best.routes().getFirst().arrival())) break;
        }
        if(best!=null)return best;
        railNotes.add("清晨搜索时段内也没有找到符合条件的路线。");
        return new Result("forecast",date.atTime(8,30).atZone(Planner.ZONE).toInstant(),
                start,end,List.of(),List.copyOf(railNotes));
    }

    private List<Candidate> cityRoutes(String start,String end,Set<String> notes,LiveQuery live) {
        var begin=live.submit(()->amap.locate(start));
        var finish=live.submit(()->amap.locate(end));
        var a=live.await(begin,"起点定位失败");
        var b=live.await(finish,"终点定位失败");
        if(a==null || b==null) throw new ProviderError("高德定位服务暂不可用");
        var queries=Stream.of("0","2","3").map(s->live.submit(()->amap.transit(a,b,start,end,s))).toList();
        var walk=live.submit(()->amap.walking(a,b,start,end));
        List<Candidate> all=new ArrayList<>();
        int successes=0;
        for(var q:queries) {
            var paths=live.await(q,"部分公交策略未返回结果。");
            if(paths!=null) {successes++; all.addAll(paths);}
        }
        var path=live.await(walk,"步行路线暂不可用。");
        if(path!=null) all.add(path);
        if(successes==0 && (path==null || (local.canResolve(start) && local.canResolve(end))))
            throw new ProviderError("高德公交路线暂不可用");
        return all;
    }
}
class SearchBusy extends RuntimeException {
    SearchBusy(){ super("当前路线计算繁忙，请稍后重试"); }
}
class MissingKey extends RuntimeException {
    MissingKey(String msg) { super(msg); }
}
