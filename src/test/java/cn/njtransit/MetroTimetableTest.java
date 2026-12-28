package cn.njtransit;

import java.time.*;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static cn.njtransit.Model.*;
import static org.junit.jupiter.api.Assertions.*;

class MetroTimetableTest {
    private static Instant at(String iso) {
        return LocalDateTime.parse(iso).atZone(Planner.ZONE).toInstant();
    }

    private static MetroTimetable.Boarding south(Instant ready) {
        return MetroTimetable.next("地铁3号线","林场","南京南站",ready,"0617","2247");
    }

    @Test void stationTimesOverrideTerminalOffsetsAndAverageWait() {
        var first=at("2026-12-14T06:00");
        assertEquals(first,south(first.minusSeconds(300)).at());
        assertEquals(first,south(first).at());
        var last=at("2026-12-14T23:29");
        assertEquals(last,south(last.minusSeconds(30)).at());
        assertEquals(last,south(last).at());
        var missed=south(last.plusNanos(1));
        assertEquals(at("2026-12-15T06:00"),missed.at());
        assertTrue(missed.basis().contains("首班"));
        assertEquals(at("2026-12-14T23:54"),MetroTimetable.next("地铁3号线","秣周东路","南京南站",
                at("2026-12-14T23:53"),"0600","2230").at());
    }

    @Test void extraDeparturesAreLimitedToThePublishedDayAndSection() {
        var monday=at("2026-12-14T22:22");
        assertEquals(monday.plusSeconds(286),MetroTimetable.next("地铁S3号线","刘村","南京南站",
                monday,"","").at());
        assertEquals(at("2026-12-15T06:00"),MetroTimetable.next("地铁S3号线","高家冲","南京南站",
                monday,"","").at());
        var friday=at("2026-12-18T22:22");
        assertNull(MetroTimetable.next("地铁S3号线","刘村","南京南站",friday,"",""));
        assertEquals(friday.plusSeconds(286),MetroTimetable.next("地铁S3号线","高家冲","南京南站",
                friday,"","").at());
        assertTrue(MetroTimetable.passOnly("地铁6号线","白马公园"));
        assertFalse(MetroTimetable.passOnly("地铁6号线","明故宫"));
    }

    @Test void overnightWaitCannotHideAnEarlierArrivalOrBeatAFasterContinuousTrip() {
        var start=at("2026-12-14T23:55");
        var metro=new Candidate(List.of(new Leg(Mode.METRO,"地铁S1号线","南京南站","禄口机场","空港新城江宁",
                2160,37000,180,"0600","2230",List.of(),false,List.of(),0)));
        var slower=new Candidate(List.of(new Leg(Mode.BUS,"远程夜班","A","B","B",25000,190000,
                0,"2200","0130",List.of())));
        var faster=new Candidate(List.of(new Leg(Mode.BUS,"直达夜班","A","B","B",3600,40000,
                0,"2200","0130",List.of())));
        var options=Planner.rank(List.of(slower,metro),start,Map.of(),Map.of(),5000,"fast");
        assertEquals(24060,options.getFirst().seconds());
        assertTrue(options.getFirst().overnightWaitSeconds()>0);
        var continuous=Planner.rank(List.of(faster,metro),start,Map.of(),Map.of(),5000,"fast");
        assertEquals(3600,continuous.getFirst().seconds());
        assertTrue(continuous.stream().noneMatch(o->o.overnightWaitSeconds()>0));
    }

    @Test void midnightRetainsThePreviousServiceDayAndDirection() {
        // Saturday night reaches this station at 00:19 on Sunday. On a Sunday
        // night the last through service here is at 23:59.
        var last=at("2026-12-20T00:19");
        assertEquals(last,MetroTimetable.next("地铁3号线","林场","南京站",last.minusSeconds(60),"","").at());
        assertEquals(at("2026-12-20T06:00"),MetroTimetable.next("地铁3号线","林场","南京站",
                last.plusNanos(1),"","").at());
        assertEquals(at("2026-12-21T06:00"),MetroTimetable.next("地铁3号线","林场","南京站",
                at("2026-12-21T00:01"),"","").at());
        assertEquals(at("2026-12-18T23:49"),south(at("2026-12-18T23:48")).at());
        assertEquals(at("2027-01-02T06:00"),south(at("2027-01-01T23:35")).at());
    }

    @Test void localLiveAndForecastUseTheSamePeakHeadwayAndLateConnection() {
        var peak=at("2026-12-14T08:00");
        var ride=new Leg(Mode.METRO,"地铁2号线","明故宫","大行宫","鱼嘴",240,2200,180,
                "0600","2230",List.of(),false,List.of(),500);
        var line=new Candidate(List.of(ride));
        var live=Planner.rank(List.of(line),peak,Map.of(),Map.of(),0,"fast").getFirst();
        assertEquals(75,live.steps().getFirst().waitSeconds());
        assertEquals(Forecast.metroWait(ride.line(),peak),live.steps().getFirst().waitSeconds());
        var offPeak=at("2026-12-14T13:00");
        assertEquals(154,Planner.rank(List.of(line),offPeak,Map.of(),Map.of(),0,"fast")
                .getFirst().steps().getFirst().waitSeconds());
        var arrival=at("2026-12-14T23:25");
        var bus=new Leg(Mode.BUS,"接驳公交","A","南京南站","B",120,800,360,"0500","2359",List.of());
        var metro=new Leg(Mode.METRO,"地铁3号线","南京南站","大行宫","林场",1080,10800,180,
                "0617","2247",List.of(),false,List.of(),1020);
        var transfer=new Candidate(List.of(bus,metro));
        var key=new BusKey(bus.from(),bus.line(),bus.direction());
        var onTime=Planner.rank(List.of(transfer),arrival,Map.of(key,List.of(arrival.plusSeconds(120))),
                Map.of(),0,"fast").getFirst();
        assertEquals(at("2026-12-14T23:29"),onTime.steps().getLast().board());
        var late=Planner.rank(List.of(transfer),arrival,Map.of(key,List.of(arrival.plusSeconds(121))),
                Map.of(),0,"fast").getFirst();
        assertEquals(at("2026-12-15T06:00"),late.steps().getLast().board());
        assertTrue(late.overnightWaitSeconds()>0);
    }
}
