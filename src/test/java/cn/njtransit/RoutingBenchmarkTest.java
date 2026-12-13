package cn.njtransit;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Repeatable full-search benchmark. No HTTP, database, system clock or user's observations. */
@EnabledIfSystemProperty(named="transit.benchmark", matches="true")
class RoutingBenchmarkTest {
    @Test void warmRoutes(@TempDir Path dir) throws Exception {
        var mapper = new ObjectMapper();
        var net = new LocalNetwork(mapper);
        var model = new Forecast(new History(mapper,dir.resolve("empty").toString()));
        var thread = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        for (String[] scenario : List.of(
                new String[]{"明故宫","总统府","2026-12-08T08:00"},
                new String[]{"南京南站","仙林中心","2026-12-08T08:30"},
                new String[]{"扬州市图书馆","总统府","2026-12-08T15:44"})) {
            var when = LocalDateTime.parse(scenario[2]).atZone(Planner.ZONE).toInstant();
            int n = Integer.getInteger("transit.repetitions",20);
            long[] ns = new long[n];
            long allocated = 0;
            int best = -1;
            int warmups = Integer.getInteger("transit.warmups",5);
            for (int i=-warmups; i<n; i++) {
                long start = System.nanoTime(), before = thread.getCurrentThreadAllocatedBytes();
                var paths = net.routes(scenario[0],scenario[1],5000,when,model);
                var routes = Planner.rank(paths,when,Map.of(),Map.of(),5000,"fast",model,when);
                if (i>=0) {
                    ns[i]=System.nanoTime()-start;
                    allocated+=thread.getCurrentThreadAllocatedBytes()-before;
                }
                assertFalse(routes.isEmpty());
                if (best<0) best=routes.getFirst().seconds();
                assertEquals(best,routes.getFirst().seconds());
            }
            Arrays.sort(ns);
            System.out.printf(Locale.ROOT, "BENCH %s -> %s best=%ds n=%d p50=%.2fms p95=%.2fms alloc=%.2fMiB%n",
                    scenario[0],scenario[1],best,n,ns[(n-1)/2]/1e6,ns[(int)Math.ceil(n*.95)-1]/1e6,
                    allocated/(1048576.0*n));
        }
    }
}
