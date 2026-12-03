package cn.njtransit;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
class MapGateway {
    private final String key;
    private final String code;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();

    MapGateway(@Value("${AMAP_JS_KEY:}") String key, @Value("${AMAP_JS_CODE:}") String code) {
        this.key = key.strip();
        this.code = code.strip();
    }

    @GetMapping("/api/map/config")
    ResponseEntity<Map<String,String>> config() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(Map.of("jsKey", code.isEmpty() ? "" : key));
    }

    // JS API's serviceHost proxy. Only the map style and reverse geocoding services are needed.
    @GetMapping({"/_AMapService/v4/map/styles", "/_AMapService/v3/geocode/regeo"})
    ResponseEntity<byte[]> proxy(HttpServletRequest request) {
        if (key.isEmpty() || code.isEmpty() || !key.equals(request.getParameter("key"))
                || request.getParameterValues("key").length != 1 || request.getParameter("jscode") != null)
            return ResponseEntity.badRequest().build();
        String target = request.getRequestURI().endsWith("/styles")
                ? "https://webapi.amap.com/v4/map/styles" : "https://restapi.amap.com/v3/geocode/regeo";
        try {
            var uri = URI.create(target + "?" + request.getQueryString() + "&jscode="
                    + URLEncoder.encode(code, StandardCharsets.UTF_8));
            var http = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(6));
            String referer = request.getHeader("Referer");
            if (referer != null) http.header("Referer", referer);
            var result = client.send(http.build(), HttpResponse.BodyHandlers.ofByteArray());
            if (result.statusCode() != 200) return ResponseEntity.status(502).build();
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .header("Content-Type", result.headers().firstValue("Content-Type").orElse("application/json"))
                    .body(result.body());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ResponseEntity.status(503).build();
        } catch (IOException | IllegalArgumentException e) {
            return ResponseEntity.status(502).build();
        }
    }
}