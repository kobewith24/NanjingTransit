package cn.njtransit;

import static cn.njtransit.Model.*;
import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class CityRoutingTest {
    // Static upstream responses exercise the entire city branch without paid credentials.
    @Test void multipleLinesAtSameStopCompeteUsingArrivals(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        var mapper=new ObjectMapper();
        var http=new Remote(mapper) {
            @Override JsonNode get(String url,Map<String,String> p,int ttl) {
                String body;
                if(url.contains("transit/integrated")) body="""
                    {"status":"1","route":{"transits":[{"segments":[{"walking":{"distance":"120","duration":"100"},
                    "bus":{"buslines":[{"name":"1路(甲--乙)","duration":"600","departure_stop":{"name":"明故宫"},
                    "arrival_stop":{"name":"总统府"}},{"name":"65路(甲--宁工新寓)","duration":"400","departure_stop":{"name":"明故宫"},
                    "arrival_stop":{"name":"总统府"}}]}}]}]}}
                    """;
                else if(url.contains("walking")) body="""
                    {"status":"1","route":{"paths":[{"distance":"2700","duration":"2000"}]}}
                    """;
                else if(url.contains("bus-realtime")) body="""
                    {"code":0,"data":{"station":"明故宫","city":"南京","lines":[{"line":"1路","terminal":"乙",
                    "buses":[{"arrival_time":"2026-12-01 08:31"}]},{"line":"65路","terminal":"宁工新寓",
                    "buses":[{"arrival_time":"2026-12-01 08:33"}]}]}}
                    """;
                else throw new AssertionError(url);
                try { return mapper.readTree(body); } catch(Exception e) {throw new AssertionError(e);}
            }
        };
        Amap amap=new Amap(http,"fixture-key");
        var history=new History(mapper.findAndRegisterModules(),dir.resolve("history.jsonl").toString());
        var service=new TransitService(amap,new Feeds(http,amap),Clock.fixed(Corridor.REPLAY,ZoneOffset.UTC),false,new Forecast(history),new LocalNetwork(mapper),history);
        try {
            var r=service.plan("118.813,32.040","118.791,32.045","live","normal",5000,"fast");
            assertEquals(2,r.routes().size());
            assertEquals("65路",r.routes().getFirst().steps().get(1).line());
            assertEquals(580,r.routes().getFirst().seconds());
        } finally { service.close(); }
    }
    @Test void waitingThresholdMakesArrivalsEqual() {
        var now=Corridor.REPLAY;
        var options=Planner.rank(Corridor.routes(),now,Map.of(Corridor.BUS,List.of(now.plusSeconds(150))),Map.of(),5000,"fast");
        var d=new Result("replay",now,"明故宫","总统府",options,List.of()).decision();
        assertNotNull(d);
        assertEquals(now.plusSeconds(352),d.latestBoard());
        assertTrue(d.expectedBoard().isBefore(d.latestBoard()));
    }
}