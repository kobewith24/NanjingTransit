package cn.njtransit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static cn.njtransit.TravelPlan.*;

@SpringBootTest(properties={"transit.demo=true","transit.rail-online=false","transit.ai-enabled=false",
    "transit.amap-key=","transit.mysql-url=","transit.coachCalendar=","transit.history-file="})
@DirtiesContext
class ItineraryPlannerTest {
    @Autowired ItineraryPlanner planner;
    static LocalDateTime at(int h,int m) {return EXAMPLE_DAY.atTime(h,m);}
    static Ticket ticket() {return new Ticket(EXAMPLE_DAY,"C3868","扬州站","南京站",LocalTime.of(16,45),null,false);}
    static Visit interview(){return new Visit("面试","总统府",at(18,15),15,30);}
    static TravelPlan example(){return new TravelPlan("赴约","扬州市图书馆",at(15,44),5000,2,ticket(),List.of(interview()));}
    Analysis plan(TravelPlan p,int delay){return planner.analyze(new AnalysisRequest(p,null,delay,true),List.of());}

    @Autowired TicketResolver resolver;
    @Test void preserveEveryArchivedTicketIdentityBeforeRouting() throws Exception {
        int count=0,overnight=0;
        try(var reader=new java.io.BufferedReader(new java.io.InputStreamReader(
            Objects.requireNonNull(getClass().getResourceAsStream("/static/rail-calendar.tsv")),
            java.nio.charset.StandardCharsets.UTF_8))) {
            reader.readLine();
            for(String line;(line=reader.readLine())!=null;) {
                String[] c=line.split("\t",-1);
                LocalDate day=LocalDate.parse(c[0]);
                var from=RailStation.ALL.get(c[1]);var to=RailStation.ALL.get(c[2]);
                var number=c[3];
                var departure=LocalTime.parse(c[4]);
                var arrival=day.plusDays(Integer.parseInt(c[6])).atTime(LocalTime.parse(c[5]));
                var resolved=resolver.resolve(new Ticket(day,number,from.label(),to.label(),departure,null,false),true);
                assertTrue(resolved.valid(),line);
                assertEquals(arrival,resolved.check().ticket().arrival());
                assertEquals("VERIFIED",resolved.check().status());
                var table=resolved.locked(); assertEquals(1,table.links().size());
                var pair=table.links().getFirst();
                assertEquals(day,pair.day());assertEquals(from,pair.pair().from());assertEquals(to,pair.pair().to());
                assertEquals(1,pair.runs().size());
                assertEquals(number,pair.runs().getFirst().number());
                assertEquals(1,pair.byArrival().size());assertEquals(number,pair.byArrival().getFirst().number());
                if(!arrival.toLocalDate().equals(day))overnight++;
                count++;
            }
        }
        assertTrue(count>=1400 && overnight>0);
        System.out.println("Archived rail runs verified: "+count+", overnight: "+overnight);
    }

    @Test void lastFeasibleStartIsAnActualMinuteNotAnOffsetGuess(){
        var p=example();
        var estimate=plan(p,0).latestStart();
        assertNotNull(estimate);
        var verified=plan(new TravelPlan(null,p.origin(),estimate,p.maxWalk(),p.maxTransfers(),ticket(),p.visits()),0);
        assertTrue(verified.spareSeconds()>=0);
        var after=plan(new TravelPlan(null,p.origin(),estimate.plusMinutes(1),p.maxWalk(),p.maxTransfers(),ticket(),p.visits()),0);
        assertTrue(after.segments().isEmpty());
        assertTrue(after.issues().stream().anyMatch(v->v.code().equals("START_LATE")));
    }

    @Test void archivedTicketIsPinnedAndAdvanceChangesTheDeadline() {
        var result=plan(example(),0);
        assertEquals("VERIFIED",result.rail().status());
        assertEquals(at(17,35),result.rail().ticket().arrival());
        assertEquals(497L,result.spareSeconds());
        assertEquals(at(16,15),result.stationDeadline());
        var leg=result.segments().getFirst();
        assertEquals(at(18,0),leg.deadline());
        assertEquals(at(18,1).plusSeconds(58),leg.arrival());
        assertEquals("conflict",result.status());
        assertTrue(result.issues().stream().anyMatch(x->x.code().equals("LATE")&&x.seconds()==118L));
        assertNotNull(result.latestStart());
        assertFalse(result.latestStart().isBefore(example().startAt()));
        System.out.println("Latest confirmed minute: "+result.latestStart());
    }
    @Test void delayNeverReplacesTheBooking() {
        var result=plan(example(),10);
        assertEquals("C3868",result.plan().ticket().number());
        assertEquals(-103L,result.spareSeconds());
        assertEquals("MISSED_ENTRY",result.issues().getLast().code());
        assertTrue(result.alternatives().stream().anyMatch(r->r.number().equals("C426")));
        assertFalse(result.segments().getFirst().routes().toString().contains("C426"));
    }
    @Test void evenAnAvailableSlowerTrainMustBeLocked() {
        var p=example().withTicket(new Ticket(EXAMPLE_DAY,"C426","扬州站","南京站",null,null,false));
        var result=plan(p,0);
        assertEquals("C426",result.plan().ticket().number());
        assertEquals(797L,result.spareSeconds());
        assertEquals(at(18,8).plusSeconds(58),result.segments().getFirst().arrival());
    }
    @Test void wrongDayWrongTimeAndWrongStationsNeverSilentlySwitch() {
        var t=ticket();
        var wrong=example().withTicket(new Ticket(EXAMPLE_DAY,"C3868","扬州站","南京站",LocalTime.of(16,46),null,true));
        var result=plan(wrong,0);
        assertEquals("unverified",result.status());assertTrue(result.segments().isEmpty());
        assertEquals("MISMATCH",result.rail().status());
        assertEquals("MISMATCH",plan(example().withTicket(new Ticket(EXAMPLE_DAY,t.number(),"扬州东站","南京南站",null,null,false)),0).rail().status());
        assertThrows(IllegalArgumentException.class,()->plan(example().withTicket(new Ticket(EXAMPLE_DAY.plusDays(1),t.number(),t.from(),t.to(),null,null,false)),0));
    }
    @Test void ticketAloneAndNoticeAloneCanBothBePlanned() {
        var a=plan(new TravelPlan(null,"扬州市图书馆",null,null,null,ticket(),List.of()),0);
        assertEquals("C3868",a.plan().ticket().number());
        assertFalse(a.segments().isEmpty());assertNotNull(a.latestStart());
        assertEquals(at(17,40),a.segments().getFirst().arrival());
        var b=plan(new TravelPlan(null,"明故宫",at(16,0),null,null,null,List.of(interview())),0);
        assertFalse(b.segments().isEmpty());assertNotNull(b.latestStart());
        assertEquals("ok",b.status());
    }
    @Test void detectOverlapsAndRetainRemainingBudgetAcrossVisits() {
        var a=plan(new TravelPlan(null,"明故宫",at(17,45),1000,2,null,List.of(
            interview(),new Visit("报到","明故宫",at(18,40),0,10))),0);
        assertTrue(a.issues().stream().anyMatch(r->r.code().equals("OVERLAP")));
        assertTrue(a.issues().stream().anyMatch(r->r.code().equals("LATE")));
        assertTrue(a.walked()<=1000);
        if(a.segments().size()>1)assertFalse(a.segments().get(1).departure().isBefore(at(18,45)));
    }
}
