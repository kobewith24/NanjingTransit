package cn.njtransit;

import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.ToLongFunction;
import javax.net.ssl.HttpsURLConnection;

/** The phone only contacts the two public providers. No app secrets or account cookies. */
final class Remote {
    private static final String BUS="https://v1.apizero.cn/api/bus-realtime";
    private static final String RAIL="https://kyfw.12306.cn/otn/leftTicketPrice/queryAllPublicPrice";
    private final ObjectMapper json;
    private final Map<String,CompletableFuture<JsonNode>> flights=new ConcurrentHashMap<>();
    private final Expiring<String,JsonNode> busCache=new Expiring<>(128,v->25000);
    private final boolean online;
    Remote(ObjectMapper json,boolean online){this.json=json;this.online=online;}

    JsonNode get(String endpoint,Map<String,String> params,int ttl) {
        if(!online || (!BUS.equals(endpoint) && !RAIL.equals(endpoint)))throw new ProviderError("未启用在线查询");
        try {
            var url=new StringBuilder(endpoint);
            for(var e:new TreeMap<>(params).entrySet())
                url.append(url.length()==endpoint.length()?'?':'&').append(URLEncoder.encode(e.getKey(),"UTF-8"))
                        .append('=').append(URLEncoder.encode(e.getValue(),"UTF-8"));
            var key=url.toString();
            var cached=ttl>0?busCache.getIfPresent(key):null;
            if(cached!=null)return cached;
            var mine=new CompletableFuture<JsonNode>();
            var prior=flights.putIfAbsent(key,mine);
            if(prior!=null)return prior.get(4,TimeUnit.SECONDS);
            try {
                var data=request(new URL(key));
                if(ttl>0 && data.path("code").asInt(-1)==0 && data.path("data").isObject())busCache.put(key,data);
                mine.complete(data);
                return data;
            } catch(Exception ex) {
                mine.completeExceptionally(ex);
                throw ex;
            } finally {flights.remove(key,mine);}
        } catch(InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProviderError("已取消外部时刻查询");
        } catch(Exception e) {throw new ProviderError("查询超时或外部时刻暂不可用");}
    }

    private JsonNode request(URL url) throws IOException {
        var conn=(HttpsURLConnection)url.openConnection();
        conn.setConnectTimeout(2200);
        conn.setReadTimeout(3200);
        conn.setInstanceFollowRedirects(false);
        conn.setUseCaches(false);
        conn.setRequestProperty("Accept","application/json");
        try {
            if(conn.getResponseCode()!=200)throw new IOException("Unexpected HTTP response");
            try(var in=conn.getInputStream(); var out=new ByteArrayOutputStream()) {
                var buf=new byte[8192];
                for(int n;(n=in.read(buf))>=0;) {
                    if(out.size()+n>2000000 || Thread.currentThread().isInterrupted())throw new IOException("Invalid response");
                    out.write(buf,0,n);
                }
                var root=json.readTree(out.toByteArray());
                if(root==null || !root.isObject())throw new IOException("Expected JSON");
                return root;
            }
        } finally {conn.disconnect();}
    }
}

final class ProviderError extends RuntimeException {
    ProviderError(String message){super(message);}
}

final class Expiring<K,V> {
    private record Entry<T>(T value,long expires) {}
    private final LinkedHashMap<K,Entry<V>> cache=new LinkedHashMap<>(16,.75f,true);
    private final int maxSize;
    private final ToLongFunction<V> ttl;
    Expiring(int maxSize,ToLongFunction<V> ttl){this.maxSize=maxSize;this.ttl=ttl;}
    synchronized V getIfPresent(K key){
        var entry=cache.get(key);
        if(entry==null)return null;
        if(entry.expires-System.nanoTime()>0)return entry.value;
        cache.remove(key);
        return null;
    }
    synchronized void put(K key,V value){
        cache.put(key,new Entry<>(value,System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(ttl.applyAsLong(value))));
        if(cache.size()>maxSize)cache.remove(cache.keySet().iterator().next());
    }
}
