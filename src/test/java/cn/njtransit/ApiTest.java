package cn.njtransit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"transit.amap-key=","transit.rail-online=false","transit.mysql-url=","transit.coachCalendar=","transit.history-file=target/test-empty.jsonl"}) @AutoConfigureMockMvc
class ApiTest {
    @org.springframework.boot.test.context.TestConfiguration
    static class FixedTime {
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
        java.time.Clock replayClock() {
            return java.time.Clock.fixed(java.time.Instant.parse("2026-12-13T02:00:00Z"),Planner.ZONE);
        }
    }

    @Autowired MockMvc mvc;
    @Test void normalEntryAllowsOnlyTheLocalReplayStatusCheck() throws Exception {
        mvc.perform(get("/api/status").header("Origin","http://127.0.0.1:8766"))
            .andExpect(status().isOk())
            .andExpect(header().string("Access-Control-Allow-Origin","http://127.0.0.1:8766"))
            .andExpect(jsonPath("$.demo").value(false));
        mvc.perform(get("/api/status").header("Origin","https://example.org"))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/map/names").param("q","明故宫").header("Origin","http://127.0.0.1:8766"))
            .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }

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
    @Test void railScheduleListsBoardingStationAndRejectsInvalidRequests() throws Exception {
        mvc.perform(get("/api/rail/trains").param("origin","扬州").param("destination","南京")
                        .param("date","2026-12-14"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.source").value("archive"))
                .andExpect(jsonPath("$.trains.length()").value(45))
                .andExpect(jsonPath("$.trains[0].trainNumber").value("G7469"))
                .andExpect(jsonPath("$.trains[0].from").value("扬州东站"))
                .andExpect(jsonPath("$.trains[0].to").value("南京南站"));
        mvc.perform(get("/api/rail/trains").param("origin","扬州").param("destination","南京").param("date","2027-01-01"))
                .andExpect(jsonPath("$.source").value("outside_window")).andExpect(jsonPath("$.trains").isEmpty());
        mvc.perform(get("/api/rail/trains").param("origin","南京南").param("destination","南京"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/rail/trains").param("origin","扬州站").param("destination","南京").param("date","2026-02-30"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/routes").param("rail","other")).andExpect(status().isBadRequest());
    }

    private com.fasterxml.jackson.databind.JsonNode connections(String to,String at,String taxi,String policy,
                                                                  int walk,Integer transfers,String by) throws Exception {
        var request=get("/api/routes").param("origin","扬州市图书馆").param("destination",to)
                .param("mode","forecast").param("departure","2026-12-14T"+at)
                .param("maxWalk",Integer.toString(walk)).param("rail",policy);
        if(taxi!=null)request.param("taxi",taxi);
        if(transfers!=null)request.param("maxTransfers",transfers.toString());
        if(by!=null)request.param("arriveBy","2026-12-14T"+by);
        var r=mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse();
        return new com.fasterxml.jackson.databind.ObjectMapper().readTree(r.getContentAsByteArray()).path("routes");
    }

    @Test void optionalTaxiRetainsTheNormalChoiceAndAllTimeGates() throws Exception {
        var normal=connections("南京南站","15:44",null,"auto",5000,null,null);
        assertEquals(normal,connections("南京南站","15:44","off","auto",5000,null,null));
        assertFalse(normal.toString().contains("TAXI"));
        var mixed=connections("南京南站","15:44","start","auto",5000,null,null);
        assertTrue(java.util.stream.StreamSupport.stream(mixed.spliterator(),false).anyMatch(normal.get(0)::equals));
        var win=mixed.get(0);
        assertEquals(8280,win.get("seconds").asInt());
        assertEquals(1,win.at("/taxi/rides").asInt());
        assertTrue(win.at("/taxi/toStation").asBoolean());
        assertEquals(300,win.at("/taxi/waitSeconds").asInt());
        assertEquals("D3187",win.at("/steps/3/railConnection/trainNumber").asText());
        assertEquals(1800,win.at("/steps/3/railConnection/entrySeconds").asInt());
        assertTrue(win.at("/taxi/rideSeconds").asInt()>=600);
        assertEquals("国铁出站",win.at("/steps/4/line").asText());
        assertTrue(win.at("/steps/1/shape").size()>4);
        assertTrue(connections("南京南站","15:44","start","only",5000,0,"18:02").isEmpty());
        assertTrue(connections("南京南站","15:44","start","only",5000,2,"18:01").isEmpty());
        assertTrue(connections("南京南站","15:44","start","only",0,null,null).isEmpty());
        assertFalse(connections("总统府","15:44","both","auto",5000,null,null).get(0).hasNonNull("taxi"));
    }

    @Test void compareDoorToDoorWalkAgainstTheLimitBeforeUsingATaxi() throws Exception {
        var transit=connections("总统府","15:52","off","only",5000,null,null);
        // The walk to 扬州站 is 2775 m. The walk out of 南京站 and the
        // transfer from 大行宫 to the destination add another 100 + 411 m.
        for(int meters:java.util.List.of(3286,5000)) {
            var enough=connections("总统府","15:52","start","only",meters,null,null);
            assertEquals(transit.get(0),enough.get(0));
            assertFalse(enough.get(0).hasNonNull("taxi"));
            assertTrue(enough.get(0).toString().contains("C426"));
        }
        // The 5-minute ride is valid when walking to the train would exceed
        // the budget, provided the 367 m of curb walks and the last 511 m fit.
        for(int meters:java.util.List.of(878,1000,3285)) {
            var first=connections("总统府","15:52","start","only",meters,null,"18:02").get(0);
            assertEquals(878,first.get("walkMeters").asInt());
            assertTrue(first.at("/taxi/toStation").asBoolean());
            assertTrue(first.at("/taxi/rideSeconds").asInt()<600);
            assertEquals("C3868",first.at("/steps/3/railConnection/trainNumber").asText());
        }
        assertTrue(connections("总统府","15:52","start","only",877,null,"18:02").isEmpty());
        assertTrue(connections("总统府","15:52","off","only",1000,null,"18:02").isEmpty());
        assertTrue(connections("总统府","15:52","both","only",5000,null,"18:02").isEmpty());
    }

    @Test void largeAllowanceDoesNotTurnTheStopSearchRadiusIntoAWalkingLimit() throws Exception {
        var limited=connections("灵谷寺公园","15:44","end","only",5000,null,null);
        var wide=connections("灵谷寺公园","15:44","end","only",50000,null,null);
        assertTrue(limited.get(0).at("/taxi/fromStation").asBoolean());
        assertFalse(wide.get(0).hasNonNull("taxi"));
    }

    @Test void avoidChargingForTwoTaxisForTheSameArrivalWhenOneIsEnough() throws Exception {
        var options=connections("灵谷寺公园","15:44","both","only",1000,null,null);
        assertEquals(1,options.get(0).at("/taxi/rides").asInt());
        assertTrue(options.get(0).at("/taxi/fromStation").asBoolean());
        assertTrue(options.get(0).get("walkMeters").asInt()<=1000);
    }

    @Test void lastTrainCanBeRescuedWithoutAnyOrdinaryCandidate() throws Exception {
        assertTrue(connections("总统府","20:35","off","only",5000,null,null).isEmpty());
        assertTrue(connections("总统府","20:35","end","only",5000,null,null).isEmpty());
        var options=connections("总统府","20:35","both","only",5000,null,null);
        assertTrue(options.size()>=2);
        assertTrue(java.util.stream.StreamSupport.stream(options.spliterator(),false)
                .anyMatch(o->o.at("/taxi/rides").asInt()==1));
        assertTrue(java.util.stream.StreamSupport.stream(options.spliterator(),false)
                .anyMatch(o->o.at("/taxi/rides").asInt()==2));
        for(var route:options) {
            assertEquals("C3251",route.at("/steps/3/railConnection/trainNumber").asText());
            assertTrue(route.at("/taxi/toStation").asBoolean());
            assertTrue(route.at("/taxi/highYuan").asInt()>=route.at("/taxi/lowYuan").asInt());
            assertEquals(route.at("/taxi/rides").asInt()*300,route.at("/taxi/waitSeconds").asInt());
            assertTrue(route.at("/steps/3/railConnection/spareSeconds").asInt()>=0);
        }
    }

    @Test void noRailCanConnectToAnActualCoachAndCityTripsStayPublic() throws Exception {
        var coaches=connections("南京南站","16:00","start","off",5000,null,null);
        assertFalse(coaches.toString().contains("\"RAIL\""));
        assertTrue(coaches.get(0).hasNonNull("taxi"));
        assertTrue(coaches.get(0).at("/steps/3/coachConnection/spareSeconds").asInt(-1)>=0);
        mvc.perform(get("/api/routes").param("mode","forecast").param("origin","明故宫").param("destination","总统府")
                        .param("departure","2026-12-14T08:00").param("taxi","both"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.routes[0].seconds").value(718))
                .andExpect(jsonPath("$.routes[*].taxi").isEmpty());
        mvc.perform(get("/api/routes").param("taxi","only")).andExpect(status().isBadRequest());
    }

    @Test void shortWorkingStopsAtItsSectionBoundary() throws Exception {
        mvc.perform(get("/api/routes").param("origin","南京南站").param("destination","西善桥")
                        .param("mode","forecast").param("departure","2026-12-14T22:22")
                        .param("maxWalk","0").param("arriveBy","2026-12-14T22:55"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.routes[0].transfers").value(1))
                .andExpect(jsonPath("$.routes[0].steps[0].direction").value("刘村"))
                .andExpect(jsonPath("$.routes[0].steps[0].to").value("永初路"));
        mvc.perform(get("/api/routes").param("origin","南京南站").param("destination","高家冲")
                        .param("mode","forecast").param("departure","2026-12-14T22:22")
                        .param("maxWalk","0").param("arriveBy","2026-12-15T00:30"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.routes").isEmpty());
    }

    @Test void arrivingBeforeMidnightDoesNotLoseTheMorningAirportCoach() throws Exception {
        mvc.perform(get("/api/routes").param("origin","南京南站").param("destination","常州北站")
                        .param("mode","forecast").param("rail","off").param("departure","2026-12-14T22:47")
                        .param("maxWalk","3000"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.routes[0].transfers").value(2))
                .andExpect(jsonPath("$.routes[0].steps[2].coachConnection.referenceOnly").value(true))
                .andExpect(jsonPath("$.routes[0].steps[2].board").value("2026-12-15T02:15:00Z"))
                .andExpect(jsonPath("$.routes[0].overnightWaitSeconds").value(org.hamcrest.Matchers.greaterThan(8*3600)));
    }

    @Test void widerWalkLimitRetainsTheCatchableYangzhouConnection() throws Exception {
        for (var limit : java.util.List.of("750","1000")) {
            mvc.perform(get("/api/routes").param("origin","扬州·个园").param("destination","夫子庙")
                            .param("mode","forecast").param("departure","2026-12-14T08:00")
                            .param("maxWalk",limit).param("arriveBy","2026-12-14T11:02").param("maxTransfers","3"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.routes[0].seconds").value(10875))
                    .andExpect(jsonPath("$.routes[0].walkMeters").value(738))
                    .andExpect(jsonPath("$.routes[0].steps[5].railConnection.trainNumber").value("D2857"))
                    .andExpect(jsonPath("$.routes[0].steps[5].railConnection.entrySeconds").value(1800))
                    .andExpect(jsonPath("$.routes[0].steps[5].railConnection.spareSeconds").value(99));
        }
    }

    @Test void afterTheLateArrivalUseThePublishedMetroConnection() throws Exception {
        mvc.perform(get("/api/routes").param("origin","扬州·个园").param("destination","夫子庙")
                        .param("mode","forecast").param("departure","2026-12-14T20:35"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.routes[0].seconds").value(10155))
                .andExpect(jsonPath("$.routes[0].steps[3].railConnection.trainNumber").value("C3251"))
                .andExpect(jsonPath("$.routes[0].steps[6].line").value("地铁3号线"))
                .andExpect(jsonPath("$.routes[0].transfers").value(2))
                .andExpect(jsonPath("$.routes[0].overnightWaitSeconds").value(0));
    }

    @Test void equalArrivalsBalanceAccessWhileExplicitTransferPreferenceStillWins() throws Exception {
        for(var preference:java.util.List.of("fast","transfers")) {
            boolean fast=preference.equals("fast");
            mvc.perform(get("/api/routes").param("origin","扬州市图书馆").param("destination","南京南站")
                            .param("mode","forecast").param("departure","2026-12-14T10:30").param("preference",preference))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.routes[0].seconds").value(11880))
                    .andExpect(jsonPath("$.routes[0].transfers").value(fast?1:0))
                    .andExpect(jsonPath("$.routes[0].walkMeters").value(fast?727:3196));
        }
    }

    @Test void afterLastTrainTheNextOpeningBeatsAnOvernightDetour() throws Exception {
        mvc.perform(get("/api/routes").param("origin","南京南站").param("destination","禄口机场")
                        .param("mode","forecast").param("departure","2026-12-14T23:55"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.routes[0].transfers").value(0))
                .andExpect(jsonPath("$.routes[0].steps[0].line").value("地铁S1号线"))
                .andExpect(jsonPath("$.routes[0].steps[0].board").value("2026-12-14T22:00:00Z"))
                .andExpect(jsonPath("$.routes[0].overnightWaitSeconds").value(21900));
    }

    @Test void stationToStationHandlesZeroOutdoorWalkingAndExitTime() throws Exception {
        mvc.perform(get("/api/routes").param("origin","南京南站").param("destination","常州北站")
                        .param("mode","forecast").param("rail","only").param("maxWalk","0")
                        .param("departure","2026-12-14T08:30"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.routes[0].transfers").value(0))
                .andExpect(jsonPath("$.routes.length()").value(5))
                .andExpect(jsonPath("$.routes[*].transfers", org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is(0))))
                .andExpect(jsonPath("$.routes[2].steps[0].railConnection.trainNumber").value("G7787"))
                .andExpect(jsonPath("$.routes[0].steps[0].mode").value("RAIL"))
                .andExpect(jsonPath("$.routes[0].steps[0].railConnection.trainNumber").value("G7431"))
                .andExpect(jsonPath("$.routes[0].steps[0].end").value("2026-12-14T02:02:00Z"))
                .andExpect(jsonPath("$.routes[0].arrival").value("2026-12-14T02:07:00Z"))
                .andExpect(jsonPath("$.routes[0].walkMeters").value(0));
    }

    @Test void compareDoorToDoorWithAndWithoutRail() throws Exception {
        for(String policy:java.util.List.of("auto","only","off")) {
            var response=mvc.perform(get("/api/routes").param("origin","扬州市图书馆").param("destination","总统府")
                            .param("mode","forecast").param("rail",policy).param("maxWalk","5000")
                            .param("departure","2026-12-14T15:44"))
                    .andExpect(status().isOk()).andReturn().getResponse();
            var routes=new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.getContentAsByteArray()).get("routes");
            org.junit.jupiter.api.Assertions.assertFalse(routes.isEmpty());
            org.junit.jupiter.api.Assertions.assertEquals(policy.equals("off")?10234:8278,routes.get(0).get("seconds").asInt());
            if(!policy.equals("off")) {
                var top=routes.get(0);
                org.junit.jupiter.api.Assertions.assertEquals("C3868",top.at("/steps/3/railConnection/trainNumber").asText());
                org.junit.jupiter.api.Assertions.assertEquals(497,top.at("/steps/3/railConnection/spareSeconds").asInt());
                org.junit.jupiter.api.Assertions.assertEquals(2,top.get("transfers").asInt());
            }
            if(policy.equals("auto"))org.junit.jupiter.api.Assertions.assertTrue(routes.toString().contains("扬州西—南京南"));
            else for(var route:routes)
                org.junit.jupiter.api.Assertions.assertEquals(policy.equals("only"),route.toString().contains("RAIL"));
        }
    }

    @Test void morningRailUsesNextBoardingDateButNotOtherDates() throws Exception {
        mvc.perform(get("/api/routes").param("origin","扬州市图书馆").param("destination","总统府")
                        .param("mode","morning").param("rail","only").param("departure","2026-12-13T23:44"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.routes[0]").exists())
                .andExpect(jsonPath("$.routes[0].steps[?(@.mode == 'RAIL')].railConnection.travelDate",
                        org.hamcrest.Matchers.contains("2026-12-14")));
        mvc.perform(get("/api/routes").param("origin","扬州市图书馆").param("destination","总统府")
                        .param("mode","forecast").param("rail","only").param("departure","2026-12-15T10:00"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.routes").isEmpty());
    }
}
