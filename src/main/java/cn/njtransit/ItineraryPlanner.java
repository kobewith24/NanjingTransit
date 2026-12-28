package cn.njtransit;

import java.time.*;
import java.util.*;
import java.util.concurrent.Semaphore;
import org.springframework.stereotype.Service;
import io.micrometer.core.instrument.MeterRegistry;
import static cn.njtransit.TravelPlan.*;
import static cn.njtransit.ItineraryChecks.*;
import static cn.njtransit.ConnectionSearch.local;

/** A saved ticket is immutable during computation, including for a what-if delay. */
@Service
final class ItineraryPlanner {
    private final TicketResolver verifier;
    private final ConnectionSearch search;
    private final MeterRegistry metrics;
    private final Semaphore capacity=new Semaphore(2);

    ItineraryPlanner(TicketResolver verifier,ConnectionSearch search,MeterRegistry metrics) {
        this.verifier=verifier;this.search=search;this.metrics=metrics;
    }

    Analysis analyze(AnalysisRequest request,List<Saved> others) {
        if(request==null || request.plan()==null)throw new IllegalArgumentException("请先填写行程。");
        if(!capacity.tryAcquire())throw new SearchBusy();
        try {
            Analysis result=metrics.timer("transit.itinerary.plan").record(()->compute(request,others));
            metrics.counter("transit.itinerary.assessment","status",result.status()).increment();
            return result;
        } finally { capacity.release(); }
    }

    private Analysis compute(AnalysisRequest request,List<Saved> other) {
        var plan=request.plan().normalized();
        boolean replay=verifier.replay(request.archive());
        int delay=range(request.delayMinutes(),0,360,"晚到站分钟数");
        if(plan.ticket()==null && delay>0)throw new IllegalArgumentException("晚到站试算需要已购车票。");
        var snapshot=search.snapshot(replay,verifier.asOf(replay));
        var today=local(snapshot.asOf());
        if(replay && plan.ticket()==null && !plan.visits().getFirst().at().toLocalDate().equals(EXAMPLE_DAY))
            throw new IllegalArgumentException("回放示例只支持 2026-12-14 的活动。");
        boolean inProgress=plan.startAt()!=null && plan.startAt().isBefore(today.minusMinutes(1));
        if(inProgress && (plan.ticket()==null || !plan.ticket().date().equals(today.toLocalDate())))
            throw new IllegalArgumentException("出发时间已过。请改为当前或未来时间，历史样例请使用归档回放。");

        String source=search.resolve(plan.origin());
        List<String> goals=new ArrayList<>();
        for(var visit:plan.visits())goals.add(search.resolve(visit.place()));
        var binding=verifier.resolve(plan.ticket(),replay);
        RailCheck check=binding==null?null:binding.check();
        if(binding!=null && !binding.valid()) {
            return new Analysis(plan,replay,"unverified",check,List.of(),
                    List.of(error(check.status(),check.notes().getLast(),null,null)),
                    List.of(),null,null,null,null,delay,0,0);
        }
        if(check!=null)plan=plan.withTicket(check.ticket());
        var issues=conflicts(plan,request.id(),other,verifier.entry(),verifier.exit());
        if(inProgress)issues.add(warning("IN_PROGRESS","原出发时刻已过，以下沿用原行程估算。到站时间不早于现在，请按实际进度核对。",null,null));
        var segments=new ArrayList<Segment>();
        List<Backup> alternatives=List.of();
        LocalDateTime stationBy=null,stationEta=null,latest=null;
        Long spare=null;
        if(check!=null) {
            if("PRINTED".equals(check.status()))
                issues.add(warning("PRINTED","缺少班表核验，按确认的票面时间估算。",null,null));
            stationBy=plan.ticket().leaves().minusMinutes(check.entryMinutes());
            if(goals.isEmpty())goals.add(station(plan.ticket().to()).choice());
        }
        var ready=plan.startAt();
        int walked=0,transfers=0;
        for(int i=0;i<goals.size();i++) {
            Visit visit=plan.visits().isEmpty()?null:plan.visits().get(i);
            String target=goals.get(i);
            boolean train=i==0 && binding!=null;
            var deadline=visit==null?null:visit.deadline();
            var limit=train?stationBy:deadline;
            if(limit.isBefore(today) && !replay){
                issues.add(error("EXPIRED",train?"本次进站截止时间已过。":"该活动最晚到场时间已过。",i,null));
                break;
            }
            int budget=plan.maxWalk()-walked;
            Integer remaining=plan.maxTransfers()==null?null:plan.maxTransfers()-transfers;
            var query=new ConnectionSearch.Query(source,target,budget,remaining,train?binding.locked():null,snapshot);
            ConnectionSearch.Run run=ready==null?null:search.at(query,ready);
            if(i==0) {
                var estimate=search.latest(query,limit,run);
                latest=estimate==null?null:local(estimate.result().asOf());
                if(ready==null && latest!=null) {ready=latest;run=estimate;}
                if(ready==null) {
                    ready=limit.minusMinutes(90);
                    if(ready.isBefore(today))ready=today.withNano(0);
                    run=search.at(query,ready);
                    issues.add(warning("NO_LATEST","在倒推窗口内没有核实可行出发时间，以下按参考时间试算。",i,null));
                }
            }
            if(run==null || !run.found()) {
                if(train && ready.isAfter(stationBy)) {
                    issues.add(error("ENTRY_PASSED","出门时已晚于进站截止时间 "+stationBy.toLocalTime()+"，原票未变。",null,
                            Duration.between(stationBy,ready).getSeconds()));
                } else if(latest!=null && i==0 && ready.isAfter(latest)) {
                    issues.add(error("START_LATE","当前出发时间没查到符合条件的接驳，可尝试 "+format(latest)+" 出发。",i,
                            Duration.between(latest,ready).getSeconds()));
                } else {
                    issues.add(error("NO_CONNECTION","从「"+source+"」到「"+target+"」未查到符合时间与剩余预算的路线，请核对站点和限制。",i,null));
                }
                break;
            }
            var option=run.first();
            LocalDateTime arrival=local(option.arrival());
            walked+=option.walkMeters();transfers+=option.transfers();
            // Each leg ends at an activity. Its transfer count restarts there,
            // but the sum against the itinerary-wide budget does not reset.
            segments.add(new Segment(source,target,ready,arrival,deadline,visit==null?null:i,
                    new Model.Result("forecast",run.result().asOf(),source,target,List.of(option),run.result().notes())));
            if(train) {
                var rail=option.steps().stream().filter(s->s.mode()==Model.Mode.RAIL).findFirst().orElseThrow();
                stationEta=local(rail.board().minusSeconds(rail.waitSeconds())).plusMinutes(delay);
                if(inProgress && stationEta.isBefore(today))stationEta=today.withNano(0);
                spare=Duration.between(stationEta,stationBy).getSeconds();
                if(spare<0) {
                    issues.add(error("MISSED_ENTRY",plan.ticket().number()+" 进站预留不足，差 "+duration(spare)+
                            "。保留原票，原后程仅供对照。",null,-spare));
                    alternatives=backups(binding,stationEta.plusMinutes(check.entryMinutes()),null);
                    break; // Never treat downstream arrival on a missed train as achievable.
                }
                if(spare<300)issues.add(warning("TIGHT_TRAIN","扣除进站预留后仅余 "+duration(spare)+"。",null,spare));
            }
            if(visit!=null) {
                arrive(issues,visit,i,arrival);
                if(train && arrival.isAfter(deadline))
                    alternatives=backups(binding,stationEta.plusMinutes(check.entryMinutes()),plan.ticket().arrival());
                // A delayed arrival cannot move the cursor backwards or erase meeting duration.
                ready=(arrival.isAfter(visit.at())?arrival:visit.at()).plusMinutes(visit.duration());
                source=target;
            }
        }
        String status=issues.stream().anyMatch(x->x.level().equals("conflict"))?"conflict":
                issues.isEmpty()?"ok":"warning";
        return new Analysis(plan,replay,status,check,List.copyOf(segments),List.copyOf(issues),alternatives,
                stationBy,stationEta,spare,latest,delay,walked,transfers);
    }

    static String format(LocalDateTime dt){return dt.toString().replace('T',' ');}

    private static List<Backup> backups(TicketResolver.Resolution res,LocalDateTime ready,LocalDateTime earlierThan) {
        return res.otherTrains().stream().filter(r->!r.departure().isBefore(ready))
                .filter(r->earlierThan==null || r.arrival().isBefore(earlierThan))
                .sorted(Comparator.comparing(RailService.Departure::arrival)).limit(3)
                .map(r->new Backup(r.trainNumber(),r.from(),r.to(),r.departure(),r.arrival())).toList();
    }
}
