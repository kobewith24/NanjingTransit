package cn.njtransit;

import java.io.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static cn.njtransit.Model.*;
import static org.junit.jupiter.api.Assertions.*;

class TaxiRoadsTest {
    // Three sites along a one-way public road, plus an isolated point.
    private TaxiRoads fixture() throws Exception {
        var bytes=new ByteArrayOutputStream();
        try(var out=new DataOutputStream(bytes)) {
            out.writeInt(0x4e4a5431);out.writeInt(4);out.writeInt(2);
            for(int i=0;i<4;i++) {
                out.writeInt(119000000+i*10000);out.writeInt(32000000);out.writeBoolean(i!=1);
            }
            for(int i=0;i<2;i++) { out.writeInt(i);out.writeInt(i+1);out.writeByte(30); }
        }
        return new TaxiRoads(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
    }

    private TaxiRoads.Curb curb(int id,int walk) {
        return new TaxiRoads.Curb(id,Amap.walk("甲","乙",walk,walk));
    }

    @Test void directedRoadsOnlyAndNoInventedFallback() throws Exception {
        var graph=fixture();
        assertEquals(List.of(0),graph.nearby(graph.point(0),40));
        assertTrue(graph.nearby(graph.point(1),40).isEmpty());
        var origin=List.of(curb(0,120));
        var terminal=List.of(curb(2,100));
        var link=graph.route(origin,terminal,220,"扬州",true,null);
        assertEquals(1888,link.ride().meters());
        assertEquals(227,link.ride().seconds());
        assertEquals(300,link.ride().waitEstimate());
        assertEquals(List.of(graph.point(0),graph.point(1),graph.point(2)),link.ride().shape());
        assertNull(graph.route(origin,terminal,219,"扬州",true,null));
        assertNull(graph.route(terminal,origin,5000,"扬州",false,null));
        assertNull(graph.route(origin,List.of(curb(3,50)),5000,"扬州",true,null));
        assertNull(graph.route(List.of(),terminal,5000,"扬州",true,null));
        assertThrows(IOException.class,()->new TaxiRoads(new DataInputStream(new ByteArrayInputStream(new byte[4]))));
    }

    @Test void standaloneCarsAndCarsBetweenLocalRidesAreRejected() throws Exception {
        var car=fixture().route(List.of(curb(0,0)),List.of(curb(2,0)),0,"南京",true,null).ride();
        var city=new Leg(Mode.BUS,"1路","甲","乙","丙",600,2000,300,"0600","2200",List.of());
        var pay=new Leg(Mode.BUS,"扬州西—南京南（购票）","乙","丙","丙",6000,90000,0,"","",List.of());
        assertTrue(Taxi.valid(new Candidate(List.of(car,pay))));
        for(var itinerary:List.of(List.of(car),List.of(car,city),List.of(pay,car),List.of(car,city,pay),
                List.of(city,car,pay),List.of(car,pay,pay))) {
            var candidate=new Candidate(itinerary);
            assertFalse(Taxi.valid(candidate));
            assertTrue(Planner.rank(List.of(candidate),Corridor.REPLAY,Map.of(),Map.of(),5000,"fast").isEmpty());
        }
    }

    private static Leg car(String direction,int seconds,Integer alternative,int curb) {
        return new Leg(Mode.TAXI,direction,"路边","站区","滁州",seconds,4500,300,"","",List.of(),false,
                List.of(),-1,null,new Taxi.Walking(alternative,curb));
    }

    @Test void compareDistanceNotRideTimeAndDoNotCountCurbWalksTwice() {
        var start=LocalDateTime.parse("2026-12-14T07:15").atZone(Planner.ZONE).toInstant();
        var approach=Amap.walk("小区","上车点",120,140);
        var toStation=Amap.walk("下车点","车站",70,60);
        var coach=new Leg(Mode.BUS,"扬州西—南京南（购票）","乙","丙","丙",6000,90000,0,"","",List.of());
        var finish=Amap.walk("丙","终点",240,300);
        for(int drive:List.of(120,599,600,1200)) {
            var taxi=car(Taxi.START,drive,700,200);
            var choice=List.of(new Candidate(List.of(approach,taxi,toStation,coach,finish)));
            // Walking all the way to the coach costs 700 + 300 m. A taxi
            // leaves 140 + 60 + 300 m. Exactly 1 km permits walking instead.
            assertTrue(Planner.rank(choice,start,Map.of(),Map.of(),1000,"fast").isEmpty());
            assertTrue(Planner.rank(choice,start,Map.of(),Map.of(),499,"fast").isEmpty());
            for(int limit:List.of(500,999)) {
                var best=Planner.rank(choice,start,Map.of(),Map.of(),limit,"fast").getFirst();
                assertEquals(500,best.walkMeters());
                assertEquals(drive,best.taxi().rideSeconds());
                assertEquals(300,best.taxi().waitSeconds());
            }
        }
    }

    @Test void eachEndMustNeedItsOwnCarAndFitTheCombinedLimit() {
        var a=car(Taxi.START,300,800,100);
        var b=car(Taxi.END,900,1200,200);
        var two=new Candidate(List.of(a,b));
        assertFalse(Taxi.needed(two,300,299));
        assertTrue(Taxi.needed(two,300,999));
        assertFalse(Taxi.needed(two,300,1000));
        assertFalse(Taxi.needed(new Candidate(List.of(b)),200,1200));
        assertTrue(Taxi.needed(new Candidate(List.of(b)),200,1199));
        assertTrue(new Taxi.Walking(null,300).needsCar(300,500));
        assertFalse(new Taxi.Walking(null,300).needsCar(300,299));
    }
}
