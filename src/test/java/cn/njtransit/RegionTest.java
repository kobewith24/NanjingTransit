package cn.njtransit;

import java.time.*;
import java.util.List;
import java.nio.file.Path;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static cn.njtransit.Model.*;

class RegionTest {
    @Test void libraryToPalaceUsesScheduledCoachAndHubTransfer() throws Exception {
        var mapper=new ObjectMapper();
        var net=new LocalNetwork(mapper);
        var forecast=new Forecast(new History(mapper,dir.resolve("samples").toString()));
        Instant when=LocalDateTime.of(2026,12,8,15,44).atZone(Planner.ZONE).toInstant();
        for(Forecast model:new Forecast[]{null,forecast}){
            var candidates=net.routes("wgs:119.36677,32.39417","总统府",5000,when,model);
            var options=Planner.rank(candidates,when,java.util.Map.of(),java.util.Map.of(),5000,"fast",model,when);
            var best=options.getFirst();
            var lines=best.steps().stream().map(Step::line).toList();
            assertTrue(lines.contains("扬州西—南京南（购票）"), lines.toString());
            assertTrue(lines.contains("地铁3号线"),lines.toString());
            assertTrue(options.stream().anyMatch(o->o.steps().stream()
                    .anyMatch(s->s.line().equals("扬州·仪征99路"))));
            assertTrue(best.seconds()<190*60 && best.walkMeters()<=5000);
            assertTrue(best.steps().stream().anyMatch(s->s.portals().stream().anyMatch(p->p.action().equals("枢纽内换乘"))));
        }
    }
    @Test void ticketCalendarAndBufferUseTheBoardingDate() {
        var service = Coaches.routes.get("扬州西—南京南（购票）");
        var ready = LocalDateTime.of(2026,12,8,16,10).atZone(Planner.ZONE).toInstant();
        assertEquals(600, service.next(ready).seconds());
        assertEquals(3600, service.next(ready.plusNanos(1)).seconds());
        assertEquals(-1, service.next(ready.plus(Duration.ofDays(5))).seconds());
        var step = new Step(Mode.BUS, service.line(), service.start(), service.end(), service.end(), 1000,
                ready.plusSeconds(600), ready.plusSeconds(6600), 600, "", "", List.of(), false, List.of());
        assertEquals(0, step.coachConnection().spareSeconds());
        assertEquals("17:10", step.coachConnection().followingDeparture());
    }

    @Test void ningmaExpressUsesWeekdayDirectionAndIntermediateStopOffset() {
        var t = LocalDateTime.of(2026,12,8,7,8).atZone(Planner.ZONE).toInstant();
        assertEquals(60, NingmaExpress.waitSeconds("西善桥", t, "0600"));
        assertEquals(6720, NingmaExpress.waitSeconds("马鞍山·太白", t, "0600"));
        assertEquals(6720, NingmaExpress.waitSeconds("西善桥", t.plus(Duration.ofDays(4)), "0600"));
        var at = LocalDateTime.of(2026,12,8,16,8).atZone(Planner.ZONE).toInstant();
        assertEquals(120, NingmaExpress.waitSeconds("西善桥", at, "0610"));
        assertEquals(-1, NingmaExpress.waitSeconds("西善桥", at, "0600"));
    }
    @Test void catchableDepartureAndLastService() {
        var trip=Coaches.routes.get("扬州西—南京南（购票）");
        var deadline=Instant.parse("2026-12-04T08:10:00Z");
        assertEquals(600,trip.next(deadline).seconds());
        assertEquals(3599,trip.next(deadline.plusSeconds(1)).seconds());
        assertEquals(-1,trip.next(deadline.plusSeconds(3001)).seconds());
        assertEquals(600,BorderBus.estimate("镇江·606路","经天路地铁站",deadline,360,"0620").seconds());
        assertEquals(1200,BorderBus.estimate("镇江·606路","经天路地铁站",deadline,360,"0630").seconds());
    }
    @Test void datedHubDeparturesUseDirectionAndOffset(){
        var schedule=HubTime.find("427路","林场地铁站");
        assertEquals(120,schedule.next(LocalTime.of(9,18),"0640",360).seconds());
        assertEquals(-1,schedule.next(LocalTime.of(17,11),"0640",360).seconds());
        assertEquals(600,HubTime.find("129路","南京南站").next(LocalTime.NOON,"",360).seconds());
        assertNull(HubTime.find("129路","不存在的方向"));
    }
    @Test void nonNanjingCoachAndAirportConnections(){
        Instant t=LocalDateTime.of(2026,12,4,7,30).atZone(Planner.ZONE).toInstant();
        assertEquals(1800,Coaches.routes.get("宣城总站—常州总站（购票）").next(t).seconds());
        var airport=Coaches.routes.get("禄口机场—常州总站（购票）").next(t);
        assertTrue(airport.note().contains("待核实"));
        assertEquals(165*60,airport.seconds());
    }
    @Test void seasonalXuanchengConnections(){
        var calendar=HubTime.season("宣城·122路","宣城客运东站",12);
        assertEquals(-1,calendar.next(LocalTime.of(17,0),"0700",360).seconds());
        assertEquals(2700,HubTime.season("宣城·122路","宣城客运东站",5).waitSeconds());
        assertEquals("1730",HubTime.season("宣城·118路","明镜湖公园南门",3).last());
        assertEquals("1800",HubTime.season("宣城·118路","狸桥镇政府",3).last());
    }
    @TempDir Path dir;
    Instant start=LocalDateTime.of(2026,12,4,8,0).atZone(Planner.ZONE).toInstant();
    @Test void unmappedResidentialInteriorAndCityWallAt1522() throws Exception {
        var mapper=new ObjectMapper();
        var net=new LocalNetwork(mapper);
        var forecast=new Forecast(new History(mapper,dir.resolve("samples").toString()));
        Instant when=LocalDateTime.of(2026,12,3,15,22).atZone(Planner.ZONE).toInstant();
        String estate="wgs:119.20328,32.28347", ticket="wgs:118.78219,32.07291";
        for(Forecast model:new Forecast[]{null,forecast}){
            for(var journey:List.of(List.of(estate,ticket),List.of(ticket,estate))){
                var candidates=net.routes(journey.getFirst(),journey.getLast(),5000,when,model);
                var ranked=Planner.rank(candidates,when,java.util.Map.of(),java.util.Map.of(),5000,"fast",model,when);
                assertFalse(ranked.isEmpty(),journey.toString());
                var best=ranked.getFirst();
                assertTrue(best.walkMeters()<=5000);
                var walk=journey.getFirst().equals(estate)?best.steps().getFirst():best.steps().getLast();
                assertTrue(walk.portals().stream().anyMatch(p->p.estimatedMeters()>0 && p.estimatedMeters()<=walk.meters()));
                assertTrue(best.steps().stream().anyMatch(step->step.line().equals("扬州·仪征99路")));
            }
        }
        var walks=net.routes("玄武门",ticket,1000,when);
        assertTrue(walks.stream().anyMatch(c->c.legs().size()==1 && c.legs().getFirst().mode()==Mode.WALK));
        assertTrue(net.routes(estate,ticket,100,when).isEmpty());
    }
    @Test void cityBoundariesAndSeparateTrafficProfiles(){
        assertEquals("扬州",Region.require(new Point(119.416,32.395),false).name());
        assertEquals("滁州",Region.require(new Point(118.31,32.305),false).name());
        assertThrows(IllegalArgumentException.class,()->Region.require(new Point(118.38,31.33),false)); // Wuhu
        assertNotEquals(RoadProfile.factor("镇江",true,18), RoadProfile.factor("扬州",true,18));
        assertFalse(RoadProfile.available("滁州"));
        assertEquals(1.0,RoadProfile.factor("滁州",true,18));
    }
    @Test void cityFeedNeverMatchesANamesake() throws Exception {
        var root=new ObjectMapper().readTree("{\"code\":0,\"data\":{\"city\":\"南京\",\"station\":\"广场\"}}");
        assertTrue(Feeds.parseArrivals(root,new BusKey("扬州·广场","扬州·1路","火车站"),start).isEmpty());
        assertEquals("扬州",Region.operator("扬州·1路").name());
        assertEquals("1路",Region.bare("扬州·1路"));
    }
    @Test void sparseServiceIsNotTreatedAsFrequentBus(){
        assertEquals(1800,BorderBus.estimate("宣城·狸高毗邻1路","狸桥",start,360).seconds());
        assertEquals(-1,BorderBus.estimate("宣城·狸高毗邻1路","狸桥",start.plusSeconds(36000),360).seconds());
        assertEquals(600,BorderBus.estimate("扬州·仪征99路","仪征客运枢纽",start,360).seconds());
    }
    @Test void crossCityLinksAndChangzhouMetro() throws Exception {
        var mapper=new ObjectMapper();
        var net=new LocalNetwork(mapper);
        var forecast=new Forecast(new History(mapper,dir.resolve("obs").toString()));
        for(var t:List.of(
            List.of("西善桥","马鞍山·太白","地铁S2号线"),
            List.of("林场","滁州·琅琊山","滁州·地铁S4号线"),
            List.of("马群","句容","地铁S6号线"),
            List.of("高淳","常州·强埠小学","常州·溧阳63路"),
            List.of("高淳枢纽站","宣城·狸桥镇政府","宣城·狸高毗邻1路"),
            List.of("常州·森林公园","常州·五一路","常州·地铁2号线"),
            List.of("南京南站","扬州·西部客运枢纽","扬州·仪征99路"))) {
            var choices=net.routes(t.get(0),t.get(1),5000,start,forecast);
            assertTrue(choices.stream().flatMap(c->c.legs().stream()).anyMatch(l->l.line().equals(t.get(2))),t.toString());
        }
    }
}
