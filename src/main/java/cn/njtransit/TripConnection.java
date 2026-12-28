package cn.njtransit;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import static cn.njtransit.Model.*;
import static cn.njtransit.Planner.ZONE;

/** Store only timing and remaining budgets, never a cached map or a stale full itinerary. */
record TripConnection(String number, String from, String to, Instant board, int waitSeconds,
                      int entrySeconds, int walked, int rides) {
    record Summary(Instant arrival, TripConnection connection) {}
    record Check(String message, Journey remaining) {}
    static final DateTimeFormatter DISPLAY=DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZONE);

    static Summary summarize(Option option) {
        int walked=0, rides=0;
        for (var step:option.steps()) {
            var rail=step.railConnection();
            if (rail!=null) {
                var c=new TripConnection(rail.trainNumber(),rail.fromCode(),rail.toCode(),
                        step.board(),step.waitSeconds(),rail.entrySeconds(),walked,rides);
                return new Summary(option.arrival(),c);
            }
            if(step.mode()==Mode.WALK)walked+=step.meters();
            else rides++;
        }
        return new Summary(option.arrival(),null);
    }
    String station() { return RailStation.ALL.get(from).label(); }
    String nextStation() { return RailStation.ALL.get(to).label(); }
    String date() { return board.atZone(ZONE).toLocalDate().toString(); }
    static String duration(long seconds) {
        long s=Math.abs(seconds);
        return (s>=60?s/60+" 分":"")+(s%60>0 || s==0?s%60+" 秒":"");
    }

    Check check(Journey trip, String named, int lateMinutes, Instant now) {
        if(named!=null && !named.equals(station()) && !named.equals(station()+"（国铁）"))
            throw new IllegalArgumentException("当前方案从"+station()+"上车，请确认延误站点。");
        Instant delayed=board.minusSeconds(waitSeconds).plusSeconds(60L*lateMinutes);
        if(delayed.isBefore(now)) delayed=now;
        long spare=Duration.between(delayed,board).getSeconds()-entrySeconds;
        String start=number+" 在"+station()+"预留进站 "+duration(entrySeconds)
                +"，原余量 "+duration(waitSeconds-entrySeconds)+"。按 "+DISPLAY.format(delayed)+" 到站计算，";
        if(spare>=0)
            return new Check(start+"仍余 "+duration(spare)+"。请核对检票时间和实际车况。",null);
        String message=start+"距计划进站要求差 "+duration(spare)+"。";
        if(trip.arriveBy()!=null && !delayed.isBefore(trip.arriveBy().atZone(ZONE).toInstant()))
            return new Check(message+"到站时已达到或超过最晚到达时间。",null);
        // After n non-walk legs, boarding the first leg of a continuation consumes
        // one more transfer. Conservatively retain the original hard constraints.
        Integer transfers=trip.maxTransfers()==null?null:trip.maxTransfers()-rides;
        if(walked>trip.maxWalk() || transfers!=null && transfers<0)
            return new Check(message+"剩余步行或换乘预算不足。",null);
        Journey rest=new Journey(RailStation.ALL.get(from).choice(),station(),trip.destination(),
                trip.destinationLabel(),LocalDateTime.ofInstant(delayed,ZONE),trip.arriveBy(),
                trip.maxWalk()-walked,transfers,trip.preference(),trip.rail(),trip.taxi());
        return new Check(message+"已从"+station()+"按剩余预算重查，以下仅显示后续行程。",rest);
    }
}
