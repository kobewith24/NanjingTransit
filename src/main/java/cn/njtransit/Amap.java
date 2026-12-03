package cn.njtransit;

import static cn.njtransit.Model.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class Amap {
    private final Remote remote;
    private final String key;
    Amap(Remote remote, @Value("${transit.amap-key}") String key) {
        this.remote = remote; this.key = key.strip();
    }
    boolean configured() { return !key.isEmpty(); }

    JsonNode query(String path, Map<String,String> params, int ttl) {
        var q = new HashMap<>(params);
        q.put("key",key);
        JsonNode root = remote.get("https://restapi.amap.com" + path,q,ttl);
        if (!"1".equals(root.path("status").asText())) {
            String code = root.path("infocode").asText();
            throw new ProviderError("高德服务未返回结果" + (code.matches("\\d{5}") ? "（"+code+"）" : ""));
        }
        return root;
    }
    Point locate(String input) {
        if (input.matches("[-+.0-9]+,[-+.0-9]+")) return local(Point.parse(input));
        var city=Region.cities.stream().filter(c->input.startsWith(c.name())).findFirst().orElse(Region.cities.getFirst());
        JsonNode hits = query("/v3/place/text",Map.of("keywords",Region.bare(input),"city",city.code(),"citylimit","true",
                "offset","5","page","1","extensions","base"),3600).path("pois");
        for (var hit : hits) {
            if (hit.path("adcode").asText().startsWith(city.code().substring(0,4)) && hit.path("location").isTextual())
                return local(Point.parse(hit.path("location").asText()));
        }
        throw new IllegalArgumentException(city.name()+"未找到地点「" + input + "」，可使用更完整的名称或高德坐标");
    }
    private Point local(Point p) {
        Region.require(p,true);
        return p;
    }
    List<Candidate> transit(Point a, Point b, String start, String end, String strategy) {
        var data = query("/v3/direction/transit/integrated",Map.of("origin",a.coord(),"destination",b.coord(),
                "city",Region.require(a,true).code(),"cityd",Region.require(b,true).code(),"strategy",strategy,"extensions","all"),20);
        return parseTransit(data,start,end,a,b);
    }
    Candidate walking(Point a,Point b,String start,String end) {
        JsonNode path = query("/v3/direction/walking",Map.of("origin",a.coord(),"destination",b.coord()),300)
                .path("route").path("paths").path(0);
        if (path.path("duration").asInt() <= 0) return null;
        return new Candidate(List.of(walkPath(start,end,path,a,b,null,null)));
    }
    static Leg walk(String from,String to,int seconds,int meters) {
        return new Leg(Mode.WALK,"步行",from,to,"",seconds,meters,0,"","",List.of());
    }

    private static Point location(JsonNode field) {
        return shape(field.asText()).stream().findFirst().orElse(null);
    }

    private static List<Point> anchored(List<Point> path,Point a,Point b) {
        var result=new ArrayList<>(path);
        if(a!=null && (result.isEmpty() || !a.equals(result.getFirst()))) result.addFirst(a);
        if(b!=null && (result.isEmpty() || !b.equals(result.getLast()))) result.add(b);
        return List.copyOf(result);
    }

    private static Portal portal(JsonNode value,String station,String action) {
        var p=location(value.path("location"));
        if(p==null)return null;
        String name=value.path("name").asText("出入口");
        return new Portal(p,name.startsWith(station)?name:station+" "+name,action);
    }

    private static Leg walkPath(String from,String to,JsonNode walking,Point a,Point b,Portal exit,Portal entrance) {
        var path=new ArrayList<Point>();
        boolean incomplete=false;
        for(var step:walking.path("steps")) {
            var part=shape(step.path("polyline").asText());
            if(part.size()<2) incomplete=true;
            path.addAll(part);
        }
        if(path.isEmpty()) path.addAll(shape(walking.path("polyline").asText()));
        var portals=new ArrayList<Portal>();
        boolean schematic=incomplete || path.size()<2;
        if(exit!=null){portals.add(exit);path.addFirst(exit.point());}
        if(entrance!=null){portals.add(entrance);path.add(entrance.point());}
        int meters=walking.path("distance").asInt();
        int seconds=walking.path("duration").asInt();
        return new Leg(Mode.WALK,"步行",from,to,"",seconds>0?seconds:(int)Math.ceil(meters/1.2),meters,0,"","",
                anchored(path,a!=null?a:location(walking.path("origin")),b!=null?b:location(walking.path("destination"))),
                schematic,portals);
    }

    static List<Candidate> parseTransit(JsonNode root,String start,String end) {
        return parseTransit(root,start,end,location(root.path("route").path("origin")),location(root.path("route").path("destination")));
    }
    private static List<Candidate> parseTransit(JsonNode root,String start,String end,Point origin,Point destination) {
        List<Candidate> result = new ArrayList<>();
        for (JsonNode route : root.path("route").path("transits")) {
            List<List<Leg>> variants = new ArrayList<>();
            variants.add(new ArrayList<>());
            String previous = start;
            Point previousPoint=origin;
            Portal previousExit=null;
            boolean supported = true;
            for (JsonNode seg : route.path("segments")) {
                JsonNode lines = seg.path("bus").path("buslines");
                JsonNode line = lines.path(0);
                if (seg.path("railway").path("id").isValueNode() || seg.path("taxi").path("distance").asInt()>0) {
                    supported = false; break;
                }
                String station = line.path("departure_stop").path("name").asText(end);
                JsonNode walking = seg.path("walking");
                if (walking.path("distance").asInt()>0) {
                    Point next=line.isMissingNode()?destination:location(line.path("departure_stop").path("location"));
                    Leg transfer=walkPath(previous,station,walking,previousPoint,next,
                            previousExit,portal(seg.path("entrance"),station,"进站"));
                    variants.forEach(steps -> steps.add(transfer));
                }
                if (line.isMissingNode()) continue;
                String dest=line.path("arrival_stop").path("name").asText();
                List<Leg> rides=new ArrayList<>();
                for (var alternative : lines) {
                    if (!station.equals(alternative.path("departure_stop").path("name").asText())
                            || !dest.equals(alternative.path("arrival_stop").path("name").asText())) continue;
                    Leg ride=parseRide(alternative,station,dest);
                    if (ride!=null) rides.add(ride);
                }
                if (rides.isEmpty()) { supported=false; break; }
                List<List<Leg>> next=new ArrayList<>();
                for (var prefix : variants) {
                    for (var ride : rides) {
                        var steps=new ArrayList<>(prefix);
                        steps.add(ride);
                        next.add(steps);
                        if (next.size()>=24) break;
                    }
                    if (next.size()>=24) break;
                }
                variants=next;
                previous=dest;
                previousExit=portal(seg.path("exit"),dest,"出站");
                previousPoint=location(line.path("arrival_stop").path("location"));
            }
            if (supported) for (var steps : variants) if (!steps.isEmpty()) result.add(new Candidate(List.copyOf(steps)));
        }
        return result;
    }

    private static Leg parseRide(JsonNode line,String station,String dest) {
        String raw=line.path("name").asText().replace('（','(').replace('）',')');
        String name=raw.split("\\(",2)[0].strip(), type=line.path("type").asText();
        if (name.isEmpty() || name.contains("轮渡") || type.contains("轮渡") || name.contains("有轨电车")) return null;
        Mode mode=name.contains("地铁") || type.contains("地铁") ? Mode.METRO : Mode.BUS;
        int sep=raw.lastIndexOf("--"), close=raw.lastIndexOf(')');
        String direction=sep>=0 && close>sep+2 ? raw.substring(sep+2,close).strip() : "";
        int seconds=line.path("duration").asInt(), meters=line.path("distance").asInt();
        if (seconds<=0 || station.isBlank() || dest.isBlank()) return null;
        var path=shape(line.path("polyline").asText());
        boolean schematic=path.size()<2;
        if(schematic){
            path=new ArrayList<>();
            for(var stop:line.path("via_stops")){
                var point=location(stop.path("location"));
                if(point!=null) path.add(point);
            }
        }
        Point pos=location(line.path("departure_stop").path("location"));
        var city=pos==null ? null : Region.find(pos,true);
        if(city!=null && !city.name().equals("南京") && (mode==Mode.BUS || city.name().equals("常州") || city.name().equals("滁州")))
            name=city.name()+"·"+name;
        return new Leg(mode,name,station,dest,direction,seconds,meters,mode==Mode.METRO?180:360,
                line.path("station_start_time").asText(""),line.path("station_end_time").asText(""),anchored(path,
                location(line.path("departure_stop").path("location")),location(line.path("arrival_stop").path("location"))),schematic);
    }

    static List<Point> shape(String raw) {
        List<Point> points = new ArrayList<>();
        for (String pair : raw.split(";")) {
            if (!pair.contains(",")) continue;
            try { points.add(Point.parse(pair)); } catch (IllegalArgumentException ignored) {}
        }
        return List.copyOf(points);
    }
}