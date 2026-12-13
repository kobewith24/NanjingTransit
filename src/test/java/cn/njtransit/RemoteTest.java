package cn.njtransit;

import com.fasterxml.jackson.databind.*;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URI;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class RemoteTest {
    private final ObjectMapper json=new ObjectMapper();
    private final SimpleMeterRegistry metrics=new SimpleMeterRegistry();
    private static final String API="https://v1.apizero.cn/api/bus-realtime";
    private final AtomicInteger calls=new AtomicInteger();
    private Remote remote;

    @AfterEach void close() { if(remote!=null)remote.close(); metrics.close(); }

    @Test void simultaneousRequestsShareOneLoadAndHitCache() throws Exception {
        var start=new CyclicBarrier(10);
        var release=new CountDownLatch(1);
        remote=new Remote(json,metrics,4,2,2,20) {
            @Override JsonNode request(URI uri) {
                calls.incrementAndGet();
                try { assertTrue(release.await(5,TimeUnit.SECONDS)); }
                catch(InterruptedException e) { throw new AssertionError(e); }
                return json.createObjectNode().put("code",0).set("data",json.createObjectNode());
            }
        };
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()) {
            var jobs=new ArrayList<Future<JsonNode>>();
            for(int i=0;i<10;i++)jobs.add(executor.submit(()->{
                start.await(3,TimeUnit.SECONDS);
                return remote.get(API,Map.of("city","南京","station","明故宫"),25);
            }));
            var merged=metrics.counter("transit.cache.requests","result","merged");
            long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
            while(merged.count()<9 && System.nanoTime()<until)Thread.sleep(5);
            release.countDown();
            for(var f:jobs)assertEquals(0,f.get(2,TimeUnit.SECONDS).path("code").asInt());
            assertEquals(9,merged.count());
            remote.get(API,Map.of("station","明故宫","city","南京"),25);
            assertEquals(1,calls.get());
            assertEquals(1,metrics.counter("transit.cache.requests","result","hit").count());
        }
    }

    @Test void errorsAndExpiredDataCanBeRetried() throws Exception {
        remote=new Remote(json) {
            @Override JsonNode request(URI uri) {
                return switch(calls.incrementAndGet()) {
                    case 1 -> throw new ProviderError("HTTP 429");
                    case 2 -> json.createObjectNode().put("code",429);
                    default -> json.createObjectNode().put("code",0).set("data",json.createObjectNode());
                };
            }
        };
        assertThrows(ProviderError.class,()->remote.get(API,Map.of(),1));
        assertEquals(429,remote.get(API,Map.of(),1).get("code").intValue());
        remote.get(API,Map.of(),1);
        remote.get(API,Map.of(),1);
        assertEquals(3,calls.get());
        Thread.sleep(1100);
        remote.get(API,Map.of(),1);
        assertEquals(4,calls.get());
    }

    @Test void providersDoNotSharePermits() throws Exception {
        var gate=new CountDownLatch(1);
        var entered=new CountDownLatch(1);
        remote=new Remote(json,metrics,1,1,1,10) {
            @Override JsonNode request(URI uri) {
                if(uri.getHost().equals("v1.apizero.cn")) {
                    entered.countDown();
                    try { gate.await(4,TimeUnit.SECONDS); }
                    catch(InterruptedException e){ throw new AssertionError(e); }
                }
                return json.createObjectNode().put("status","1");
            }
        };
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()) {
            var job=executor.submit(()->remote.get(API,Map.of("id","1"),1));
            try {
                assertTrue(entered.await(2,TimeUnit.SECONDS));
                assertThrows(ProviderError.class,()->remote.get(API,Map.of("id","2"),1));
                assertNotNull(remote.get("https://restapi.amap.com/v3/place/text",Map.of(),1));
            } finally { gate.countDown(); }
            job.get();
        }
    }

    @Test void deadlineKeepsFinishedWorkAndCancelsStragglers() throws Exception {
        var notes=new LinkedHashSet<String>();
        try(var executor=Executors.newVirtualThreadPerTaskExecutor();
            var live=new LiveQuery(executor,250,notes)) {
            var slow=live.submit(()->{Thread.sleep(10000);return 1;});
            var done=live.submit(()->2);
            assertEquals(2,done.get(1,TimeUnit.SECONDS));
            assertNull(live.await(slow,"timeout"));
            assertTrue(live.timedOut());
            assertTrue(slow.isCancelled());
            assertEquals(2,live.await(done,"unexpected"));
            assertEquals(Set.of("timeout"),notes);
        }
    }
}
