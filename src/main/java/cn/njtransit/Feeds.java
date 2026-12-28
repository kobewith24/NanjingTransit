package cn.njtransit;

import static cn.njtransit.Model.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.*;
import java.time.format.*;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
class Feeds {
    private final Remote remote;
    private final Amap amap;
    Feeds(Remote remote, Amap amap) { this.remote=remote; this.amap=amap; }

    List<Instant> arrivals(BusKey key, Instant now) {
        if (key.direction().isBlank()) return List.of();
        var hits = new TreeSet<Instant>();
        var data = station(key,1);
        hits.addAll(parseArrivals(data,key,now));
        for (var platform : data.path("data").path("platforms")) {
            int id = platform.path("direction").asInt();
            if (id<=1 || id>8) continue;
            boolean serves=false;
            for (var name : platform.path("lines"))
                if (normalize(name.asText()).equals(normalize(Region.bare(key.line())))) serves=true;
            if (serves) {
                try { hits.addAll(parseArrivals(station(key,id),key,now)); }
                catch (ProviderError failure) {
                    // A secondary platform failure must not erase a valid same-direction ETA.
                    if (hits.isEmpty()) throw failure;
                }
            }
        }
        return List.copyOf(hits);
    }
    private JsonNode station(BusKey key, int platform) {
        var data=remote.get("https://v1.apizero.cn/api/bus-realtime",Map.of("type","query","city",Region.operator(key.line()).name(),
                "station",Region.bare(key.station()),"direction",String.valueOf(platform)),25);
        if (data.path("code").asInt(-1)!=0) throw new ProviderError("公交到站服务未返回数据，可能已达调用额度");
        return data;
    }
    static List<Instant> parseArrivals(JsonNode root, BusKey key, Instant now) {
        var hits = new TreeSet<Instant>();
        var data = root.path("data");
        if (root.path("code").asInt(-1)!=0 || !data.path("city").asText().equals(Region.operator(key.line()).name())
                || !normalize(data.path("station").asText()).equals(normalize(Region.bare(key.station())))
                || key.direction().isBlank()) return List.of();
        String updated = data.path("updated_at").asText();
        try {
            if (!updated.isBlank()) {
                Instant observed=LocalDateTime.parse(updated.replace(' ','T')).atZone(Planner.ZONE).toInstant();
                if (observed.isBefore(now.minusSeconds(150)) || observed.isAfter(now.plusSeconds(60))) return List.of();
            }
        } catch (DateTimeParseException ignored) { return List.of(); }
        for (var row : data.path("lines")) {
            if (!normalize(row.path("line").asText()).equals(normalize(Region.bare(key.line())))
                    || !normalize(row.path("terminal").asText()).equals(normalize(Region.bare(key.direction())))) continue;
            for (var bus : row.path("buses")) {
                String status=bus.path("status").asText();
                if (status.contains("已过") || status.contains("暂无")) continue;
                long epoch=bus.path("arrival_timestamp").asLong();
                try {
                    // Different provider snapshots use seconds or milliseconds since epoch.
                    Instant eta=epoch>=1_000_000_000_000L ? Instant.ofEpochMilli(epoch) :
                            epoch>=1_000_000_000L ? Instant.ofEpochSecond(epoch) :
                            LocalDateTime.parse(bus.path("arrival_time").asText().replace(' ','T')).atZone(Planner.ZONE).toInstant();
                    if (!eta.isBefore(now) && eta.isBefore(now.plusSeconds(3*3600))) hits.add(eta);
                } catch (DateTimeParseException ignored) {}
            }
        }
        return List.copyOf(hits);
    }
    private static String normalize(String s) {
        return s.replaceAll("[（(][东西南北]站台[）)]","").replaceAll("[^\\p{IsHan}A-Za-z0-9]","").toUpperCase(Locale.ROOT);
    }

    // Sample the middle of this bus leg and match reported road geometry to its direction.
    Road road(Leg leg) {
        var shape = leg.shape();
        if (shape.size()<2 || leg.meters()<100) return null;
        var center = shape.get(shape.size()/2);
        var data = amap.query("/v3/traffic/status/circle",Map.of("location",center.coord(),"radius","1500",
                "level","6","extensions","all"),50);
        return applySpeeds(leg,data.path("trafficinfo").path("roads"));
    }
    private record Link(Point a, Point b, int speed) {}
    static Road applySpeeds(Leg leg,JsonNode roads) {
        List<Link> links = new ArrayList<>();
        for (var road : roads) {
            int speed = road.path("speed").asInt();
            if (speed<1 || speed>120) continue;
            List<Point> points = Amap.shape(road.path("polyline").asText());
            for (int i=1;i<points.size();i++) links.add(new Link(points.get(i-1),points.get(i),speed));
        }
        double total=0, matched=0, seconds=0;
        var path=leg.shape();
        for (int i=1;i<path.size();i++) {
            Point a=path.get(i-1), b=path.get(i);
            double dx=(b.lng()-a.lng())*94000, dy=(b.lat()-a.lat())*111000, len=Math.hypot(dx,dy);
            if (len<1) continue;
            total+=len;
            double closest=35;
            int speed=0;
            for (var link : links) {
                double x=(link.b.lng()-link.a.lng())*94000, y=(link.b.lat()-link.a.lat())*111000;
                double norm=Math.hypot(x,y);
                if (norm<1 || (dx*x+dy*y)/(norm*len)<0.82) continue;
                double qx=((a.lng()+b.lng())/2-link.a.lng())*94000;
                double qy=((a.lat()+b.lat())/2-link.a.lat())*111000;
                double t=Math.clamp((qx*x+qy*y)/(norm*norm),0,1);
                double distance=Math.hypot(qx-t*x,qy-t*y);
                if (distance<closest) {closest=distance; speed=link.speed;}
            }
            if (speed>0) { matched+=len; seconds+=len*3.6/speed; }
        }
        if (total==0 || matched/total<0.15) return null;
        // Baseline includes dwell time. Adjust only when matched roads imply a slower running time.
        double baseline=leg.seconds()*matched/total;
        int revised=leg.seconds()+(int)Math.round(Math.max(0,seconds-baseline));
        return new Road(revised,"实时路速覆盖 "+Math.round(100*matched/total)+"% · 仅修正低速路段");
    }
}