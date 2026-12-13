package cn.njtransit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"transit.amap-key=","transit.mysql-url=","transit.coachCalendar=","transit.history-file=target/test-empty.jsonl"}) @AutoConfigureMockMvc
class ApiTest {
    @Autowired MockMvc mvc;
    @Test void forecastFromMapHasRequestedDeparture() throws Exception {
        mvc.perform(get("/api/routes").param("mode","forecast").param("departure","2030-05-06T08:10")
               .param("origin","wgs:118.814608,32.041328").param("destination","wgs:118.790700,32.045200"))
           .andExpect(status().isOk()).andExpect(jsonPath("$.mode").value("forecast"))
           .andExpect(jsonPath("$.asOf").value("2030-05-06T00:10:00Z")).andExpect(jsonPath("$.routes[0]").exists());
    }
    @Test void shapesJoinAtEveryStopAndIncludeBusRoadGeometry() throws Exception {
        var bytes=mvc.perform(get("/api/routes").param("mode","forecast").param("departure","2030-05-06T08:10"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.crs").value("WGS84"))
                .andReturn().getResponse().getContentAsByteArray();
        var routes=new com.fasterxml.jackson.databind.ObjectMapper().readTree(bytes).path("routes");
        boolean busTrack=false;
        for(var option:routes){
            com.fasterxml.jackson.databind.JsonNode previous=null;
            for(var step:option.path("steps")){
                var path=step.path("shape");
                org.junit.jupiter.api.Assertions.assertTrue(path.size()>=2);
                if(previous!=null)org.junit.jupiter.api.Assertions.assertEquals(previous,path.get(0));
                previous=path.get(path.size()-1);
                if(step.path("mode").asText().equals("BUS") && path.size()>10)busTrack=true;
            }
        }
        org.junit.jupiter.api.Assertions.assertTrue(busTrack);
    }

    @Test void nearbyMetroPicksKeepOnlyStationTransfer() throws Exception {
        mvc.perform(get("/api/routes").param("mode","forecast").param("departure","2030-05-06T08:00")
                .param("origin","wgs:118.778550,32.060724").param("destination","wgs:118.789795,32.043095"))
           .andExpect(jsonPath("$.routes[0].walkMeters").value(0))
           .andExpect(jsonPath("$.routes[0].seconds").value(555))
           .andExpect(jsonPath("$.routes[0].steps.length()").value(3))
           .andExpect(jsonPath("$.routes[0].steps[1].from").value("新街口"));
    }
    @Test void walkingRouteUsesAnExitAndRoadGeometry() throws Exception {
        mvc.perform(get("/api/routes").param("mode","forecast").param("departure","2030-05-06T08:00"))
            .andExpect(jsonPath("$.routes[0].steps[1].portals[0].action").value("出站"))
            .andExpect(jsonPath("$.routes[0].steps[1].shape[5].lng").isNumber())
            .andExpect(jsonPath("$.routes[0].steps[1].schematic").value(false));
    }
    @Test void noForecastWithoutValidDeparture() throws Exception {
        mvc.perform(get("/api/routes").param("mode","forecast")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/routes").param("mode","forecast").param("departure","2000-01-01T07:00")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/routes").param("mode","replay")).andExpect(status().isBadRequest());
    }
    @Test void invalidInputsAreRejected() throws Exception {
        mvc.perform(get("/api/routes").param("maxWalk","-1")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/routes").param("mode","forecast").param("departure","2030-05-06T08:10")
                .param("origin","wgs:10,30")).andExpect(status().isBadRequest());
    }
    @Autowired LocalNetwork network;

    @Test void duplicatePlaceNamesAreSelectableWithoutSilentlyOverwriting() throws Exception {
        var options=network.suggest("扬州·人民医院").stream().filter(v->v.startsWith("扬州·人民医院（")).toList();
        org.junit.jupiter.api.Assertions.assertEquals(3,options.size());
        var ids=network.suggestions("扬州·人民医院").stream().limit(3).map(PlaceIndex.Suggestion::id).toList();
        org.junit.jupiter.api.Assertions.assertEquals(3,ids.stream().distinct().count());
        org.junit.jupiter.api.Assertions.assertTrue(ids.stream().allMatch(id->id.startsWith("stop:") && network.canResolve(id)));
        mvc.perform(get("/api/map/names").param("q","扬州·人民医院").param("details","true"))
            .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(ids.getFirst()));
        for(var suggestion:options) {
            org.junit.jupiter.api.Assertions.assertTrue(network.canResolve(suggestion));
            org.junit.jupiter.api.Assertions.assertTrue(network.requiresLocal(suggestion));
        }
        mvc.perform(get("/api/routes").param("origin","扬州·人民医院").param("mode","forecast")
                .param("departure","2030-05-06T08:00"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("同名")));
        mvc.perform(get("/api/status")).andExpect(jsonPath("$.coachDates").isArray())
                .andExpect(jsonPath("$.demo").value(false));
    }

    @Test void offlineFallbackUsesLocalGeometryAndRejectsUnconvertibleCoordinates(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        var h=new History(new com.fasterxml.jackson.databind.ObjectMapper(),dir.resolve("unused").toString());
        var amap=new Amap(null,"test") {
            @Override Model.Point locate(String q) {throw new ProviderError("unavailable");}
        };
        var feeds=new Feeds(null,amap) {
            @Override java.util.List<java.time.Instant> arrivals(Model.BusKey key,java.time.Instant t) {return java.util.List.of();}
        };
        var service=new TransitService(amap,feeds,java.time.Clock.fixed(Corridor.REPLAY,Planner.ZONE),false,
                new Forecast(h),network,h);
        try {
            var result=service.plan("明故宫","总统府","live","",3000,"fast");
            org.junit.jupiter.api.Assertions.assertEquals("WGS84",result.crs());
            org.junit.jupiter.api.Assertions.assertFalse(result.routes().isEmpty());
            org.junit.jupiter.api.Assertions.assertTrue(result.notes().stream().anyMatch(n->n.contains("改用本地")));
            org.junit.jupiter.api.Assertions.assertThrows(ProviderError.class,()->
                    service.plan("118.813,32.040","118.791,32.045","live","",3000,"fast"));
        } finally { service.close(); h.close(); }
    }
}
