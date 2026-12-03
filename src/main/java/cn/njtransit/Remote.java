package cn.njtransit;

import com.fasterxml.jackson.databind.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
class Remote {
    private final ObjectMapper json;
    private final String busToken = Objects.toString(System.getenv("APIZERO_KEY"),"").strip();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private record Entry(Instant expiry, JsonNode data) {}
    private final Map<URI,Entry> cache = new ConcurrentHashMap<>();

    Remote(ObjectMapper json) { this.json = json; }

    JsonNode get(String endpoint, Map<String,String> params, int ttl) {
        String query = params.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .map(p -> enc(p.getKey()) + "=" + enc(p.getValue())).collect(Collectors.joining("&"));
        URI uri = URI.create(endpoint + "?" + query);
        Instant now = Instant.now();
        Entry cached = cache.get(uri);
        if (cached != null && cached.expiry().isAfter(now)) return cached.data();
        try {
            var builder = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5));
            if ("v1.apizero.cn".equals(uri.getHost()) && !busToken.isEmpty()) builder.header("Authorization","Bearer "+busToken);
            var request = builder.GET().build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) throw new ProviderError("上游 HTTP " + response.statusCode());
            JsonNode data = json.readTree(response.body());
            if (data == null || !data.isObject()) throw new ProviderError("上游返回格式异常");
            if (ttl > 0 && !data.path("status").asText().equals("0") && data.path("code").asInt(0)==0) {
                if (cache.size() >= 512) cache.clear();
                cache.put(uri, new Entry(now.plusSeconds(ttl),data));
            }
            return data;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProviderError("请求已中断");
        } catch (java.io.IOException e) {
            throw new ProviderError("数据服务连接失败或超时");
        }
    }

    private static String enc(String value) { return URLEncoder.encode(value,StandardCharsets.UTF_8); }
}
class ProviderError extends RuntimeException {
    ProviderError(String msg) { super(msg); }
}