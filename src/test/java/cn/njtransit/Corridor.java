package cn.njtransit;

import static cn.njtransit.Model.*;
import java.time.*;
import java.util.*;

final class Corridor {
    static final String START="明故宫", END="总统府";
    static final BusKey BUS=new BusKey(START,"65路","宁工新寓");
    static final Instant REPLAY=LocalDateTime.of(2026,12,1,8,30).atZone(Planner.ZONE).toInstant();
    static boolean matches(String start,String end) { return START.equals(start) && END.equals(end); }
    static List<Candidate> routes() {
        // Pilot itinerary times and distances are approximate. Operating window is deliberately
        // restricted to daytime for this curated corridor, independent of published first/last trains.
        Leg bus=new Leg(Mode.BUS,"65路",START,END,BUS.direction(),590,2500,360,"0700","2000",List.of());
        Leg metro=new Leg(Mode.METRO,"地铁2号线",START,"大行宫","鱼嘴",315,2300,180,"0700","2000",List.of());
        return List.of(
                new Candidate(List.of(Amap.walk("明故宫出发点","明故宫",105,125),bus,Amap.walk(END,"总统府入口",48,55))),
                new Candidate(List.of(Amap.walk("明故宫出发点","明故宫",210,240),metro,Amap.walk("大行宫","总统府入口",285,360))),
                new Candidate(List.of(Amap.walk("明故宫出发点","总统府入口",1980,2400))));
    }
}