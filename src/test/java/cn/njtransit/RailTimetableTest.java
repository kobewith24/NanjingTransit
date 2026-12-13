package cn.njtransit;

import com.fasterxml.jackson.databind.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static cn.njtransit.Model.*;
import static cn.njtransit.RailTimetable.*;
import static org.junit.jupiter.api.Assertions.*;

class RailTimetableTest {
    private final ObjectMapper json=new ObjectMapper();
    private final LocalDate day=LocalDate.of(2026,12,14);
    private final Key key=new Key(day,"扬州","南京");
    private Instant at(String hhmm) { return day.atTime(LocalTime.parse(hhmm)).atZone(Planner.ZONE).toInstant(); }

    @Test void archiveUsesTheRequestDateAndMatchedGeometry() {
        var archive=archive(1800,300);
        assertEquals(36,archive.size());
        int count=0;
        for(var item:archive.entrySet()) {
            assertEquals(day,item.getKey().day());
            for(var link:item.getValue().links()) {
                count+=link.runs().size();
                var a=link.pair().from();
                var b=link.pair().to();
                assertEquals(item.getKey().fromCity(),a.city());
                assertEquals(item.getKey().toCity(),b.city());
                var geometry=RailGeometry.between(a,b);
                assertTrue(geometry.alongTrack());
                assertEquals(a.point(),geometry.points().getFirst());
                assertEquals(b.point(),geometry.points().getLast());
                assertEquals(geometry.points().reversed(),RailGeometry.between(b,a).points());
                for(var r:link.runs()) {
                    assertEquals(day,r.departure().atZone(Planner.ZONE).toLocalDate());
                    assertTrue(r.departure().isBefore(r.arrival()));
                }
            }
        }
        assertEquals(1460,count);
        assertFalse(archive.containsKey(new Key(day.plusDays(1),"扬州","南京")));
    }

    @Test void exactEntryBoundaryAndLastTrainAreCheckedToTheNanosecond() {
        var link=archive(1800,300).get(key).links().stream()
                .filter(t->t.pair().from().code().equals("YLH") && t.pair().to().code().equals("NJH"))
                .findFirst().orElseThrow();
        assertEquals("C3868",link.best(at("16:15")).number());
        assertEquals("C426",link.best(at("16:15").plusNanos(1)).number());
        assertNull(link.best(at("23:50")));
        assertNull(link.best(at("16:15").minus(Duration.ofDays(1))));
        assertNull(link.best(at("16:15").plus(Duration.ofDays(1))));
    }

    @Test void laterExpressBeatsAnEarlierDepartureAndStillOffersBackup() {
        var slow=parseRun(day,"D100","08:30","10:30","0");
        var fast=parseRun(day,"G100","08:55","09:35","0");
        var backup=parseRun(day,"C100","09:05","10:01","0");
        var link=new Link(new Pair(RailStation.ALL.get("YLH"),RailStation.ALL.get("NJH")),
                List.of(backup,slow,fast,fast),day,day,false,1800,300);
        assertEquals(fast,link.best(at("08:00")));
        assertEquals(backup,link.select(at("08:00"),1));
        assertEquals(backup,link.following(fast));
        assertNull(link.following(backup));
    }

    @Test void crossingMidnightDoesNotChangeTheBoardingDate() {
        var run=parseRun(day,"D182","23:19","00:31","1");
        assertEquals(72,Duration.between(run.departure(),run.arrival()).toMinutes());
        assertEquals(day.plusDays(1),run.arrival().atZone(Planner.ZONE).toLocalDate());
        assertNull(parseRun(day,"D182","23:19","00:31","0"));
        assertNull(parseRun(day,"D182","23:19","25:31","1"));
        assertNull(parseRun(day,"V123","07:00","08:00","0"));
        assertNull(type("K100",day));
        assertEquals("动车组",type("K100",RENUMBERING));
        assertEquals("动车组",type("T100",RENUMBERING));
    }

    @Test void finalEvaluationRebooksTheFeasibleTrainAfterADelayedFeeder() {
        var link=archive(1800,300).get(key).links().stream()
                .filter(t->t.pair().from().code().equals("YLH") && t.pair().to().code().equals("NJH"))
                .findFirst().orElseThrow();
        var a=link.pair().from();
        var b=link.pair().to();
        var bus=new Leg(Mode.BUS,"测试接驳","起点",a.label(),"客站",900,3000,0,"0600","2300",List.of());
        var train=new Leg(Mode.RAIL,"城际 C3868",a.label(),b.label(),b.label(),3000,98000,0,
                "","",List.of(a.point(),b.point()),true,List.of(),-1,link);
        var options=Planner.rank(List.of(new Candidate(List.of(bus,train))),at("16:00"),
                Map.of(new BusKey("起点","测试接驳","客站"),List.of(at("16:01"))),Map.of(),0,"fast");
        var best=options.getFirst();
        var ride=best.steps().get(1);
        assertEquals("C426",ride.railConnection().trainNumber());
        assertEquals(240,ride.railConnection().spareSeconds());
        assertEquals(at("17:42"),ride.end());
        assertEquals(at("17:47"),best.arrival());
        assertEquals(1,best.transfers());
    }

    private JsonNode fixture() throws Exception {
        return json.readTree("""
                {"status":true,"data":[
                  {"queryLeftNewDTO":{"station_train_code":"G7469","start_station_name":"盐城","end_station_name":"玉环",
                    "from_station_telecode":"YDU","from_station_name":"扬州东","to_station_telecode":"NKH",
                    "to_station_name":"南京南","start_time":"07:22","arrive_time":"08:21","day_difference":"0","lishi":"00:57"}},
                  {"queryLeftNewDTO":{"station_train_code":"D888","from_station_telecode":"YLH","from_station_name":"扬州东",
                    "to_station_telecode":"NJH","to_station_name":"南京","start_time":"08:00","arrive_time":"09:00","day_difference":"0"}},
                  {"buttonTextInfo":"停运","queryLeftNewDTO":{"station_train_code":"G123"}},
                  {"queryLeftNewDTO":{"station_train_code":"Z123"}}
                ]}
                """);
    }

    @Test void publicQueryUsesIntermediateStopsAndPublishedClocks() throws Exception {
        var table=parsePublic(fixture(),key,day,1800,300);
        assertEquals(1,table.links().size());
        var link=table.links().getFirst();
        assertEquals("扬州东",link.pair().from().name());
        assertEquals("南京南",link.pair().to().name());
        assertEquals(at("08:21"),link.runs().getFirst().arrival());
        assertThrows(ProviderError.class,()->parsePublic(json.readTree("{\"status\":false}"),key,day,1800,300));
    }

    @Test void onlineResultsAreIsolatedByDateAndCalendarWindowRollsAcrossYears() throws Exception {
        var calls=new AtomicInteger();
        var dates=new ArrayList<String>();
        var data=fixture();
        var remote=new Remote(json) {
            @Override JsonNode get(String endpoint,Map<String,String> params,int ttl) {
                calls.incrementAndGet();
                dates.add(params.get("leftTicketDTO.train_date"));
                assertEquals("YLH",params.get("leftTicketDTO.from_station"));
                assertEquals("NJH",params.get("leftTicketDTO.to_station"));
                assertEquals(4,params.size());
                return data;
            }
        };
        var svc=new RailService(remote,true,false,30,5);
        var notes=new HashSet<String>();
        var today=LocalDate.of(2026,12,24);
        var now=today.atTime(8,0).atZone(Planner.ZONE).toInstant();
        try(var io=Executors.newVirtualThreadPerTaskExecutor();var budget=new LiveQuery(io,3000,notes)) {
            var result=svc.schedule("扬州","南京",today,now,budget,notes);
            assertEquals("online",result.source());
            assertEquals(result.checkedAt(),svc.schedule("扬州东站","南京南站",today,now,budget,notes).checkedAt());
            assertTrue(svc.schedule("扬州站","南京南站",today,now,budget,notes).trains().isEmpty());
            assertEquals("online",svc.find(new Key(today.plusDays(14),"扬州","南京"),now,budget,notes).source());
            var late=svc.find(new Key(today.plusDays(15),"扬州","南京"),now,budget,notes);
            assertEquals("outside_window",late.source());
            assertTrue(late.table().links().isEmpty());
            assertEquals(List.of("2026-12-24","2027-01-07"),dates);
            assertEquals(2,calls.get());
        } finally { remote.close(); }
    }

    @Test void failuresOnlyFallBackToMatchingSnapshotsAndEmptyRepliesStayEmpty() {
        var remote=new Remote(json) {
            @Override JsonNode get(String url,Map<String,String> params,int ttl) {
                if("CZH".equals(params.get("leftTicketDTO.to_station")))
                    return json.createObjectNode().put("status",true).set("data",json.createArrayNode());
                throw new ProviderError("unavailable");
            }
        };
        var svc=new RailService(remote,true,false,30,5);
        var notes=new HashSet<String>();
        try(var io=Executors.newVirtualThreadPerTaskExecutor();var budget=new LiveQuery(io,3000,notes)) {
            var now=at("07:30");
            assertEquals("archive",svc.find(key,now,budget,notes).source());
            assertEquals("unavailable",svc.find(new Key(day.plusDays(1),"扬州","南京"),now,budget,notes).source());
            var noRows=svc.find(new Key(day,"扬州","常州"),now,budget,notes);
            assertEquals("online",noRows.source());
            assertTrue(noRows.table().links().isEmpty());
        } finally { remote.close(); }
    }
}
