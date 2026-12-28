package cn.njtransit;

import java.time.*;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static cn.njtransit.TravelPlan.*;
import static cn.njtransit.ItineraryPlannerTest.*;

class DocumentImportTest {
    final LocalTripInterpreter model=mock(LocalTripInterpreter.class);
    final TicketResolver resolver=mock(TicketResolver.class);
    final DocumentImport importer=new DocumentImport(resolver,model);

    DocumentImportTest() {
        when(resolver.asOf(true)).thenReturn(Instant.parse("2026-12-07T00:00:00Z"));
    }
    DocumentImport.Draft read(String kind,String text) {
        return importer.read(new DocumentImport.Request(kind,text,false,true,null,
                kind.equals("change")?interview():null));
    }
    Map<String,String> values(DocumentImport.Draft d) {
        var result=new HashMap<String,String>();d.fields().forEach((key,v)->result.put(key,v.value()));return result;
    }
    @Test void ticketVariantsAndMidnight() {
        var a=values(read("ticket","【铁路购票通知】您已购买12月14日16:45扬州站至南京站C3868次列车车票。"));
        assertEquals(Map.of("number","C3868","date","2026-12-14","departure","16:45","from","扬州站","to","南京站"),a);
        var b=values(read("ticket","2026-12-14 16:45 扬州站—南京站 c3868 17:35"));
        assertEquals("2026-12-14T17:35",b.get("arrival"));
        var c=values(read("ticket","2026年12月14日 常州站 23:19 D182 南京站 次日00:31"));
        assertEquals("2026-12-15T00:31",c.get("arrival"));
        var d=values(read("ticket","２ ０ ２ ６ 年 １２ 月 １４ 日\n扬 州 东 站    Ｇ７４６９　南 京 南 站"));
        assertEquals("扬州东站",d.get("from"));assertEquals("南京南站",d.get("to"));
        assertEquals("G7469",d.get("number"));
        verifyNoInteractions(model);
    }

    @Test void invalidInputsNeverBecomeConfirmedTickets(){
        for(String text:new String[]{"退票成功，原C3868次","G12转G19","2026年2月30日","25:30发车","0".repeat(4001)})
            assertThrows(IllegalArgumentException.class,()->read("ticket",text),text.substring(0,Math.min(text.length(),20)));
        assertFalse(values(read("ticket","扬州站，C3868，16:45")).containsKey("to"));
        String masked=DocumentImport.clean("【铁路】乘车人:某甲，手机13812345678，身份证320101199901010000，C3868");
        assertFalse(masked.contains("某甲"));assertFalse(masked.contains("13812345678"));assertFalse(masked.contains("19990101"));
        assertTrue(masked.contains("C3868"));
    }

    @Test void independentStartLeadAndDuration(){
        var a=values(read("notice","【面试通知】请于12月14日18:15前抵达南京市总统府附近的办公地点，请提前15分钟签到。"));
        assertEquals("总统府",a.get("place"));assertEquals("2026-12-14T18:15",a.get("at"));assertEquals("15",a.get("advance"));
        var b=values(read("notice","【笔试通知】2026年12月14日 18:00签到，18:15正式开始，地点：总统府。"));
        assertEquals("2026-12-14T18:15",b.get("at"));assertEquals("15",b.get("advance"));
        var c=values(read("notice","2026年12月14日 18:15–19:30 面试，地点：总统府。"));
        assertEquals("75",c.get("duration"));assertEquals("2026-12-14T18:15",c.get("at"));
        var d=values(read("notice","12月14日的面试安排在傍晚六点一刻，到总统府这边集合，记得早到一刻钟，面谈大约半小时。"));
        assertEquals("总统府",d.get("place"));assertEquals("15",d.get("advance"));assertEquals("30",d.get("duration"));
        var e=values(read("notice","请12月14日18:00前完成签到，面试18:15开始，地点为南京总统府。"));
        assertEquals("面试",e.get("name"));assertEquals("15",e.get("advance"));
    }

    @Test void punctuationAndTimeRangeHaveDifferentMeaning() {
        var a=values(read("notice","面试通知：12月14日下午六点一刻于总统府进行，请提前15分钟到场。"));
        assertEquals("2026-12-14T18:15",a.get("at"));
        assertEquals("总统府",a.get("place"));
        var b=values(read("notice","12月14日，18:15-19:30 面试，地点：总统府"));
        assertEquals("75",b.get("duration"));
        assertEquals("45",values(read("change","时间与地点不变，面谈时长改为45分钟。")).get("duration"));
    }

    @Test void separatePublicationTimeAndRelativeDates() {
        var a=values(read("notice","通知发布于12月10日09:00。请在12月14日下午六点一刻前抵达总统府，面试持续45分钟。"));
        assertEquals("2026-12-14T18:15",a.get("at"));assertEquals("总统府",a.get("place"));
        assertEquals("2026-12-18T09:00",values(read("notice","下周五早上九点在南京南站开会。")).get("at"));
        assertEquals("2027-01-03T14:00",values(read("change","面试改到1月3日下午2点，其他不变。")).get("at"));
        assertThrows(IllegalArgumentException.class,()->read("change","原计划取消，请忽略昨天的通知。"));
    }

    @Test void changedFieldsOnlyAndRepeatedRelativeChange() {
        var a=values(read("change","原定面试时间提前半小时，地点改为南京南站附近，其他安排不变。"));
        assertEquals(Map.of("at","2026-12-14T17:45","place","南京南站"),a);
        assertEquals(Map.of("at","2026-12-14T17:45"),values(read("change","原定18:15的面试提前半小时，地点不变。")));
        assertEquals(Map.of("advance","20"),values(read("change","请提前20分钟签到，活动时间不变。")));
        assertEquals(Map.of("place","南京南站"),values(read("change","时间不变，地点由总统府改为南京南站。")));
        assertEquals(Map.of("at","2026-12-14T19:30"),values(read("change","会议从18:00改到19:30，地点不变。")));
        assertEquals(Map.of("advance","25"),values(read("change","开会时间不变，签到要求由提前15分钟变为提前25分钟。")));
        assertEquals(Map.of("advance","30","at","2026-12-14T19:15"),values(read("change","面试推迟一小时，入场时间从提前一刻钟改为提前半小时")));
        assertEquals(Map.of("place","明故宫"),values(read("change","见面位置改成明故宫。")));
        String text="面试推迟半小时，请提前10分钟报到。";
        var edit=read("change",text);
        assertEquals(Map.of("at","2026-12-14T18:45","advance","10"),values(edit));
        var current=new Visit("面试","总统府",at(18,45),10,30,edit.sourceRef());
        var repeated=importer.read(new DocumentImport.Request("change",text,false,true,null,current));
        assertTrue(repeated.fields().isEmpty());assertTrue(repeated.warnings().getFirst().contains("重复"));
    }

    @Test void unambiguousImportDoesNotLoadTheModel() {
        String text="12月14日18:15在总统府开会，提前15分钟签到";
        var result=importer.read(new DocumentImport.Request("notice",text,true,true,null,null));
        assertFalse(result.usedAi());
        assertEquals("总统府",result.fields().get("place").value());
        verifyNoInteractions(model);
    }
    @Test void hallucinationsAndModelFailuresNeverReplaceRuleFields() throws Exception {
        String text="12月14日18:15在总统府开会";
        when(model.enabled()).thenReturn(true);
        when(model.readNotice(text,false)).thenReturn(new ObjectMapper().readTree("""
            {"place":"北京西站","time":"16:00","name":"虚构会见","duration":"45分钟"}
            """)).thenThrow(new IllegalStateException());
        var request=new DocumentImport.Request("notice",text,true,true,null,null,true);
        var first=importer.read(request);
        assertEquals("总统府",values(first).get("place"));
        assertEquals("2026-12-14T18:15",values(first).get("at"));
        assertFalse(first.fields().containsKey("duration"));
        var next=importer.read(request);
        assertFalse(next.usedAi());assertFalse(next.warnings().isEmpty());
        assertEquals("总统府",values(next).get("place"));
    }
}
