package cn.njtransit;

import com.fasterxml.jackson.databind.*;
import com.github.benmanes.caffeine.cache.*;
import io.micrometer.core.instrument.*;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.annotation.PreDestroy;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.*;
import org.springframework.stereotype.Component;

/** Share an in-flight request, never a caller's cancellation or timeout. */
@Component
class Remote {
    private final ObjectMapper json;
    private final String busToken=Objects.toString(System.getenv("APIZERO_KEY"),"").strip();
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final HttpClient railHttp=railClient();
    private final ExecutorService loaders=Executors.newVirtualThreadPerTaskExecutor();
    private final Semaphore bus, route, traffic;
    private final Semaphore rail=new Semaphore(2);
    private final MeterRegistry metrics;
    private record Key(URI uri, int ttl) {}
    private final Cache<Key,JsonNode> cache;
    private final ConcurrentMap<Key,CompletableFuture<JsonNode>> pending=new ConcurrentHashMap<>();

    Remote(ObjectMapper json) { this(json,new SimpleMeterRegistry(),8,6,4,1024); }

    @Autowired
    Remote(ObjectMapper json, MeterRegistry metrics, @Value("${transit.bus-concurrency:8}") int buses,
           @Value("${transit.amap-concurrency:6}") int routes, @Value("${transit.road-concurrency:4}") int roads,
           @Value("${transit.cache-size:1024}") int capacity) {
        this.json=json;
        this.metrics=metrics;
        if(Math.min(Math.min(buses,routes),Math.min(roads,capacity))<1)
            throw new IllegalArgumentException("并发数和缓存容量必须为正数");
        bus=new Semaphore(buses);
        route=new Semaphore(routes);
        traffic=new Semaphore(roads);
        cache=Caffeine.newBuilder().maximumSize(capacity)
                .expireAfter(Expiry.<Key,JsonNode>creating((key,data)->Duration.ofSeconds(key.ttl())))
                .build();
        metrics.gauge("transit.remote.inflight",pending,Map::size);
    }

    // Some Windows JDK distributions do not ship the CFCA root used by 12306.
    // Honor an explicit JSSE trust store. Never disable PKIX or host verification.
    private HttpClient railClient() {
        if(!System.getProperty("os.name","").startsWith("Windows")
                || System.getProperty("javax.net.ssl.trustStore")!=null) return http;
        try {
            var roots=java.security.KeyStore.getInstance("Windows-ROOT");
            roots.load(null,null);
            var tm=javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
            tm.init(roots);
            var context=javax.net.ssl.SSLContext.getInstance("TLS");
            context.init(null,tm.getTrustManagers(),null);
            return HttpClient.newBuilder().sslContext(context).connectTimeout(Duration.ofSeconds(2)).build();
        } catch(java.security.GeneralSecurityException | java.io.IOException ex) {
            org.slf4j.LoggerFactory.getLogger(Remote.class).warn("无法加载系统证书，铁路查询使用 JVM 默认信任库");
            return http;
        }
    }

    @PreDestroy void close() {
        loaders.shutdownNow();
        if(railHttp!=http)railHttp.shutdownNow();
        http.shutdownNow();
    }

    JsonNode get(String endpoint, Map<String,String> params, int ttl) {
        String query=params.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .map(p->enc(p.getKey())+"="+enc(p.getValue())).collect(Collectors.joining("&"));
        var key=new Key(URI.create(endpoint+"?"+query),ttl);
        var hit=cache.getIfPresent(key);
        if(hit!=null) {
            metrics.counter("transit.cache.requests","result","hit").increment();
            return hit;
        }
        var mine=new CompletableFuture<JsonNode>();
        var shared=pending.putIfAbsent(key,mine);
        if(shared==null) {
            shared=mine;
            try { loaders.execute(()->load(key,mine)); }
            catch(RejectedExecutionException stopped) {
                pending.remove(key,mine);
                mine.completeExceptionally(new ProviderError("服务正在关闭"));
            }
        } else metrics.counter("transit.cache.requests","result","merged").increment();
        try { return shared.get(); }
        catch(InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProviderError("请求已中断");
        } catch(ExecutionException e) {
            if(e.getCause() instanceof RuntimeException ex) throw ex;
            throw new ProviderError("外部请求失败");
        }
    }

    private void load(Key key, CompletableFuture<JsonNode> future) {
        Semaphore limit="kyfw.12306.cn".equals(key.uri().getHost())?rail:
                "v1.apizero.cn".equals(key.uri().getHost())?bus:
                key.uri().getPath().contains("/traffic/")?traffic:route;
        String source=limit==rail?"rail":limit==bus?"bus":limit==traffic?"road":"amap";
        try {
            // A previous leader may have published between getIfPresent and putIfAbsent.
            var data=cache.getIfPresent(key);
            if(data==null) {
                metrics.counter("transit.cache.requests","result","miss").increment();
                if(!limit.tryAcquire(150,TimeUnit.MILLISECONDS)) throw new ProviderError("外部请求并发已满");
                try {
                    data=metrics.timer("transit.remote.duration","source",source).record(()->request(key.uri()));
                } finally { limit.release(); }
                boolean success=limit==rail?data.path("status").asBoolean() && data.path("data").isArray()
                        :limit==bus?data.path("code").asInt(-1)==0 && data.path("data").isObject()
                        :"1".equals(data.path("status").asText());
                if(success && key.ttl()>0) cache.put(key,data);
                if(!success) metrics.counter("transit.remote.failure","source",source).increment();
            }
            pending.remove(key,future);
            future.complete(data);
        } catch(Throwable error) {
            pending.remove(key,future);
            metrics.counter("transit.remote.failure","source",source).increment();
            future.completeExceptionally(error);
            if(error instanceof Error fatal) throw fatal;
        }
    }

    JsonNode request(URI uri) {
        try {
            var builder=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(4));
            if("kyfw.12306.cn".equals(uri.getHost())) builder.header("Accept","application/json");
            if("v1.apizero.cn".equals(uri.getHost()) && !busToken.isEmpty())
                builder.header("Authorization","Bearer "+busToken);
            var client="kyfw.12306.cn".equals(uri.getHost())?railHttp:http;
            var response=client.send(builder.GET().build(),HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if(response.statusCode()!=200) throw new ProviderError("上游 HTTP "+response.statusCode());
            JsonNode data=json.readTree(response.body());
            if(data==null || !data.isObject()) throw new ProviderError("上游返回格式异常");
            return data;
        } catch(InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProviderError("请求已中断");
        } catch(java.io.IOException e) {
            throw new ProviderError("数据服务连接失败或超时");
        }
    }

    private static String enc(String value) { return URLEncoder.encode(value,StandardCharsets.UTF_8); }
}
class ProviderError extends RuntimeException {
    ProviderError(String msg) { super(msg); }
}
