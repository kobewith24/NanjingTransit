package cn.njtransit;

import com.github.benmanes.caffeine.cache.*;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.CompletionException;
import static cn.njtransit.Planner.ZONE;
import static cn.njtransit.TripLanguage.Intent;
import static cn.njtransit.TripConnection.DISPLAY;

/** Bounded, explicit tools: the language model never returns route data or arbitrary calls. */
@RestController
@RequestMapping("/api/assistant")
final class JourneyAssistant {
    record FormTrip(String origin, String destination, LocalDateTime departure, LocalDateTime arriveBy,
                    Integer maxWalk, Integer maxTransfers, String preference, String rail, String taxi) {
        Journey journey() {
            if(origin==null || destination==null || origin.isBlank() || destination.isBlank()
                    || origin.length()>80 || destination.length()>80 || maxWalk==null || maxWalk<0 || maxWalk>50000
                    || maxTransfers!=null && (maxTransfers<0 || maxTransfers>20)
                    || rail==null || !Set.of("auto","off","only").contains(rail)
                    || preference==null || !Set.of("fast","walk","transfers").contains(preference))
                throw new IllegalArgumentException("请先检查表单中的地点、时间和路线条件。");
            return new Journey(origin.strip(),label(origin,true),destination.strip(),label(destination,false),
                    departure,arriveBy,maxWalk,maxTransfers,preference,rail,Taxi.policy(taxi));
        }
        private static String label(String name, boolean from) {
            if(name.startsWith("wgs:"))return from?"地图所选起点":"地图所选终点";
            return name.strip();
        }
    }
    record Turn(String session, Long revision, String text, Boolean useAi, String choice, Integer option,
                FormTrip form) {}
    record Reply(String session, long revision, boolean usedAi, List<String> tools, Answer answer) {}
    record Answer(String kind, String message, Journey query, Model.Result result,
                  RailService.Schedule timetable, List<PlaceIndex.Suggestion> choices, boolean canAdopt) {}
    record Pending(Journey target, boolean compare, boolean origin, List<PlaceIndex.Suggestion> choices) {}
    private static final class Conversation {
        long revision;
        Journey original, alternative;
        List<TripConnection.Summary> summaries=List.of();
        Pending pending;
    }
    private static final class StateError extends RuntimeException {
        StateError(String message) {super(message);}
    }
    private final TransitService service;
    private final LocalNetwork network;
    private final LocalTripInterpreter interpreter;
    private final MeterRegistry metrics;
    private final boolean demo;
    private final Clock clock;
    private final Cache<String,Conversation> sessions=Caffeine.newBuilder().maximumSize(256)
            .expireAfterAccess(Duration.ofMinutes(30)).build();

    JourneyAssistant(TransitService service,LocalNetwork network,LocalTripInterpreter interpreter,
                     MeterRegistry metrics,Clock clock,@Value("${transit.demo:false}") boolean demo) {
        this.service=service; this.network=network; this.interpreter=interpreter;
        this.metrics=metrics; this.demo=demo; this.clock=clock;
    }

    @GetMapping
    Map<String,Object> status() {
        return Map.of("enabled",true,"aiEnabled",interpreter.enabled(),"demo",demo,"sessionMinutes",30);
    }

    @PostMapping(consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Reply> turn(@RequestBody Turn request) {
        boolean fresh=request.session()==null || request.session().isEmpty();
        String id=fresh?UUID.randomUUID().toString():request.session();
        if(id.length()!=36)throw new StateError("会话已失效，请重新开始。");
        Conversation state=fresh ? new Conversation():sessions.getIfPresent(id);
        if(state==null)throw new StateError("行程已过期，请重新输入起终点。");
        synchronized(state) {
            if (!fresh && !Objects.equals(request.revision(),state.revision))
                throw new StateError("另一条请求已更新行程，请重新开始。");
            if ("清空行程".equals(request.text())) {
                sessions.invalidate(id);
                return ResponseEntity.noContent().build();
            }
            List<String> tools=new ArrayList<>();
            Answer answer;
            boolean usedAi=false;
            if(request.form()!=null) {
                if(!fresh || request.text()!=null || request.choice()!=null)
                    throw new IllegalArgumentException("请在新会话中载入表单条件。");
                // Recompute locally. Never take route geometry, times or check results from the client.
                answer=plan(state,request.form().journey(),false,tools);
            } else if(request.choice()!=null) {
                if(request.text()!=null && !request.text().isBlank())
                    throw new IllegalArgumentException("请选择一个候选地点。");
                Pending p=state.pending;
                if(p==null)throw new IllegalArgumentException("当前没有待确认的地点。");
                var selected=p.choices().stream().filter(item->item.id().equals(request.choice()))
                    .findFirst().orElseThrow(()->new IllegalArgumentException("请从本次返回的地点中选择。"));
                Journey next=p.target().choose(p.origin(),selected.id(),selected.label());
                answer=plan(state,next,p.compare(),tools);
            } else {
                LocalDateTime now=LocalDateTime.ofInstant(clock.instant(),ZONE);
                var change=TripLanguage.parse(request.text(),now.toLocalDate(),
                        Boolean.TRUE.equals(request.useAi()),interpreter,state.original!=null,
                        name->network.canResolve(name) || !network.suggestions(name).isEmpty());
                usedAi=change.usedAi;
                if(usedAi)tools.add("interpret");
                answer=execute(state,change,now,request.option(),tools);
            }
            state.revision++;
            sessions.put(id,state);
            metrics.counter("transit.assistant.turns","kind",answer.kind(),"parser",usedAi?"model":"rules").increment();
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(new Reply(id,state.revision,usedAi,List.copyOf(tools),answer));
        }
    }

    private Answer execute(Conversation state,TripLanguage.Change change,LocalDateTime now,
                           Integer option,List<String> tools) {
        Journey current=state.original;
        if(change.intent==Intent.RESTORE || change.intent==Intent.ADOPT) {
            Journey target=change.intent==Intent.ADOPT ? state.alternative:current;
            if(target==null)throw new IllegalArgumentException("还没有可用的行程。");
            return plan(state,target,false,tools);
        }
        if(change.intent==Intent.TRAINS)return timetable(state,change,now,option,tools);
        if(change.intent==Intent.DELAY) {
            var connection=selected(state,option);
            if(connection==null)throw new IllegalArgumentException("所选原方案没有国铁接驳，请先规划含铁路的行程。");
            tools.add("checkConnection");
            var check=connection.check(current,change.station,change.late,clock.instant());
            String message=check.message();
            Model.Result result=null;
            if(check.remaining()!=null) {
                tools.add("replan");
                result=check.remaining().routes(service);
                message+=describe(result);
            }
            return new Answer("delay",message,check.remaining()==null?current:check.remaining(),
                    result,null,List.of(),false);
        }
        // A what-if request is always based on the confirmed journey. A reply
        // supplying a missing place completes the pending draft instead.
        Pending pending=state.pending;
        Journey base=pending!=null?pending.target():current!=null?current:Journey.start(demo);
        boolean compare=change.intent==Intent.COMPARE || pending!=null && pending.compare();
        if(compare && current==null)compare=false;
        Journey target=base.apply(change,now,demo);
        return plan(state,target,compare,tools);
    }

    private TripConnection selected(Conversation state,Integer option) {
        int i=option==null?0:option;
        if(i<0 || i>=state.summaries.size())
            throw new IllegalArgumentException("请先规划行程，再选择原方案。");
        return state.summaries.get(i).connection();
    }

    private Answer timetable(Conversation state,TripLanguage.Change change,LocalDateTime now,
                             Integer option,List<String> tools) {
        if(change.departure!=null || change.deadline!=null || change.maxTransfers!=null || change.maxWalk!=null
                || change.rail!=null || change.preference!=null || change.clearDeadline || change.clearTransfers || change.now)
            throw new IllegalArgumentException("班次查询只接受城市或国铁站与乘车日期。含时间、步行等条件请使用路线规划。");
        String from=change.origin,to=change.destination;
        LocalDate day=change.day;
        if(from==null && to==null && !state.summaries.isEmpty()) {
            var rail=selected(state,option);
            if(rail!=null) {
                from=rail.station(); to=rail.nextStation();
                if(day==null)day=LocalDate.parse(rail.date());
            }
        }
        if(from==null || to==null)throw new IllegalArgumentException("请说明两个城市或国铁站，例如「查扬州到南京的列车时刻表」。");
        if(day==null)day=state.original!=null && state.original.departure()!=null
                ? state.original.departure().toLocalDate():demo?Journey.start(true).departure().toLocalDate():now.toLocalDate();
        tools.add("trains");
        var timetable=service.trains(from,to,day.toString());
        String message=day+" "+from+"至"+to;
        if(timetable.trains().isEmpty())message+="，本次未取得匹配车次，不能据此判断停运。";
        else message+="，共查到 "+timetable.trains().size()+" 班直达列车。时刻未包含余票信息。";
        return new Answer("timetable",message,state.original,null,timetable,List.of(),false);
    }

    private Answer plan(Conversation state,Journey desired,boolean compare,List<String> tools) {
        Journey target=desired;
        tools.add("resolvePlaces");
        for(boolean origin : new boolean[]{true,false}) {
            String place=origin?target.origin():target.destination();
            String field=origin?"起点":"终点";
            if(place!=null && network.canResolve(place))continue;
            if(place!=null && place.startsWith("南京") && place.length()>2 && network.canResolve(place.substring(2))) {
                target=target.choose(origin,place.substring(2),place);
                continue;
            }
            var options=place==null?List.<PlaceIndex.Suggestion>of():network.suggestions(place);
            String prompt=place==null ? "请补充"+field+"，例如「"+(origin?"从明故宫出发":"到总统府")+"」。"
                :options.isEmpty() ? "未识别"+field+"「"+place+"」，请改用本地站点名，或在常规查询中选点。"
                :"请确认"+field+"「"+place+"」对应的站点。";
            state.pending=new Pending(target,compare,origin,List.copyOf(options));
            return new Answer("clarify",prompt,target,null,null,options,false);
        }
        if(Objects.equals(target.origin(),target.destination()))
            throw new IllegalArgumentException("请提供两个不同的地点。");
        tools.add("planRoutes");
        var result=target.routes(service);
        String message=describe(result);
        if(result.routes().isEmpty() && target.arriveBy()!=null) {
            // A second search can explain a missed deadline. It must never
            // populate the displayed feasible set or change the user's limits.
            tools.add("explainDeadline");
            var diagnostic=target.withoutDeadlineByTime().routes(service);
            if(!diagnostic.routes().isEmpty()) {
                Instant best=diagnostic.routes().getFirst().arrival();
                long late=Duration.between(target.arriveBy().atZone(ZONE).toInstant(),best).getSeconds();
                if(late>0)message+="单独核对时间，查到的最快方案预计 "+DISPLAY.format(best)
                    +" 到达，晚 "+TripConnection.duration(late)+"，已排除。";
            }
        }
        if(!target.preference().equals("fast") && !result.routes().isEmpty()
                && result.routes().getFirst().seconds()>=900) {
            // Walking and transfers are soft preferences. Surface a material
            // time penalty without changing any hard limits or the chosen order.
            tools.add("compareTime");
            var fast=target.fastest().routes(service);
            if(!fast.routes().isEmpty()) {
                var first=result.routes().getFirst();
                var other=fast.routes().getFirst();
                long delta=Duration.between(other.arrival(),first.arrival()).getSeconds();
                if(delta>=600)message+=" 同样限制下，按最早到达可提前 "
                    +TripConnection.duration(delta)+"，需步行 "+other.walkMeters()+" 米、换乘 "+other.transfers()+" 次。";
            }
        }
        if(compare) {
            if(!result.routes().isEmpty() && !state.summaries.isEmpty()) {
                long diff=Duration.between(state.summaries.getFirst().arrival(),result.routes().getFirst().arrival()).getSeconds();
                message+=diff==0?"与原首选同时到达。":"预计比原首选"+(diff>0?"晚 ":"早 ")+TripConnection.duration(diff)+" 到达。";
            }
            message="临时比较，原行程保留。"+message;
            state.alternative=result.routes().isEmpty()?null:target;
        } else {
            state.original=target; state.alternative=null;
            state.summaries=result.routes().stream().map(TripConnection::summarize).toList();
        }
        state.pending=null;
        return new Answer(compare?"compare":"plan",message,target,result,null,List.of(),compare && state.alternative!=null);
    }

    private static String describe(Model.Result result) {
        if(result.routes().isEmpty())return "在当前班表和搜索范围内，未找到满足全部条件的行程。";
        var best=result.routes().getFirst();
        return "首选预计 "+DISPLAY.format(best.arrival())+" 到达，步行 "+best.walkMeters()
                +" 米，换乘 "+best.transfers()+" 次。";
    }

    @ExceptionHandler(StateError.class)
    ResponseEntity<Map<String,String>> expired(StateError e) {
        return ResponseEntity.status(409).body(Map.of("message",e.getMessage()));
    }
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String,String>> invalid(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("message",Objects.toString(e.getMessage(),"请核对行程条件")));
    }
    @ExceptionHandler({SearchBusy.class,ProviderError.class,MissingKey.class,CompletionException.class})
    ResponseEntity<Map<String,String>> unavailable(RuntimeException failure) {
        return ResponseEntity.status(503).body(Map.of("message","本次路线或班次查询暂不可用，请稍后重试。"));
    }
}
