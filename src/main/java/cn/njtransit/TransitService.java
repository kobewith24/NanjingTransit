package cn.njtransit;

import static cn.njtransit.Model.*;
import jakarta.annotation.PreDestroy;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
class TransitService {
    private final Forecast forecast;
    private final LocalNetwork local;
    private final History history;
    private final Amap amap;
    private final Feeds feeds;
    private final Clock clock;
    private final boolean traffic;
    private final ExecutorService io = Executors.newFixedThreadPool(10,Thread.ofVirtual().name("transit-io-",0).factory());
    TransitService(Amap amap, Feeds feeds, Clock clock,@Value("${transit.traffic}") boolean traffic,Forecast forecast,LocalNetwork local,History history) {
        this.forecast=forecast; this.local=local; this.history=history;
        this.amap=amap; this.feeds=feeds; this.clock=clock; this.traffic=traffic;
    }
    @PreDestroy void close() { io.shutdownNow(); }

    Result plan(String start,String end,String mode,String departure,int maxWalk,String preference) {
        if (start.isBlank() || end.isBlank() || start.length()>80 || end.length()>80 || start.equals(end))
            throw new IllegalArgumentException("请输入两个不同的区域内地点，每个最多 80 个字符");
        if (maxWalk<0 || maxWalk>50000 || !Set.of("fast","walk","transfers").contains(preference))
            throw new IllegalArgumentException("步行上限或排序方式无效");
        if (!Set.of("live","forecast","morning").contains(mode)) throw new IllegalArgumentException("查询模式无效");
        var notes=Collections.synchronizedSet(new LinkedHashSet<String>());
        Instant observed=clock.instant();
        if (mode.equals("morning")) return morning(start,end,maxWalk,preference,departure,observed);
        if(mode.equals("forecast") || !amap.configured())
            notes.add("本地公交以 2025 年站序为底，叠加已核对的 2026 年运营变更、公交班表及分季规则。跨市可换乘公交、轨道及部分购票班车，最多 9 段乘车，不含国铁。跨界公交使用归档城市的路况，低频线路、临时停运及末班衔接请向运营方核实。");
        if (mode.equals("forecast")) {
            Instant when;
            try { when=LocalDateTime.parse(departure).atZone(Planner.ZONE).toInstant(); }
            catch(DateTimeException e){ throw new IllegalArgumentException("请选择当地出发日期和时间"); }
            if (when.isBefore(observed.minusSeconds(60))) throw new IllegalArgumentException("预测出发时间应为现在或未来");
            var candidates=local.routes(start,end,maxWalk,when,forecast,notes,preference);
            var options=Planner.rank(candidates,when,Map.of(),Map.of(),maxWalk,preference,forecast,observed);
            notes.add("公交线路历史不足时，南京、扬州、镇江、常州分别采用本市 2026 年 11 月 26 日至 12 月 6 日及 2025 年同期道路指数。滁州、马鞍山、宣城缺少分时指数，按基础车程估算。");
            notes.add("地铁按历史班距的一半估算候车。高峰班距缩短时，地铁方案可能更快。拥挤排队、临时加班车与景区管制尚未建模。");
            notes.add("公交按同线路、同方向、同站点、同小时匹配至少 3 个工作日、周末或同名节日的观测。假期缺样时借用周末路况，地铁用平峰班距。");
            notes.add("地面步行按 OSM 路网计算。站内通道和接路距离为估算，未计信号灯等待。首尾接驳不足 50 米忽略，换乘时间照计。");
            if(options.isEmpty()) notes.add("所选时段和步行上限内，现有线网未找到连通路线。跨市接驳记录可能不完整。");
            return new Result("forecast",when,start,end,options,List.copyOf(notes));
        }
        List<Candidate> candidates;
        boolean onlineRoutes = amap.configured() && !start.startsWith("wgs:") && !end.startsWith("wgs:")
                && !local.crossCityIfKnown(start, end);
        if (onlineRoutes) {
            candidates=cityRoutes(start,end,notes);
        } else {
            candidates=local.routes(start,end,maxWalk,observed,null,notes,preference);
            notes.add("本地线网结合当前公交预报，步行按 OSM 路网计算。站内通道和接路距离为估算，首尾接驳不足 50 米忽略。");
        }
        var arrivals=new ConcurrentHashMap<BusKey,List<Instant>>();
        var roads=new ConcurrentHashMap<Leg,Road>();
        var jobs=new ArrayList<CompletableFuture<?>>();
        var busLegs=candidates.stream().flatMap(c -> c.legs().stream()).filter(l -> l.mode()==Mode.BUS && !Coaches.paid(l.line())).distinct().toList();
        var keys=busLegs.stream().map(l -> new BusKey(l.from(),l.line(),l.direction())).distinct().toList();
        int feedLimit=System.getenv("APIZERO_KEY")==null?5:16;
        if(keys.size()>feedLimit) notes.add("部分候选超出单次实时站点查询预算，使用估算候车。");
        for (BusKey key : keys.stream().limit(feedLimit).toList()) jobs.add(fetch(() -> {
            var times=feeds.arrivals(key,observed);
            if (!times.isEmpty()) {
                arrivals.put(key,times);
                int wait=Math.toIntExact(Duration.between(observed,times.getFirst()).toSeconds());
                history.record(new History.Sample(observed,"wait",key.line(),key.station(),"",key.direction(),wait));
                var gaps=new ArrayList<Integer>();
                for (int i=1;i<times.size();i++) {
                    int gap=Math.toIntExact(Duration.between(times.get(i-1),times.get(i)).toSeconds());
                    if(gap>=30 && gap<=3600) gaps.add(gap);
                }
                if(!gaps.isEmpty()) {
                    gaps.sort(Integer::compare);
                    int typical=(gaps.get((gaps.size()-1)/2)+gaps.get(gaps.size()/2))/2;
                    history.record(new History.Sample(observed,"headway",key.line(),key.station(),"",key.direction(),typical));
                }
            }
            else notes.add("部分公交缺少可匹配的到站预报，候车采用估算。");
            return true;
        },notes,"公交到站查询失败，相关路线使用估算候车。"));
        if (traffic && onlineRoutes) for (Leg l : busLegs) jobs.add(fetch(() -> {
            Road road=feeds.road(l);
            if (road!=null) {
                roads.put(l,road);
                history.record(new History.Sample(observed,"ride",l.line(),l.from(),l.to(),l.direction(),road.seconds()));
            } else notes.add("部分路段未匹配到同方向路速，沿用路线耗时。");
            return true;
        },notes,"实时路况不可用，相关路段沿用路线耗时。"));
        CompletableFuture.allOf(jobs.toArray(CompletableFuture[]::new)).join();
        if(!keys.isEmpty() && arrivals.isEmpty()) notes.add("本次未取得可用的实时公交班次。公交候车按参考班次或班距估算。");
        if (!traffic || !onlineRoutes) notes.add("独立道路路速未启用。");
        notes.add("未取得实时班次时，部分跨市公交参考历史班距或时刻表，枢纽线路优先参考公开发车表或班距，其余公交默认候车 6 分钟，地铁默认 3 分钟。");
        // Start from response-time rather than an already elapsed upstream-fetch instant.
        Instant now=clock.instant();
        var options=Planner.rank(candidates,now,arrivals,roads,maxWalk,preference,null,now,!onlineRoutes);
        if (options.isEmpty()) notes.add("请检查运营时段、步行上限和点位是否接近已覆盖道路。");
        return new Result("live",now,start,end,options,List.copyOf(notes),onlineRoutes?"GCJ02":"WGS84");
    }

    // Compare absolute arrival times across morning departures while keeping time spent at home
    // outside the journey. All future legs use the local forecast and their own service dates.
    private Result morning(String start,String end,int maxWalk,String preference,String reference,Instant observed) {
        ZonedDateTime requested;
        try { requested=LocalDateTime.parse(reference).atZone(Planner.ZONE); }
        catch(DateTimeException e){ throw new IllegalArgumentException("请选择查询时刻"); }
        var date=requested.getHour()<6 ? requested.toLocalDate() : requested.toLocalDate().plusDays(1);
        var earliest=requested.toInstant().isAfter(observed) ? requested.toInstant() : observed;
        if (date.atTime(9,0).atZone(Planner.ZONE).toInstant().isBefore(earliest))
            throw new IllegalArgumentException("该清晨时段已经过去，请重新查询");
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
            var notes=new LinkedHashSet<String>();
            var candidates=local.routes(start,end,maxWalk,when,forecast,notes,preference);
            var options=Planner.rank(candidates,when,Map.of(),Map.of(),maxWalk,preference,forecast,observed);
            if (options.isEmpty()) continue;
            var first=options.getFirst().steps().stream().filter(s->s.mode()!=Mode.WALK).findFirst();
            if (first.isPresent()) {
                int buffer=Coaches.paid(first.get().line()) ? Coaches.ENTRY_SECONDS+60 : 300;
                int shift=first.get().waitSeconds()-buffer;
                if (shift>=60) {
                    var later=when.plusSeconds(shift/60*60);
                    if (later.atZone(Planner.ZONE).getHour() >= 9) continue;
                    var adjusted=Planner.rank(candidates,later,Map.of(),Map.of(),maxWalk,preference,forecast,observed);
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
        return best!=null ? best : new Result("forecast",date.atTime(8,30).atZone(Planner.ZONE).toInstant(),
                start,end,List.of(),List.of("清晨搜索时段内也没有找到符合条件的路线。"));
    }

    private List<Candidate> cityRoutes(String start,String end,Set<String> notes) {
        var begin=CompletableFuture.supplyAsync(() -> amap.locate(start),io);
        var finish=CompletableFuture.supplyAsync(() -> amap.locate(end),io);
        var a=begin.join(); var b=finish.join();
        List<CompletableFuture<List<Candidate>>> queries=Stream.of("0","2","3")
                .map(s -> fetch(() -> amap.transit(a,b,start,end,s),notes,"部分公交策略未返回结果。")).toList();
        var walk=fetch(() -> Optional.ofNullable(amap.walking(a,b,start,end)),notes,"步行路线暂不可用。");
        List<Candidate> all=new ArrayList<>();
        int successes=0;
        for (var q : queries) { var data=q.join(); if(data!=null){successes++; all.addAll(data);} }
        var path=walk.join();
        if (path!=null) {successes++; path.ifPresent(all::add);}
        if(successes==0) throw new ProviderError("所有候选路线请求失败，请检查高德权限、配额及网络");
        return all;
    }
    private <T> CompletableFuture<T> fetch(Supplier<T> supplier,Set<String> notes,String error) {
        return CompletableFuture.supplyAsync(supplier,io).exceptionally(e -> {notes.add(error);return null;});
    }
}
class MissingKey extends RuntimeException {
    MissingKey(String msg) { super(msg); }
}
