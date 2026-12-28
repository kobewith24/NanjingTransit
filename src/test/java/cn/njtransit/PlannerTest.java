package cn.njtransit;

import static cn.njtransit.Model.*;
import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class PlannerTest {
    final Instant now=Corridor.REPLAY;
    final ObjectMapper json=new ObjectMapper();
    @Test void excessiveDistanceTimeAndTransfersTogetherIndicateDetour(){
        var ride=new Step(Mode.BUS,"1","a","b","b",10000,now,now.plusSeconds(1800),0,"","",List.of(),false,List.of());
        var fastest=new Option(1800,400,0,now.plusSeconds(1800),List.of(ride));
        assertTrue(Planner.detour(new Option(5500,100,1,now.plusSeconds(5500),List.of(ride,ride)),fastest));
        assertFalse(Planner.detour(new Option(5400,100,1,now.plusSeconds(5400),List.of(ride,ride)),fastest));
    }
    Option best(List<Instant> departures) {
        return Planner.rank(Corridor.routes(),now,Map.of(Corridor.BUS,departures),Map.of(),5000,"fast").getFirst();
    }
    @Test void catchableBusWins() {
        var r=best(List.of(now.plusSeconds(150)));
        assertEquals("65路",r.steps().get(1).line());
        assertEquals(45,r.steps().get(1).waitSeconds());
    }
    @Test void missedBusTriggersMetro() {
        var r=best(List.of(now.plusSeconds(60),now.plusSeconds(840)));
        assertEquals(Mode.METRO,r.steps().get(1).mode());
    }
    @Test void onlyMissedDepartureIsExcluded() {
        var r=Planner.rank(Corridor.routes(),now,Map.of(Corridor.BUS,List.of(now.plusSeconds(60))),Map.of(),5000,"fast");
        assertTrue(r.stream().flatMap(o->o.steps().stream()).noneMatch(s->s.mode()==Mode.BUS));
    }
    @Test void filterAppliesToWholeItinerary() {
        assertTrue(Planner.rank(Corridor.routes(),now,Map.of(),Map.of(),100,"walk").isEmpty());
    }
    @Test void onlyShortEndpointConnectionsAreFree() {
        var train=new Leg(Mode.METRO,"1号线","A","B","",120,1000,0,"","",List.of());
        var shortWalk=Amap.walk("B","C",41,49);
        var route=new Candidate(List.of(Amap.walk("起点","A",42,50),train,shortWalk));
        var option=Planner.rank(List.of(route),now,Map.of(),Map.of(),50,"walk").getFirst();
        assertEquals(50,option.walkMeters());
        assertEquals(162,option.seconds());
        assertEquals(2,option.steps().size());
        var walkOnly=Planner.rank(List.of(new Candidate(List.of(shortWalk))),now,Map.of(),Map.of(),50,"walk");
        assertEquals(49,walkOnly.getFirst().walkMeters());
    }
    @Test void fiveFastestAreNotDisplacedByASlowerMode() {
        var candidates = new ArrayList<Candidate>();
        for (int i=1; i<=6; i++) {
            var leg = new Leg(i==6?Mode.METRO:Mode.BUS,"测试"+i,"A","B","B",i*60,500,0,"","",List.of());
            candidates.add(new Candidate(List.of(leg)));
        }
        assertEquals(List.of(60,120,180,240,300), Planner.rank(candidates,now,Map.of(),Map.of(),500,"fast")
                .stream().map(Option::seconds).toList());
    }

    @Test void mixedTransferUsesTimeAfterWalk() {
        var a = new Leg(Mode.METRO,"3号线","A","B","",180,1000,0,"","",List.of());
        var b = new Leg(Mode.BUS,"1路","C","D","E",200,1200,0,"","",List.of());
        var route = new Candidate(List.of(a,Amap.walk("B","C",80,70),b));
        var times=Map.of(new BusKey("C","1路","E"),List.of(now.plusSeconds(230),now.plusSeconds(320)));
        var r=Planner.rank(List.of(route),now,times,Map.of(),100,"fast").getFirst();
        assertEquals(60,r.steps().getLast().waitSeconds());
        assertEquals(520,r.seconds()); assertEquals(1,r.transfers());
    }
    @Test void operatingHoursCanCrossMidnight() {
        Instant midnight=LocalDateTime.of(2026,12,2,0,10).atZone(Planner.ZONE).toInstant();
        assertTrue(Planner.inService(midnight,"0630","0030"));
        assertFalse(Planner.inService(midnight,"0630","2330"));
    }
    @Test void unknownHoursCannotCreateNightBusesButAnObservedBoardingCan() {
        var night=LocalDateTime.of(2026,12,7,23,0).atZone(Planner.ZONE).toInstant();
        for (var city : Region.cities) {
            String line=city.name()+"·测试线路";
            var leg=new Leg(Mode.BUS,line,"甲","乙","乙",1800,10000,360,"","",List.of());
            var choices=List.of(new Candidate(List.of(leg)));
            assertTrue(Planner.rank(choices,night,Map.of(),Map.of(),5000,"fast").isEmpty());
            var key=new BusKey("甲",line,"乙");
            assertEquals("到站预报",Planner.rank(choices,night,Map.of(key,List.of(night.plusSeconds(90))),
                    Map.of(),5000,"fast").getFirst().steps().getFirst().waitSource());
        }
        assertFalse(Planner.inService(night,"1700","1700"));
        assertFalse(Planner.inService(night,"0600",""));
        assertTrue(Planner.inService(night,"2200","0130"));
    }
    @Test void publicNightWindowUsesTheServiceDayThatStartedBeforeMidnight() {
        var time=LocalDateTime.of(2026,12,8,0,25).atZone(Planner.ZONE);
        var day=HubTime.serviceDay("Y7路夜间","宜悦街",time.toInstant(),0,"南京",time.toLocalDate(),
                HubTime.on("Y7路夜间","宜悦街",time.toLocalDate()));
        assertEquals(time.toLocalDate().minusDays(1),day.date());
        assertTrue(day.withinWindow(time.toInstant(),0));
        assertEquals(120,day.table().next(LocalTime.of(3,43),"2250",360).seconds());
        assertFalse(new HubTime.ServiceDay(time.toLocalDate(),day.table()).withinWindow(time.toInstant(),0));
        assertFalse(day.withinWindow(time.plusHours(5).toInstant(),0));
    }
    @Test void arrivalsInSecondsAndMillisecondsAreFilteredByTheSameClock() throws Exception {
        var eta=now.plusSeconds(240);
        var data=json.readTree("""
            {"code":0,"data":{"city":"南京","station":"明故宫","updated_at":"2026-12-01 08:30:00",
             "lines":[{"line":"65路","terminal":"宁工新寓","buses":[
              {"arrival_timestamp":%d},{"arrival_timestamp":"%d"},{"arrival_timestamp":%d},
              {"arrival_timestamp":%d},{"arrival_timestamp":%d,"status":"已过站"}]}]}}
            """.formatted(eta.getEpochSecond(),eta.toEpochMilli(),eta.plusSeconds(30).getEpochSecond(),
                    now.minusSeconds(1).getEpochSecond(),eta.plusSeconds(42).getEpochSecond()));
        assertEquals(List.of(eta,eta.plusSeconds(30)),Feeds.parseArrivals(data,Corridor.BUS,now));
    }

    @Test void aMissedObservationDoesNotCancelLaterTimetabledBuses() {
        var start=LocalDateTime.parse("2026-12-14T08:38").atZone(Planner.ZONE).toInstant();
        var bus=new Leg(Mode.BUS,"扬州·10路","A","B","公交四公司",300,1300,360,
                "0540","1740",List.of(),false,List.of(),0);
        var key=new BusKey(bus.from(),bus.line(),bus.direction());
        var route=new Candidate(List.of(Amap.walk("出发地","A",180,210),bus));
        var observed=List.of(start.plusSeconds(120));
        var next=Planner.rank(List.of(route),start,Map.of(key,observed),Map.of(),500,"fast").getFirst().steps().getLast();
        assertEquals(LocalTime.of(9,10),next.board().atZone(Planner.ZONE).toLocalTime());
        assertTrue(next.waitSource().contains("发车表"));
        var later=List.of(start.plusSeconds(270),start.plusSeconds(120));
        var live=Planner.rank(List.of(route),start,Map.of(key,later),Map.of(),500,"fast").getFirst().steps().getLast();
        assertEquals(start.plusSeconds(270),live.board());
        assertEquals("到站预报",live.waitSource());
        var evening=start.plusSeconds(9*3600);
        assertTrue(Planner.rank(List.of(route),evening,Map.of(key,List.of(evening.plusSeconds(120))),
                Map.of(),500,"fast").isEmpty());
    }

    @Test void feedsIgnoreOtherDirectionsAndStaleSnapshots() throws Exception {
        var data=json.readTree("""
          {"code":0,"data":{"city":"南京","station":"明故宫","updated_at":"2026-12-01 08:30:00","lines":[
            {"line":"65路","terminal":"双桥门东","buses":[{"arrival_time":"2026-12-01 08:32"}]},
            {"line":"65路","terminal":"宁工新寓（东站台）","buses":[{"arrival_time":"2026-12-01 08:34"}]}]}}
          """);
        assertEquals(List.of(now.plusSeconds(240)),Feeds.parseArrivals(data,Corridor.BUS,now));
        assertTrue(Feeds.parseArrivals(data,Corridor.BUS,now.plusSeconds(180)).isEmpty());
    }
    @Test void roadMustMatchBusDirection() throws Exception {
        var leg=new Leg(Mode.BUS,"1路","A","B","C",80,940,0,"","",Amap.shape("118.80,32.04;118.81,32.04"));
        var roads=json.readTree("""
          [{"speed":"10","polyline":"118.80,32.04;118.81,32.04"}]""");
        assertTrue(Feeds.applySpeeds(leg,roads).seconds()>300);
        var opposite=json.readTree("""
          [{"speed":"10","polyline":"118.81,32.04;118.80,32.04"}]""");
        assertNull(Feeds.applySpeeds(leg,opposite));
    }
    @Test void parseAmapSegmentWithFinalWalk() throws Exception {
        var data=json.readTree("""
          {"route":{"origin":"118.800,32.040","destination":"118.831,32.045","transits":[{"segments":[{"walking":{"distance":"120","duration":"100","steps":[{"polyline":"118.800,32.040;118.800,32.041;118.801,32.041"}]},"bus":{"buslines":[{
          "name":"65路(双桥门东--宁工新寓)","duration":"600","distance":"2400","departure_stop":{"name":"明故宫","location":"118.801,32.041"},
          "polyline":"118.801,32.041;118.821,32.042;118.830,32.045","arrival_stop":{"name":"总统府","location":"118.830,32.045"}}]}},{"walking":{"distance":"70","duration":"55"},"bus":{"buslines":[]}}]}]}}
          """);
        var legs=Amap.parseTransit(data,"A","B").getFirst().legs();
        assertEquals(3,legs.getFirst().shape().size());
        assertFalse(legs.getFirst().schematic());
        assertEquals(legs.getFirst().shape().getLast(),legs.get(1).shape().getFirst());
        assertEquals(legs.get(1).shape().getLast(),legs.getLast().shape().getFirst());
        assertTrue(legs.getLast().schematic());
        assertEquals(3,legs.size());assertEquals("宁工新寓",legs.get(1).direction());assertEquals("B",legs.getLast().to());
    }
    @Test void aSlowerArrivalCanBeTheOnlyOneWithinTheWalkLimit() {
        var front=new java.util.ArrayList<LocalNetwork.Label>();
        LocalNetwork.addArrival(front,new LocalNetwork.Label(null,null,1200,900));
        LocalNetwork.addArrival(front,new LocalNetwork.Label(null,null,1500,500));
        LocalNetwork.addArrival(front,new LocalNetwork.Label(null,null,1380,300));
        LocalNetwork.addArrival(front,new LocalNetwork.Label(null,null,1400,750));
        assertEquals(2,front.size());
        assertEquals(List.of(1380),front.stream().filter(l->l.walked()+400<=1000)
                .map(LocalNetwork.Label::seconds).toList());
    }

    @Test void primitiveDayIndexMatchesCalendarIncludingUnknownYears() {
        for(int i=0;i<1500;i++) {
            var date=LocalDate.of(2025,1,1).plusDays(i);
            assertEquals(TravelDay.of(date).working(),TravelDay.workingOn(date.toEpochDay()));
        }
    }
}
