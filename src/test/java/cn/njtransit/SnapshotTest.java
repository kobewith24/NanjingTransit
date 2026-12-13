package cn.njtransit;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class SnapshotTest {
    @TempDir Path dir;

    @Test void replacementIsAtomicRejectsDuplicatesAndDoesNotChangeOldReaders() throws Exception {
        Path file=dir.resolve("calendar.tsv");
        var calendars=new CalendarStore(file.toString());
        var old=calendars.snapshot();
        var route=Coaches.routes.get("扬州西—南京南（购票）");
        var date=LocalDate.of(2026,12,15);
        String header="乘车日期\t线路\t发车\t起价（元）\t采集日期\t来源\n";
        String row=date+"\t"+route.line()+"\t16:20\t50\t2026-12-13\t"+route.source()+"\n";
        Files.writeString(file,header+row);
        calendars.reload();
        var good=calendars.snapshot();
        assertTrue(old.departures(route,date).isEmpty());
        assertEquals(1,good.departures(route,date).size());
        assertEquals(600,route.next(date.atTime(16,10).atZone(Planner.ZONE).toInstant(),good).seconds());
        for(String bad:List.of(header,header+row+row,header+row+"broken",header+row.replace("50","-2"))) {
            Files.writeString(file,bad);
            calendars.reload();
            assertSame(good,calendars.snapshot());
            assertTrue(calendars.failed());
        }
        Files.writeString(file,header+row.replace("16:20","17:20"));
        calendars.reload();
        assertFalse(calendars.failed());
        assertEquals(16,good.departures(route,date).getFirst().time().getHour());
        assertEquals(17,calendars.snapshot().departures(route,date).getFirst().time().getHour());
    }

    @Test void concurrentSnapshotsDeduplicateAndDrainOnShutdown() throws Exception {
        var json=new ObjectMapper().findAndRegisterModules();
        var path=dir.resolve("obs.jsonl");
        var leg=Corridor.routes().getFirst().legs().get(1);
        var t=Instant.parse("2026-12-01T00:10:00Z");
        try(var h=new History(json,path.toString());var workers=Executors.newVirtualThreadPerTaskExecutor()) {
            for(int d=0;d<3;d++) {
                var s=new History.Sample(t.plus(Duration.ofDays(d)),"wait",leg.line(),leg.from(),"",leg.direction(),60+d);
                for(int i=0;i<15;i++)workers.submit(()->h.submit(List.of(s)));
            }
        }
        assertEquals(3,Files.readAllLines(path).size());
        try(var h=new History(json,path.toString())) {
            var boundary=t.plus(Duration.ofDays(2));
            assertTrue(h.estimate("wait",leg,t,boundary).isEmpty());
            assertEquals(new History.Estimate(61,3,3),h.estimate("wait",leg,t,boundary.plusNanos(1)).orElseThrow());
        }
    }

    @Test void coldAndWarmSeriesGiveEachDayEqualWeight() {
        var json=new ObjectMapper().findAndRegisterModules();
        var path=dir.resolve("daily.jsonl").toString();
        var leg=Corridor.routes().getFirst().legs().get(1);
        var t=Instant.parse("2026-12-01T00:00:00Z");
        try(var h=new History(json,path)) {
            for(int i=0;i<8;i++) {
                var time=i<6?t.plusSeconds(600L*i):t.plus(Duration.ofDays(i-5));
                h.record(new History.Sample(time,"wait",leg.line(),leg.from(),"",leg.direction(),i<6?999:100));
            }
            var result=h.estimate("wait",leg,t,t.plus(Duration.ofDays(3))).orElseThrow();
            assertEquals(new History.Estimate(100,3,8),result);
        }
    }
}
