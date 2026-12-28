package cn.njtransit;

import static cn.njtransit.Model.*;
import java.time.*;
import java.util.*;
import java.io.*;
import org.springframework.stereotype.Component;

@Component
class Forecast {
    record Timing(int waitSeconds,String waitSource,int rideSeconds,String rideSource) {}
    record Band(double peak,double offpeak,boolean sourced) {}
    private final History history;
    private static final Map<String,Band> metro=loadBands();
    Forecast(History history) {
        this.history=history;
    }
    private static Map<String,Band> loadBands() {
        var bands=new HashMap<String,Band>();
        try (var in=Forecast.class.getResourceAsStream("/network/metro-bands.tsv");
             var reader=new BufferedReader(new InputStreamReader(Objects.requireNonNull(in),java.nio.charset.StandardCharsets.UTF_8))) {
            for(String row:reader.lines().toList()) {
                var parts=row.split("\t");
                bands.put(parts[0],new Band(Double.parseDouble(parts[1]),Double.parseDouble(parts[2]),Boolean.parseBoolean(parts[3])));
            }
        } catch (IOException ex) { throw new UncheckedIOException(ex); }
        return Map.copyOf(bands);
    }
    private static double interval(Band band, ZonedDateTime time) {
        int hour=time.getHour();
        boolean peak=TravelDay.of(time.toLocalDate()).working() && (hour>=7 && hour<9 || hour>=17 && hour<19);
        return peak ? band.peak() : band.offpeak();
    }

    static int metroWait(String line, Instant ready) {
        Band band=metro.get(line.replace("地铁",""));
        return band==null ? 180 : (int)Math.round(30*interval(band,ready.atZone(Planner.ZONE)));
    }

    // Consume baseline travel time at the speed of each local hour crossed.
    static int busSeconds(int base, Instant board) {
        return busSeconds(base,board,"南京");
    }
    static int busSeconds(int base, Instant board,String city) {
        double left=base;
        int elapsed=0;
        // Only the current hour changes in the loop. Read the zone offset once per boarding.
        long local=board.getEpochSecond()+Planner.ZONE.getRules().getOffset(board).getTotalSeconds();
        while(left>0) {
            long time=local+elapsed;
            int second=Math.floorMod(time,86400);
            double factor=RoadProfile.factor(city,TravelDay.workingOn(Math.floorDiv(time,86400)),second/3600);
            int untilNext=3600-second%3600;
            if(left*factor<=untilNext) return elapsed+(int)Math.round(left*factor);
            left-=untilNext/factor;
            elapsed+=untilNext;
        }
        return elapsed;
    }

    Timing estimate(Leg leg,Instant ready,Instant cutoff) {
        return estimate(leg,ready,cutoff,HubTime.on(leg.line(),leg.direction(),ready.atZone(Planner.ZONE).toLocalDate()));
    }
    static Timing metroEstimate(Leg leg,Instant ready) {
        var t=ready.atZone(Planner.ZONE);
        var day=TravelDay.of(t.toLocalDate());
        var band=metro.get(leg.line().replace("地铁",""));
        if (band==null) return new Timing(leg.waitEstimate(),"班次资料不足 · 默认候车",leg.seconds(),"线路基础耗时");
        double interval=interval(band,t);
        String source=band.sourced() ? (day.working()?day.period(t.getHour())+"历史班距":"平峰班距外推") : "资料集估算班距";
        if (band.peak()==band.offpeak()) source+=" · 缺少峰平差异资料";
        String label=String.format(Locale.ROOT,"%s %.1f 分钟（约 %.0f 班/小时）",source,interval,60/interval);
        return new Timing((int)Math.round(30*interval),label,leg.seconds(),leg.line().contains("·") || leg.line().equals("地铁6号线") || leg.line().equals("地铁S2号线") ? "按站距估算乘行" : "历史线网站间耗时");
    }

    Timing estimate(Leg leg,Instant ready,Instant cutoff,HubTime timetable) {
        if (leg.mode()==Mode.METRO) return metroEstimate(leg,ready);
        var waits=history.estimate("wait",leg,ready,cutoff);
        var intervals=history.estimate("headway",leg,ready,cutoff).filter(v->v.seconds()>0);
        int wait=waits.map(History.Estimate::seconds).orElseGet(()->intervals.map(v->v.seconds()/2).orElse(leg.waitEstimate()));
        String waitSource=waits.map(v->label("候车",v)).orElseGet(()->intervals.isPresent()?"历史班距估算":"站点历史不足 · 默认候车");
        if(intervals.isPresent()) {
            var h=intervals.get();
            waitSource+=String.format(Locale.ROOT," · 约 %.1f 辆/小时（%d 天/%d 条班距快照）",3600.0/h.seconds(),h.days(),h.snapshots());
        }
        if (waits.isEmpty() && intervals.isEmpty() || timetable != null && (timetable.times().length > 0 || timetable.waitSeconds() < 0)) {
            var service=BorderBus.estimate(leg.line(),leg.direction(),ready,wait,leg.first(),timetable);
            wait=service.seconds();
            if(!service.note().equals("候车估算"))waitSource=service.note();
        }
        var board=ready.plusSeconds(wait);
        var rides=history.estimate("ride",leg,board,cutoff);
        if (rides.isPresent()) return new Timing(wait,waitSource,rides.get().seconds(),label("路况耗时",rides.get()));
        String city=Region.operator(leg.line()).name();
        if(!RoadProfile.available(city))
            return new Timing(wait,waitSource,leg.seconds(),city+"缺少分时路况 · 按基础车程估算");
        if(leg.line().equals("扬州·仪征99路"))return new Timing(wait,waitSource,leg.seconds(),"参考乘车记录");
        int duration=busSeconds(leg.seconds(),board,city);
        var roadDay=TravelDay.of(board.atZone(Planner.ZONE).toLocalDate());
        String type=roadDay.working()?"工作日":roadDay.holiday()?"假期借用周末":"周末";
        double change=leg.seconds()==0 ? 0 : 100.0*(duration-leg.seconds())/leg.seconds();
        return new Timing(wait,waitSource,duration,String.format(Locale.ROOT,
                "%s主城区路况推算 · 较基础车程 %+.0f%%（未校准）",type+" · "+city,change));
    }
    private static String label(String what,History.Estimate v) {
        return "历史"+what+" · "+v.days()+" 天/"+v.snapshots()+" 条预报观测";
    }
}
