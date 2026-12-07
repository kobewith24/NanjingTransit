package cn.njtransit;

import static org.junit.jupiter.api.Assertions.*;
import static cn.njtransit.Model.*;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ForecastTest {
    @TempDir Path directory;
    final ObjectMapper mapper=new ObjectMapper().findAndRegisterModules();
    Instant at(String local){return LocalDateTime.parse(local).atZone(Planner.ZONE).toInstant();}
    @Test void peakWeekendAndOffPeak() throws Exception {
        var forecast=new Forecast(new History(mapper,directory.resolve("a").toString()));
        var metro=Corridor.routes().get(1).legs().get(1);
        var weekday=at("2026-12-04T08:05"); var weekend=at("2026-12-05T08:05");
        assertEquals(75,forecast.estimate(metro,weekday,weekday).waitSeconds());
        assertTrue(forecast.estimate(metro,weekend,weekday).waitSeconds()>75);
        var bus=Corridor.routes().getFirst().legs().get(1);
        assertTrue(forecast.estimate(bus,weekday,weekday).rideSeconds()>forecast.estimate(bus,at("2026-12-04T10:00"),weekday).rideSeconds());
    }
    @Test void repeatedSnapshotCountsOnceAndFutureSamplesAreExcluded() throws Exception {
        var file=directory.resolve("history.jsonl").toString();
        var history=new History(mapper,file); var bus=Corridor.routes().getFirst().legs().get(1);
        for(String day:List.of("01","02","03","08")){
            var v=new History.Sample(at("2026-12-"+day+"T08:15"),"wait",bus.line(),bus.from(),"",bus.direction(),day.equals("08")?900:88);
            history.record(v);history.record(v);
        }
        var restored=new History(mapper,file);
        var result=restored.estimate("wait",bus,at("2026-12-09T08:15"),at("2026-12-04T09:00")).orElseThrow();
        assertEquals(3,result.snapshots());assertEquals(3,result.days());assertEquals(88,result.seconds());
        assertTrue(restored.estimate("wait",bus,at("2026-12-09T08:15"),at("2026-12-02T09:00")).isEmpty());
    }
    @Test void historicalServiceFrequencyUsesDistinctDays() throws Exception {
        var history=new History(mapper,directory.resolve("headways.jsonl").toString());
        var bus=Corridor.routes().getFirst().legs().get(1);
        for(String day:List.of("01","02","03"))
            history.record(new History.Sample(at("2026-12-"+day+"T08:15"),"headway",bus.line(),bus.from(),"",bus.direction(),600));
        var time=at("2026-12-04T08:15");
        var estimate=new Forecast(history).estimate(bus,time,time);
        assertTrue(estimate.waitSource().contains("6.0 辆/小时"));
        assertEquals(300,estimate.waitSeconds());
    }
    @Test void holidayAndMakeupDayChangeEveningCosts() throws Exception {
        var forecast=new Forecast(new History(mapper,directory.resolve("calendar").toString()));
        var holiday=at("2027-01-01T18:00");
        var makeup=at("2027-01-31T18:00");
        assertEquals(154,forecast.metroWait("地铁2号线",holiday));
        assertEquals(75,forecast.metroWait("地铁2号线",makeup));
        assertEquals(Math.round(1000 * RoadProfile.factor(false, 18)), Forecast.busSeconds(1000, holiday));
        assertEquals(Math.round(1000 * RoadProfile.factor(true, 18)), Forecast.busSeconds(1000, makeup));
        assertEquals("春节假期",TravelDay.of(LocalDate.of(2027,2,13)).label());
        assertTrue(TravelDay.of(LocalDate.of(2028,1,1)).label().contains("调休未知"));
    }

    @Test void recentProfileSeparatesWeekendsAndUsesWeekdayMiddayAsBase() {
        assertEquals(1.0, RoadProfile.factor(true,12), 1e-6);
        assertTrue(RoadProfile.factor(true, 8) > RoadProfile.factor(true, 12));
        assertTrue(RoadProfile.factor(false, 8) < RoadProfile.factor(true, 8));
        for (int h=0;h<24;h++)
            for (boolean work: new boolean[]{true,false})
                assertTrue(RoadProfile.factor(work,h)>0 && RoadProfile.factor(work,h)<2);
    }

    @Test void busCrossingEndOfPeakConsumesBothHours() {
        var evening=at("2026-12-04T18:50");
        double peak = RoadProfile.factor(true, 18);
        double shoulder = RoadProfile.factor(true, 19);
        int expected = 600 + (int)Math.round((1800 - 600 / peak) * shoulder);
        assertEquals(expected,Forecast.busSeconds(1800,evening));
    }

    @Test void holidaysKeepSeparateSamplesAcrossYears() {
        var history=new History(mapper,directory.resolve("days.jsonl").toString());
        var bus=Corridor.routes().getFirst().legs().get(1);
        for(String day:List.of("01","02","03"))
            history.record(new History.Sample(at("2026-01-"+day+"T18:10"),"wait",bus.line(),bus.from(),"",bus.direction(),120));
        var cutoff=at("2026-12-04T09:00");
        assertEquals(120,history.estimate("wait",bus,at("2027-01-01T18:10"),cutoff).orElseThrow().seconds());
        assertTrue(history.estimate("wait",bus,at("2027-02-06T18:10"),cutoff).isEmpty());
    }

    @Test void longTripFromArbitraryPointsIncludesMetroTransfer() throws Exception {
        var network=new LocalNetwork(mapper);
        var choices=network.routes("南京南站","仙林中心",2500,at("2026-12-03T08:30"));
        assertTrue(choices.stream().anyMatch(c->c.legs().stream().filter(l->l.mode()==Mode.METRO).count()>=2));
    }
}