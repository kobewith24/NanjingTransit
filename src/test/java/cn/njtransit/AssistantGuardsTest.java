package cn.njtransit;

import static cn.njtransit.Model.*;
import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.InetSocketAddress;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class AssistantGuardsTest {
    @Test void aFeasibleRouteOutsideTheUnrestrictedTopFiveIsKept() {
        var options=new ArrayList<Candidate>();
        for(int i=1;i<=5;i++) {
            var a=new Leg(Mode.BUS,"A"+i,"起点","中转"+i,"",60,500,0,"","",List.of());
            var b=new Leg(Mode.METRO,"B"+i,"中转"+i,"终点","",60+i,500,0,"","",List.of());
            options.add(new Candidate(List.of(a,b)));
        }
        options.add(new Candidate(List.of(new Leg(Mode.BUS,"直达","起点","终点","",300,900,0,"","",List.of()))));
        var now=Corridor.REPLAY;
        var original=Planner.rank(options,now,Map.of(),Map.of(),500,"fast");
        assertEquals(5,original.size());
        assertTrue(original.stream().allMatch(o->o.transfers()==1));
        var direct=Planner.rank(options,now,Map.of(),Map.of(),500,"fast",null,now,false,
                Coaches.calendar,new Planner.Limits(now.plusSeconds(300),0));
        assertEquals(1,direct.size());
        assertEquals(300,direct.getFirst().seconds());
        assertFalse(new Planner.Limits(now.plusSeconds(299),0).allows(direct.getFirst()));
    }

    @Test void singleModelSlotAndLocalHttpFailureAreIsolated() throws Exception {
        var entered=new CountDownLatch(1);
        var reply=new CountDownLatch(1);
        var count=new AtomicInteger();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/api/chat",exchange->{
            try(exchange) {
                exchange.getRequestBody().readAllBytes();
                count.incrementAndGet();
                entered.countDown();
                try { reply.await(6,TimeUnit.SECONDS); }
                catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                exchange.sendResponseHeaders(503,-1);
            }
        });
        server.start();
        var registry=new SimpleMeterRegistry();
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var helper=new LocalTripInterpreter(true,server.getAddress().getPort(),8,new ObjectMapper(),registry);
            var job=pool.submit(()->assertThrows(IllegalArgumentException.class,()->helper.preference("我希望节约时间")));
            try {
                assertTrue(entered.await(5,TimeUnit.SECONDS));
                assertTrue(assertThrows(IllegalArgumentException.class,()->helper.interpret("行李太重"))
                        .getMessage().contains("上一条"));
                var change=TripLanguage.parse("从明故宫到总统府",Corridor.REPLAY.atZone(Planner.ZONE).toLocalDate(),true,helper);
                assertFalse(change.usedAi);
            } finally { reply.countDown(); }
            assertTrue(job.get(10, TimeUnit.SECONDS).getMessage().contains("暂不可用"));
            assertEquals(1,count.get());
            assertThrows(IllegalArgumentException.class,()->helper.interpret("我希望轻松一些"));
            assertEquals(2,count.get());
            assertEquals(2,registry.counter("transit.assistant.model.failures").count());
        } finally {server.stop(0);registry.close();}
    }
}
