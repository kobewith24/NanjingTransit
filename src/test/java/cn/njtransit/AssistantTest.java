package cn.njtransit;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"transit.demo=true","transit.rail-online=false","transit.ai-enabled=false",
        "transit.amap-key=","transit.mysql-url=","transit.coachCalendar=","transit.history-file="})
@AutoConfigureMockMvc
@DirtiesContext
class AssistantTest {
    private static final String BASE="12月14日15:44 从扬州市图书馆到南京总统府，全程步行不超过五公里";
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    private ObjectNode request(JsonNode previous,String input) {
        var node=mapper.createObjectNode();
        if(previous!=null)node.put("session",previous.path("session").asText()).put("revision",previous.path("revision").asLong());
        if(input!=null)node.put("text",input);
        return node;
    }
    private JsonNode send(ObjectNode node,int status) throws Exception {
        var response=mvc.perform(post("/api/assistant").contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(node))).andReturn().getResponse();
        if (status!=response.getStatus()) {
            String body=response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(status,response.getStatus(),body.substring(0,Math.min(320,body.length())));
        }
        return mapper.readTree(response.getContentAsByteArray());
    }
    private JsonNode turn(JsonNode before,String input)throws Exception {
        return send(request(before,input),200);
    }
    @Test void formCanOptIntoStationFeedersAndAPlainRequestCannot() throws Exception {
        var node=request(null,null);
        node.putObject("form").put("origin","扬州市图书馆").put("destination","南京南站")
                .put("departure","2026-12-14T15:44").put("maxWalk",5000)
                .put("preference","fast").put("rail","only").put("taxi","start");
        var entered=send(node,200);
        assertEquals("start",entered.at("/answer/query/taxi").asText());
        assertTrue(entered.at("/answer/result/routes/0/taxi/toStation").asBoolean());
        assertTrue(entered.at("/answer/result/routes/0/taxi/rideSeconds").asInt()>=600);
        var normal=turn(null,BASE);
        assertEquals("off",normal.at("/answer/query/taxi").asText());
        assertFalse(normal.at("/answer/result/routes/0").hasNonNull("taxi"));
    }

    @Test void comparisonKeepsOriginalAndCanBeAdopted() throws Exception {
        var a=send(request(null,BASE).put("useAi",true),200);
        assertFalse(a.get("usedAi").asBoolean());
        assertEquals(8278,a.at("/answer/result/routes/0/seconds").asInt());
        var b=turn(a,"如果不坐火车呢？");
        assertEquals("compare",b.at("/answer/kind").asText());
        assertTrue(b.at("/answer/canAdopt").asBoolean());
        assertEquals(10234,b.at("/answer/result/routes/0/seconds").asInt());
        assertTrue(b.at("/answer/message").asText().contains("32 分36 秒"));
        var old=turn(b,"恢复原方案");
        assertEquals("auto",old.at("/answer/query/rail").asText());
        assertEquals(8278,old.at("/answer/result/routes/0/seconds").asInt());
        var next=turn(old,"试试不坐火车");
        var adopted=turn(next,"采用备选");
        assertEquals("off",adopted.at("/answer/query/rail").asText());
        assertFalse(adopted.at("/answer/result/routes").toString().contains("RAIL"));
        send(request(b,"最快"),409);
    }
    @Test void noDeadlineOrTransferViolationsAndTraceableReplan()throws Exception {
        var a=turn(null,BASE+"，18:15前到，最多换乘2次");
        assertEquals(8278,a.at("/answer/result/routes/0/seconds").asInt());
        var b=turn(a,"如果我不坐火车呢？");
        assertTrue(b.at("/answer/result/routes").isEmpty());
        assertTrue(b.at("/tools").toString().contains("explainDeadline"));
        assertTrue(b.at("/answer/message").asText().contains("18:34:34"));
        var delay=turn(b,"那还是坐火车吧，如果我晚10分钟到扬州站，还能赶上吗？");
        assertTrue(delay.at("/answer/message").asText().contains("1 分43 秒"));
        assertTrue(delay.at("/tools").toString().contains("replan"));
        assertEquals("扬州站",delay.at("/answer/query/originLabel").asText());
        assertEquals("2026-12-14T16:16:43",delay.at("/answer/query/departure").asText());
        assertEquals(1,delay.at("/answer/query/maxTransfers").asInt());
        assertTrue(delay.at("/answer/query/maxWalk").asInt()<5000);
        assertFalse(delay.at("/answer/result/routes").toString().contains("C3868"));
        assertEquals("2026-12-14T18:15:00",delay.at("/answer/query/arriveBy").asText());
        var early=turn(delay,"晚8分钟到扬州站");
        assertTrue(early.at("/answer/message").asText().contains("仍余 17 秒"));
        assertFalse(early.at("/tools").toString().contains("replan"));
        send(request(early,"晚8分钟到南京站"),400);
        var train=turn(early,"查车次");
        assertEquals(5,train.at("/answer/timetable/trains").size());
        assertEquals("archive",train.at("/answer/timetable/source").asText());
        var limited=turn(train,"最多换乘1次");
        assertEquals(1,limited.at("/answer/query/maxTransfers").asInt());
        assertTrue(limited.at("/answer/result/routes").isEmpty());
    }
    @Test void userMustResolveAmbiguityAndChoicesAreBoundToTurn()throws Exception {
        var a=turn(null,"从扬州人民医院到总统府");
        assertEquals("clarify",a.at("/answer/kind").asText());
        assertTrue(a.at("/answer/choices").size()>=3);
        assertTrue(a.at("/answer/result").isNull());
        send(request(a,null).put("choice","stop:made-up"),400);
        var b=send(request(a,null).put("choice",a.at("/answer/choices/0/id").asText()),200);
        assertEquals(a.at("/answer/choices/0/id").asText(),b.at("/answer/query/origin").asText());
        assertEquals("plan",b.at("/answer/kind").asText());
        var x=turn(null,"从明故宫出发");
        assertEquals("clarify",x.at("/answer/kind").asText());
        var y=turn(x,"到总统府");
        assertEquals("明故宫",y.at("/answer/query/origin").asText());
        assertTrue(y.at("/answer/result/routes").size()>0);
    }
    @Test void sessionErrorsNeverReplaceGoodState() throws Exception {
        var a=turn(null,"从明故宫到总统府，步行上限1公里");
        send(request(a,"想找条不累脚的道").put("useAi",true),400);
        send(request(a,"13:00前到"),400);
        send(request(a,"最多换乘999次"),400);
        var b=turn(a,"少换乘");
        assertEquals(1000,b.at("/answer/query/maxWalk").asInt());
        assertEquals("transfers",b.at("/answer/query/preference").asText());
        send(request(b,"清空行程"),204);
        send(request(b,"少换乘"),409);
        send(request(null,"晚5分钟"),400);
        send(request(null,"查扬州到南京的列车时刻表"),200);
    }
    @Test void resumeFormByRecomputingRouteWithoutCallingModel() throws Exception {
        ObjectNode form=request(null,null).put("useAi",true);
        ObjectNode seed=form.putObject("form");
        seed.put("origin","扬州市图书馆").put("destination","总统府").put("departure","2026-12-14T15:44")
            .put("arriveBy","2026-12-14T18:15").put("maxWalk",5000).put("maxTransfers",2)
            .put("rail","auto").put("preference","fast");
        var base=send(form,200);
        assertFalse(base.get("usedAi").asBoolean());
        assertEquals(8278,base.at("/answer/result/routes/0/seconds").asInt());
        var branch=turn(base,"如果不乘火车");
        assertTrue(branch.at("/answer/result/routes").isEmpty());
        assertEquals(2,branch.at("/answer/query/maxTransfers").asInt());
        seed.put("maxWalk",-1);send(form,400);
        seed.put("maxWalk",1000);form.put("text","不坐火车");send(form,400);
    }
    @Test void replayMustNotAnswerLiveRequestsUsingItsFrozenClock() throws Exception {
        mvc.perform(get("/api/status"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.demo").value(true));
        mvc.perform(get("/api/routes").param("mode","live"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("历史演示模式仅支持指定时间预测"));
    }

    @Test void directQueriesNeedNoAssistant() throws Exception {
        String path="/api/routes?mode=forecast&departure=2026-12-14T15:44&origin=扬州市图书馆&destination=总统府";
        mvc.perform(get(path+"&maxTransfers=2&arriveBy=2026-12-14T18:02")).andExpect(status().isOk())
           .andExpect(jsonPath("$.routes[0].seconds").value(8278));
        mvc.perform(get(path+"&maxTransfers=2&arriveBy=2026-12-14T18:01")).andExpect(status().isOk())
           .andExpect(jsonPath("$.routes").isEmpty());
        mvc.perform(get(path+"&maxTransfers=-1")).andExpect(status().isBadRequest());
        mvc.perform(get(path+"&arriveBy=broken")).andExpect(status().isBadRequest());
    }
}
