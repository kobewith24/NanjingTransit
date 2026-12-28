package cn.njtransit;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import static cn.njtransit.TravelPlan.*;
import static cn.njtransit.ItineraryPlannerTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"transit.rail-online=false","transit.ai-enabled=false","transit.amap-key=",
    "transit.mysql-url=","transit.itinerary-file=:memory:","transit.coachCalendar=",
    "transit.history-file=target/test-empty.jsonl"})
@AutoConfigureMockMvc @DirtiesContext
class ItineraryApiTest {
    static final String API="/api/itineraries", KEY="X-Itinerary-Key";
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired ItineraryStore store;
    String space;
    @BeforeEach void setup(){space=UUID.randomUUID().toString().replace("-","");}

    JsonNode send(String suffix,Object body,int expected) throws Exception {
        var response=mvc.perform(post(API+suffix).header(KEY,space).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(body))).andReturn().getResponse();
        if(response.getStatus()!=expected)
            fail("HTTP "+response.getStatus()+" "+response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8)
                 .substring(0,Math.min(response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8).length(),300)));
        return json.readTree(response.getContentAsByteArray());
    }
    JsonNode assess(TravelPlan item,boolean replay,String id,int delay)throws Exception {
        return send("/preview",new AnalysisRequest(item,id,delay,replay),200);
    }
    JsonNode confirm(JsonNode p, Long rev,boolean accept,int status) throws Exception{
        return send("/confirm",new ItineraryApi.Confirm(p.path("previewId").asText(),rev,accept),status);
    }
    @Test void reservationPreviewCannotBeReplacedByClientData()throws Exception{
        mvc.perform(get(API)).andExpect(status().isBadRequest());
        var preview=assess(example(),true,null,0);
        assertTrue(preview.at("/analysis/archive").asBoolean());
        assertEquals("C3868",preview.at("/analysis/rail/ticket/number").asText());
        assertEquals(118,preview.at("/analysis/issues/0/seconds").asInt());
        confirm(preview,null,false,400);
        String owner=space;space="b".repeat(32);confirm(preview,null,true,409);space=owner;
        var first=confirm(preview,null,true,200);
        var retry=confirm(preview,null,true,200);
        String id=first.get("id").asText();
        assertEquals(id,retry.get("id").asText());
        mvc.perform(get(API).header(KEY,space)).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get(API).param("archive","true").header(KEY,space))
                .andExpect(header().string("Cache-Control","no-store"))
                .andExpect(jsonPath("$[0].plan.ticket.number").value("C3868"));
        var updated=new TravelPlan("改期",example().origin(),at(15,44),5000,2,ticket(),
                List.of(new Visit("面试","总统府",at(18,45),15,30)));
        var next=assess(updated,true,id,0);
        assertEquals("ok",next.at("/analysis/status").asText());
        assertEquals(2,confirm(next,1L,false,200).get("revision").asInt());
        confirm(preview,null,true,409);
        mvc.perform(get(API+"/"+id+"/history").param("archive","true").header(KEY,space))
                 .andExpect(jsonPath("$.length()").value(2));
        mvc.perform(delete(API+"/"+id).header(KEY,space).param("archive","true").param("revision","1"))
                .andExpect(status().isConflict());
        mvc.perform(delete(API+"/"+id).header(KEY,space).param("archive","true").param("revision","2"))
                .andExpect(status().isNoContent());
        confirm(next,1L,false,409);
    }

    @Test void staleTicketAndHypotheticalDelayCannotBeSaved()throws Exception {
        var wrong=example().withTicket(new Ticket(EXAMPLE_DAY,"C3868","扬州站","南京站",LocalTime.of(17,1),null,true));
        var preview=assess(wrong,true,null,0);
        assertTrue(preview.get("previewId").isNull());
        assertTrue(preview.at("/analysis/segments").isEmpty());
        var late=assess(example(),true,null,10);
        assertTrue(late.get("previewId").isNull());
        assertEquals("C426",late.at("/analysis/alternatives/0/number").asText());
        assertEquals("C3868",late.at("/analysis/plan/ticket/number").asText());
        var trial=send("/preview",new AnalysisRequest(example(),null,0,true,true),200);
        assertTrue(trial.get("previewId").isNull());
    }

    @Test void absentScheduleRequiresBothTimesAndExplicitConsent()throws Exception {
        LocalDate future=LocalDate.now(Planner.ZONE).plusDays(35);
        var t=new Ticket(future,"C3868","扬州站","南京站",LocalTime.of(16,45),future.atTime(17,35),false);
        var plan=new TravelPlan(null,"扬州站（国铁）",future.atTime(16,5),5000,null,t,List.of());
        var unchecked=assess(plan,false,null,0);
        assertEquals("NEEDS_CONFIRMATION",unchecked.at("/analysis/rail/status").asText());
        assertTrue(unchecked.get("previewId").isNull());
        var yes=plan.withTicket(new Ticket(future,"C3868","扬州站","南京站",t.departure(),t.arrival(),true));
        var estimated=assess(yes,false,null,0);
        assertEquals("PRINTED",estimated.at("/analysis/rail/status").asText());
        assertEquals("warning",estimated.at("/analysis/status").asText());
        assertTrue(estimated.at("/analysis/segments/0/routes/routes/0/steps/0/waitSource").asText().contains("票面"));
        assertEquals("C3868",confirm(estimated,null,false,200).at("/plan/ticket/number").asText());
    }

    @Test void savedCalendarConflictsAreRecheckedOnConfirm()throws Exception {
        var a=new TravelPlan("探访","总统府",at(17,0),null,null,null,
                List.of(new Visit("会面","总统府",at(18,30),0,60)));
        var pending=assess(a,true,null,0);
        var other=new TravelPlan("约见","总统府",at(17,0),null,null,null,
                List.of(new Visit("会谈","总统府",at(18,40),5,30)));
        store.save(ItineraryStore.digest(ItineraryStore.workspace(space)+"/replay"),null,null,other.normalized());
        confirm(pending,null,false,409);
        assertEquals("OTHER_TRIP",assess(a,true,null,0).at("/analysis/issues/0/code").asText());
    }

    @Test void previewValidatesBeforePlanning()throws Exception {
        var bad=new TravelPlan("a","扬州市图书馆",at(16,0),-10,2,ticket(),List.of());
        send("/preview",new AnalysisRequest(bad,null,0,true),400);
        send("/preview",new AnalysisRequest(example(),null,370,true),400);
        send("/preview",new AnalysisRequest(example(),"unknown",0,true),404);
        send("/import",new DocumentImport.Request("change","面试推迟半小时",false,false,null,null),400);
        mvc.perform(post(API+"/image").contentType(MediaType.IMAGE_PNG).content(new byte[200]))
            .andExpect(status().isBadRequest());
        mvc.perform(post(API+"/image").contentType(MediaType.TEXT_PLAIN).content("test"))
            .andExpect(status().isUnsupportedMediaType());
    }
}
