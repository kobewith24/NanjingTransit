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
        var link=graph.route(origin,terminal,220,"扬州",true);
        assertEquals(1888,link.ride().meters());
        assertEquals(227,link.ride().seconds());
        assertEquals(300,link.ride().waitEstimate());
        assertEquals(List.of(graph.point(0),graph.point(1),graph.point(2)),link.ride().shape());
        assertNull(graph.route(origin,terminal,219,"扬州",true));
        assertNull(graph.route(terminal,origin,5000,"扬州",false));
        assertNull(graph.route(origin,List.of(curb(3,50)),5000,"扬州",true));
        assertNull(graph.route(List.of(),terminal,5000,"扬州",true));
        assertThrows(IOException.class,()->new TaxiRoads(new DataInputStream(new ByteArrayInputStream(new byte[4]))));
    }

    @Test void standaloneCarsAndCarsBetweenLocalRidesAreRejected() throws Exception {
        var car=fixture().route(List.of(curb(0,0)),List.of(curb(2,0)),0,"南京",true).ride();
        var city=new Leg(Mode.BUS,"1路","甲","乙","丙",600,2000,300,"0600","2200",List.of());
        var pay=new Leg(Mode.BUS,"扬州西—南京南（购票）","乙","丙","丙",6000,90000,0,"","",List.of());
        assertTrue(Taxi.valid(new Candidate(List.of(car,pay))));
        for(var itinerary:List.of(List.of(car),List.of(car,city),List.of(pay,car),List.of(car,city,pay),
                List.of(city,car,pay),List.of(car,pay,pay))) {
            var candidate=new Candidate(itinerary);
            assertFalse(Taxi.valid(candidate));
            assertTrue(Planner.rank(List.of(candidate),Corridor.REPLAY,Map.of(),Map.of(),5000,"fast").isEmpty());
        }
        assertTrue(Taxi.seconds(car,LocalDateTime.parse("2026-12-14T08:00").atZone(Planner.ZONE).toInstant())
                > Taxi.seconds(car,LocalDateTime.parse("2026-12-14T12:00").atZone(Planner.ZONE).toInstant()));
    }
}
