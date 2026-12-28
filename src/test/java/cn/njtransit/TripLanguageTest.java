package cn.njtransit;

import java.time.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static cn.njtransit.TripLanguage.*;

class TripLanguageTest {
    private static final LocalDate DAY=LocalDate.of(2026,12,14);
    private Change simple(String s) {
        return parse(s, DAY, true, raw -> {throw new AssertionError("Unexpected model call for "+raw);});
    }
    @Test void simpleQueriesDoNotNeedAI() {
        var c=simple("明天上午八点半从明故宫到总统府，少换乘，步行不要超过一公里。");
        assertEquals("明故宫", c.origin);
        assertEquals("总统府", c.destination);
        assertEquals("transfers", c.preference);
        assertEquals(1000, c.maxWalk);
        assertEquals(DAY.plusDays(1),c.day);
        assertEquals(LocalTime.of(8,30),c.departure);
        assertFalse(c.usedAi);
        assertEquals("walk",simple("尽量少走路").preference);
        assertEquals("fast", simple("我从明故宫到总统府，赶时间，越早到越好").preference);
        assertEquals("明故宫", simple("我从明故宫到总统府").origin);
        assertEquals(1,simple("最多换一次车").maxTransfers);
        assertEquals(1000,simple("别让我走超过1公里").maxWalk);
        assertEquals("off",simple("不坐火车").rail);
        assertEquals("only",simple("只坐高铁").rail);
        assertEquals(0,simple("不换乘").maxTransfers);
        assertEquals(1500,simple("最多走1.5公里").maxWalk);
        assertEquals("总统府",simple("终点改成总统府").destination);
        assertEquals("南京南站",simple("从南京南站去常州北站").origin);
    }
    @Test void example() {
        for(String s : new String[]{
            "2026-12-14 15:44从扬州市图书馆到南京总统府，18:15前到，最多走5公里，最多换乘两次",
            "12月14日下午三点四十四从扬州市图书馆出发，晚上六点一刻前要到南京总统府，步行不要超过五公里，换乘不超过2次"}) {
            var c=simple(s);
            assertEquals(DAY,c.day);
            assertEquals("扬州市图书馆",c.origin);
            assertEquals("南京总统府",c.destination);
            assertEquals(LocalTime.of(15,44),c.departure);
            assertEquals(LocalTime.of(18,15),c.deadline);
            assertEquals(5000,c.maxWalk);
            assertEquals(2,c.maxTransfers);
        }
    }
    @Test void conversationalQualifiersDoNotCreateNewTripsOrTimeConflicts() {
        for (String raw: new String[]{"换车比较麻烦", "宁可多坐一会也不想反复倒车"}) {
            var d=parse(raw,DAY,true,phrase->new Meaning("","","transfers","","compare"));
            assertEquals(Intent.PLAN,d.intent);
            assertEquals("transfers",d.preference);
        }
        var d=parse("我要赶去开会，能早到就早到",DAY,true,phrase->new Meaning("","","fast","","plan"));
        assertNull(d.origin); assertNull(d.destination); assertEquals("fast",d.preference);
        assertEquals(1000,simple("最多走1千米").maxWalk);
        var pm=simple("下午三点四十四从扬州市图书馆出发，六点一刻前要到南京总统府");
        var query=Journey.start(false).apply(pm,DAY.atTime(9,0),false);
        assertEquals(DAY.atTime(18,15),query.arriveBy());
        for (String wrong:new String[]{"下午三点半出发，早上六点前到","下午三点半出发，06:15前到"})
            assertThrows(IllegalArgumentException.class,()->Journey.start(false).apply(simple(wrong),DAY.atTime(9,0),false));
        assertThrows(IllegalArgumentException.class,()->simple("八点前出发"));
        var next=Journey.start(false).apply(simple("晚上十点出发，次日六点前到"),DAY.atTime(9,0),false);
        assertEquals(DAY.plusDays(1).atTime(6,0),next.arriveBy());
    }
    @Test void preferenceOnlyTurnCannotOverrideConfirmedStops() {
        var preference = new Interpreter() {
            public Meaning interpret(String s) { throw new AssertionError("Should not extract new places"); }
            public Meaning preference(String s) { return new Meaning("","","walk","","plan"); }
        };
        assertEquals("walk",parse("希望下车后轻松一些", DAY, true, preference,true).preference);
        assertThrows(IllegalArgumentException.class,()->parse("腿脚不太舒服",DAY,true,
                phrase->new Meaning("","鼓楼","walk","","plan"),true));
        assertThrows(IllegalArgumentException.class,()->parse("我还想买票",DAY,true,preference,true));
    }
    @Test void ambiguousConnectorsNeedARealPlaceBeforeOverwritingBothEndpoints() {
        var change=parse("请把需要步行的路程降到最低",DAY,true,
            s->new Meaning("","","walk","","plan"),true,name->false);
        assertNull(change.origin);
        assertNull(change.destination);
        assertEquals("walk",change.preference);
        var trip=parse("鼓楼到总统府",DAY,false,null,true,name->name.equals("总统府"));
        assertEquals("鼓楼",trip.origin);
        assertEquals("总统府",trip.destination);
        assertThrows(IllegalArgumentException.class,()->parse("沿路看风景",DAY,true,s->{
            throw new AssertionError("Unsupported constraints must not reach Qwen");
        },true));
    }

    @Test void independentTools() {
        assertEquals(Intent.COMPARE,simple("如果我不坐火车呢？").intent);
        assertEquals(Intent.PLAN,simple("不坐高铁").intent);
        var delay=simple("如果我晚十分钟到扬州站，还赶得上原来那趟吗？");
        assertEquals(Intent.DELAY,delay.intent);
        assertEquals(10,delay.late);
        assertEquals("扬州站",delay.station);
        var schedule=simple("查一下2026-12-14扬州到南京的列车时刻表");
        assertEquals(Intent.TRAINS,schedule.intent);
        assertEquals("扬州",schedule.origin);
        assertEquals("南京",schedule.destination);
    }
    @Test void badLimitsNeverBecomeGuesses() {
        for(String s : new String[]{"明故宫到总统府，步行70000米","明故宫到总统府，不能坐地铁","最多换乘2次，不换乘",
                "13月30日出发","8:89出发","不坐高铁，只坐高铁","打车从明故宫去总统府","最多走500米，步行上限1公里",
                "晚3000分钟","步行0.0003公里","订票","从A到B，票价最便宜","不换车，换乘2次"})
            assertThrows(IllegalArgumentException.class,()->parse(s,DAY,false,null),s);
    }
    @Test void aiReceivesOnlyUnparsedTextAndCannotInventLocations() {
        var c=parse("从明故宫到总统府，最多换乘2次，行李沉，能少迈几步就好",DAY,true,phrase->{
            assertFalse(phrase.contains("明故宫")); assertFalse(phrase.contains("换乘"));
            return new Meaning("","","walk","","plan");
        });
        assertTrue(c.usedAi); assertEquals("walk",c.preference); assertEquals(2,c.maxTransfers);
        assertThrows(IllegalArgumentException.class,()->parse("手上东西挺多",DAY,true,s->
            new Meaning("扬州站","","walk","","plan")));
        assertThrows(IllegalArgumentException.class,()->parse("手上东西挺多",DAY,false,null));
    }
}
