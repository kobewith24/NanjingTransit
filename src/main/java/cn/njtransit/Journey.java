package cn.njtransit;

import java.time.*;
import java.util.*;
import static cn.njtransit.Planner.ZONE;

/** Local, explicit query fields. IDs may differ from the readable labels of homonymous stops. */
record Journey(String origin, String originLabel, String destination, String destinationLabel,
               LocalDateTime departure, LocalDateTime arriveBy, int maxWalk, Integer maxTransfers,
               String preference, String rail, String taxi) {
    Journey(String origin,String originLabel,String destination,String destinationLabel,
            LocalDateTime departure,LocalDateTime arriveBy,int maxWalk,Integer maxTransfers,
            String preference,String rail) {
        this(origin,originLabel,destination,destinationLabel,departure,arriveBy,maxWalk,maxTransfers,preference,rail,"off");
    }
    static Journey start(boolean demo) {
        return new Journey(null,null,null,null,
                demo ? LocalDateTime.of(2026,12,14,15,44) : null,
                null,5000,null,"fast","auto");
    }

    Journey choose(boolean start, String id,String label) {
        return new Journey(start?id:origin,start?label:originLabel,start?destination:id,start?destinationLabel:label,
                departure,arriveBy,maxWalk,maxTransfers,preference,rail,taxi);
    }

    Journey apply(TripLanguage.Change c, LocalDateTime now, boolean demo) {
        if (c.now && (demo || c.day!=null))
            throw new IllegalArgumentException("当前条件不能实时出发，请明确日期和时间。");
        LocalDate originalDay=departure==null?now.toLocalDate():departure.toLocalDate();
        LocalDate date=c.day==null ? originalDay : c.day;
        LocalDateTime leave=departure;
        if (c.now) leave=null;
        else if (c.departure!=null) leave=date.atTime(c.departure);
        else if(c.day!=null) {
            if (departure==null && !date.equals(now.toLocalDate()))
                throw new IllegalArgumentException("请同时提供出发日期和时间，例如「明天 08:30 出发」。");
            if (departure!=null)leave=date.atTime(departure.toLocalTime());
        }
        LocalDateTime cutoff=c.clearDeadline?null:arriveBy;
        LocalDate travel=leave==null?now.toLocalDate():leave.toLocalDate();
        if (c.deadline!=null) {
            LocalDate endDay=c.nextDay?travel.plusDays(1):Objects.requireNonNullElse(c.deadlineDay,travel);
            cutoff=endDay.atTime(c.deadline);
            // In "下午三点出发，六点前到", the same afternoon is implied.
            // Never reinterpret explicit 06:00, 早上六点, or a next-day time.
            LocalDateTime start=leave==null?now:leave;
            if(c.spokenHour && endDay.equals(travel) && start.getHour()>=12
                    && !cutoff.isAfter(start) && cutoff.plusHours(12).isAfter(start))
                cutoff=cutoff.plusHours(12);
        } else if(cutoff!=null && !travel.equals(originalDay)) {
            cutoff=cutoff.plusDays(travel.toEpochDay()-originalDay.toEpochDay());
        }
        if(leave!=null && leave.isBefore(now.minusMinutes(1)))
            throw new IllegalArgumentException("出发时间已过，请输入新的出发时间。");
        if(cutoff!=null && !cutoff.isAfter(leave==null?now:leave))
            throw new IllegalArgumentException("最晚到达时间应晚于出发时间。如需跨天请写「次日 00:30 前到」。");
        Journey next=new Journey(origin,originLabel,destination,destinationLabel,leave,cutoff,
                c.maxWalk==null?maxWalk:c.maxWalk, c.clearTransfers?null:c.maxTransfers==null?maxTransfers:c.maxTransfers,
                Objects.requireNonNullElse(c.preference,preference),Objects.requireNonNullElse(c.rail,rail),taxi);
        if(c.origin!=null)next=next.choose(true,c.origin,c.origin);
        if(c.destination!=null)next=next.choose(false,c.destination,c.destination);
        return next;
    }

    Model.Result routes(TransitService service) {
        String mode=departure==null?"live":"forecast";
        return service.plan(origin,destination,mode,departure==null?"":departure.toString(),maxWalk,preference,rail,
                new Planner.Limits(arriveBy==null?null:arriveBy.atZone(ZONE).toInstant(), maxTransfers),taxi);
    }

    Journey fastest() {
        return new Journey(origin,originLabel,destination,destinationLabel,departure,arriveBy,maxWalk,maxTransfers,"fast",rail,taxi);
    }

    Journey withoutDeadlineByTime() {
        return new Journey(origin,originLabel,destination,destinationLabel,departure,null,maxWalk,maxTransfers,"fast",rail,taxi);
    }
}
