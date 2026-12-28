package cn.njtransit;

import java.io.IOException;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Consumer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;
import static cn.njtransit.Model.*;
import static cn.njtransit.Planner.ZONE;

/** Pin one calendar, one observation cutoff, and at most one exact rail run per search. */
@Component
final class ConnectionSearch {
    private final TransitService service;
    private final LocalNetwork network;
    private final CalendarStore calendars;
    private final Forecast normal,archive;
    private final History empty;
    private final SimpleMeterRegistry isolated=new SimpleMeterRegistry();

    ConnectionSearch(TransitService service,LocalNetwork network,CalendarStore calendars,
                     Forecast forecast) throws IOException {
        this.service=service; this.network=network; this.calendars=calendars; normal=forecast;
        empty=new History(new ObservationStore() {
            public void restore(Instant since,Consumer<History.Sample> receiver) {}
            public List<History.Sample> append(List<History.Sample> batch) { return List.of(); }
        },isolated,null);
        archive=new Forecast(empty);
    }
    @PreDestroy void close(){empty.close();isolated.close();}

    record Snapshot(Forecast forecast,Instant asOf,CoachCalendar calendar,boolean replay) {}
    Snapshot snapshot(boolean replay,Instant asOf){
        return new Snapshot(replay?archive:normal,asOf,replay?Coaches.calendar:calendars.snapshot(),replay);
    }

    String resolve(String place) {
        if(network.canResolve(place))return place;
        if(place.startsWith("南京") && place.length()>2 && network.canResolve(place.substring(2)))return place.substring(2);
        String full=place.replace('(','（').replace(')','）');
        if(network.canResolve(full))return full;
        if(!network.suggestions(full).isEmpty())
            throw new IllegalArgumentException("「"+place+"」不够明确，请从下拉建议选择准确站点。");
        throw new IllegalArgumentException("未找到「"+place+"」，请改用附近车站或从地图取点。");
    }

    record Query(String origin,String destination,int walk,Integer transfers,RailTimetable pinned,Snapshot snapshot,
                 Taxi.Request taxi,LocalDateTime deadline,int delaySeconds) {
        boolean booked(){return pinned!=null;}
    }
    record Run(Result result,List<Candidate> candidates,Option ordinary) {
        boolean found(){return !result.routes().isEmpty();}
        Option first(){return result.routes().getFirst();}
    }

    static Instant instant(LocalDateTime dt) { return dt.atZone(ZONE).toInstant(); }
    static LocalDateTime local(Instant t) { return LocalDateTime.ofInstant(t,ZONE); }

    private record Evaluation(List<Option> options,Option ordinary) {}

    private List<Option> rank(Query q,List<Candidate> candidates,Instant start) {
        var snap=q.snapshot();
        return Planner.rankGroup(candidates,start,Map.of(),Map.of(),q.walk(),"fast",
                snap.forecast(),snap.asOf(),false,snap.calendar(),new Planner.Limits(null,q.transfers()));
    }

    private static int entryShortfall(Query q,Option option) {
        if(!q.booked())return 0;
        var rail=option.steps().stream().filter(s->s.mode()==Mode.RAIL).findFirst().orElseThrow();
        return Math.max(0,q.delaySeconds-rail.railConnection().spareSeconds());
    }

    private static long late(Query q,Option option) {
        if(q.deadline==null)return 0;
        return Math.max(0,Duration.between(instant(q.deadline),option.arrival()).getSeconds());
    }

    // The same ticket can have a cheap public route and a faster station
    // connection. Compare the four combinations before deduplicating a train.
    private Evaluation evaluate(Query q,List<Candidate> candidates,LocalDateTime start) {
        Instant when=instant(start);
        if(!q.taxi.enabled() || candidates.stream().noneMatch(Taxi::usesCar)) {
            var options=rank(q,candidates,when);
            return new Evaluation(options,options.isEmpty()?null:options.getFirst());
        }
        var groups=candidates.stream().collect(java.util.stream.Collectors.groupingBy(Taxi::sides));
        var ordinary=rank(q,groups.getOrDefault(0,List.of()),when);
        var choices=new ArrayList<Option>();
        if(!ordinary.isEmpty())choices.add(ordinary.getFirst());
        for(int side=1;side<=3;side++) {
            var list=groups.get(side);
            if(list!=null)choices.addAll(rank(q,list,when));
        }
        // Missing the train is decisive. Among on-time options avoid a taxi
        // unless it solves a timing problem or no public feeder is feasible.
        var best=choices.stream().min(Comparator.comparingInt((Option o)->entryShortfall(q,o))
                .thenComparingLong(o->late(q,o))
                .thenComparingInt(o->o.taxi()==null?0:o.taxi().rides())
                .thenComparingInt(Taxi::cost).thenComparing(Option::arrival)
                .thenComparingInt(Option::transfers));
        if(!ordinary.isEmpty() && best.isPresent() && entryShortfall(q,best.get())>0)
            return new Evaluation(ordinary,ordinary.getFirst());
        return new Evaluation(best.map(o->List.of(o)).orElseGet(()->List.of()),ordinary.isEmpty()?null:ordinary.getFirst());
    }

    Run at(Query q,LocalDateTime start) {
        var notes=new LinkedHashSet<String>();
        if(q.snapshot.replay)notes.add("归档回放使用本地快照，不代表当前开行情况。");
        notes.add("接驳依照本地站序、班表和分时车程估算，未计临时管制和排队。");
        if(q.booked())notes.add("只允许票面指定的列车、乘车日及上下车站。");
        var when=instant(start);
        if(!q.booked() && network.sameLocation(q.origin(),q.destination())) {
            return new Run(new Result("forecast",when,q.origin(),q.destination(),
                    List.of(new Option(0,0,0,when,List.of())),List.copyOf(notes)),List.of(),null);
        }
        var list=service.search(q.origin,q.destination,q.walk,when,q.snapshot.forecast(),notes,
                "fast",q.snapshot.calendar(),q.booked()?q.pinned:RailTimetable.EMPTY,q.booked(),q.taxi);
        var selection=evaluate(q,list,start);
        var ranked=selection.options;
        if(q.booked()) {
            var locked=q.pinned.links().getFirst();
            var run=locked.runs().getFirst();
            for(var option:ranked) {
                var rails=option.steps().stream().filter(s->s.mode()==Mode.RAIL).toList();
                if(rails.size()!=1)throw new IllegalStateException("铁路段数量不符");
                var leg=rails.getFirst(); var c=leg.railConnection();
                if(!c.trainNumber().equals(run.number()) || !c.travelDate().equals(locked.day())
                    || !leg.board().equals(run.departure()) || !leg.end().equals(run.arrival())
                    || !c.fromCode().equals(locked.pair().from().code()) || !c.toCode().equals(locked.pair().to().code()))
                    throw new IllegalStateException("票面条件与算路结果不符");
            }
        }
        return new Run(new Result("forecast",when,q.origin(),q.destination(),ranked,List.copyOf(notes)),list,selection.ordinary);
    }

    private static boolean feasible(Query q,List<Option> options,LocalDateTime deadline) {
        return !options.isEmpty() && (q.booked()?entryShortfall(q,options.getFirst())==0
                :!options.getFirst().arrival().isAfter(instant(deadline)));
    }

    /**
     * Probe the network for a feasible template, then re-evaluate its actual timetable
     * minute by minute backwards from the deadline. Do not assume a monotone travel time.
     * Confirm the selected minute with a fresh network search. This is a bounded estimate.
     */
    Run latest(Query q,LocalDateTime deadline,Run seed) {
        LocalDateTime upper=deadline.truncatedTo(ChronoUnit.MINUTES);
        LocalDateTime lower=upper.minusHours(4);
        var now=local(q.snapshot.asOf()).truncatedTo(ChronoUnit.MINUTES);
        if(now.isBefore(local(q.snapshot.asOf())))now=now.plusMinutes(1);
        if(now.isAfter(lower))lower=now;
        if(lower.isAfter(upper))return null;
        Run base=seed;
        if(base==null || !feasible(q,base.result.routes(),deadline)) {
            for(int minutes:new int[]{0,20,45,90,150,240}){
                var t=upper.minusMinutes(minutes);
                if(t.isBefore(lower))t=lower;
                var attempt=at(q,t);
                if(feasible(q,attempt.result.routes(),deadline)) {base=attempt;break;}
                if(t.equals(lower))break;
            }
        }
        if(base==null || !feasible(q,base.result.routes(),deadline))return null;
        if(base.candidates.isEmpty())return at(q,upper);
        int confirms=0;
        for(var t=upper;!t.isBefore(lower);t=t.minusMinutes(1)) {
            var plans=evaluate(q,base.candidates,t).options;
            if(!feasible(q,plans,deadline))continue;
            if(instant(t).equals(base.result.asOf()))return base;
            var verified=at(q,t);
            if(feasible(q,verified.result.routes(),deadline))return verified;
            if(++confirms>=3)break;
        }
        return null;
    }
}
