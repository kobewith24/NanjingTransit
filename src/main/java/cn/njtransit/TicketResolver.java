package cn.njtransit;

import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import static cn.njtransit.TravelPlan.*;
import static cn.njtransit.Planner.ZONE;

/** Resolve exactly one ticket. A timetable suggestion is never a rebooking. */
@Service
final class TicketResolver {
    record Resolution(RailCheck check, RailTimetable locked, List<RailService.Departure> otherTrains) {
        boolean valid() { return locked!=null; }
    }
    private final RailService trains;
    private final TransitService transit;
    private final Clock clock;
    private final boolean demo;

    TicketResolver(RailService trains, TransitService transit, Clock clock,
                   @Value("${transit.demo:false}") boolean demo) {
        this.trains=trains; this.transit=transit; this.clock=clock; this.demo=demo;
    }
    boolean replay(boolean requested){ return demo || requested; }
    int entry(){return trains.entryMinutes();}
    int exit(){return trains.exitMinutes();}
    Instant asOf(boolean archive) {
        return replay(archive)?Instant.parse("2026-12-07T00:00:00Z"):clock.instant();
    }

    Resolution resolve(Ticket ticket, boolean archive) {
        if(ticket==null)return null;
        if(replay(archive) && !ticket.date().equals(EXAMPLE_DAY))
            throw new IllegalArgumentException("回放只收录 2026-12-14 的车次。日常车票请退出示例后导入。");
        RailService.Schedule schedule=replay(archive)
                ?trains.archiveSchedule(ticket.from(),ticket.to(),ticket.date(),asOf(true))
                :transit.trains(ticket.from(),ticket.to(),ticket.date().toString());
        return match(ticket,schedule,entry(),exit());
    }

    static Resolution match(Ticket ticket,RailService.Schedule schedule,int entry,int exit) {
        var a=station(ticket.from());
        var b=station(ticket.to());
        if(!schedule.date().equals(ticket.date()))
            throw new IllegalArgumentException("班表日期不符，已停止核验");
        LocalDate day=ticket.date();
        String number=ticket.number();
        var options=schedule.trains().stream()
            .filter(run->run.fromCode().equals(a.code()) && run.toCode().equals(b.code())
                && run.departure().toLocalDate().equals(day)).toList();
        var matched=options.stream().filter(run->run.trainNumber().equals(number)).distinct().toList();
        var notes=new ArrayList<>(schedule.notes());
        boolean manual=false;
        if(matched.size()>1)
            return blocked(ticket,schedule,entry,exit,"同日同站对存在多条冲突记录，请核对车票和铁路时刻。");
        if(matched.isEmpty()) {
            if(!options.isEmpty() || Set.of("online","archive").contains(schedule.source()))
                return blocked(ticket,schedule,entry,exit,"当日站对班表中没有 "+ticket.number()+"，请核对日期、车次和具体车站。");
            if(!ticket.usePrintedTimes() || ticket.departure()==null || ticket.arrival()==null) {
                notes.add("未取得同日班表。可补齐发到时刻，核对票面后勾选“班表缺失时按票面估算”。");
                return new Resolution(new RailCheck("NEEDS_CONFIRMATION",schedule.source(),null,ticket,
                        entry,exit,List.copyOf(notes)),null,List.of());
            }
            notes.add("仅按你核对的票面时间估算，未验证列车开行、正晚点或余票。");
            manual=true;
        } else {
            var actual=matched.getFirst();
            if(ticket.departure()!=null && !ticket.departure().equals(actual.departure().toLocalTime())
                    || ticket.arrival()!=null && !ticket.arrival().equals(actual.arrival())) {
                return blocked(ticket,schedule,entry,exit,"票面与同日班表不一致。班表为 "+
                        actual.departure().toLocalTime()+" 开、"+actual.arrival().toString().replace('T',' ')+" 到，"
                        +"请核实后手动修正，系统没有改票。");
            }
            ticket=ticket.verified(actual.departure(),actual.arrival());
        }
        var run=new RailTimetable.Run(ticket.number(),RailTimetable.type(ticket.number(),ticket.date()),
                ticket.leaves().atZone(ZONE).toInstant(),ticket.arrival().atZone(ZONE).toInstant());
        var link=new RailTimetable.Link(new RailTimetable.Pair(a,b),List.of(run),ticket.date(),
                schedule.snapshotDate(),schedule.source().equals("online"),entry*60,exit*60);
        var info=new RailCheck(manual?"PRINTED":"VERIFIED",manual?"printed":schedule.source(),schedule.snapshotDate(),
                ticket,entry,exit,List.copyOf(notes));
        String booked=ticket.number();
        return new Resolution(info,new RailTimetable(List.of(link)),
                options.stream().filter(t->!t.trainNumber().equals(booked)).toList());
    }

    private static Resolution blocked(Ticket t,RailService.Schedule s,int entry,int exit,String reason) {
        return new Resolution(new RailCheck("MISMATCH",s.source(),s.snapshotDate(),t,entry,exit,
                List.of(reason)),null,List.of());
    }
}
