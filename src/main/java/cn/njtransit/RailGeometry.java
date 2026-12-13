package cn.njtransit;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.util.*;
import java.util.zip.GZIPInputStream;
import static cn.njtransit.Model.Point;

/** Schematic OSM alignment for display only. Never use distance to infer train times. */
record RailGeometry(List<Point> points,int meters,boolean alongTrack) {
    private static final Map<String,RailGeometry> PATHS=read();

    static RailGeometry between(RailStation a,RailStation b) {
        var result=PATHS.get(a.code()+"-"+b.code());
        return result!=null?result:make(List.of(a.point(),b.point()),false);
    }

    private static RailGeometry make(List<Point> path,boolean alongTrack) {
        double length=0;
        for(int i=1;i<path.size();i++)length+=FootGraph.distance(path.get(i-1),path.get(i));
        return new RailGeometry(List.copyOf(path),(int)Math.round(length),alongTrack);
    }

    private static Map<String,RailGeometry> read() {
        Map<String,RailGeometry> paths=new HashMap<>();
        try(var in=new GZIPInputStream(Objects.requireNonNull(
                RailGeometry.class.getResourceAsStream("/network/rail-paths.json.gz")))) {
            new ObjectMapper().readTree(in).properties().forEach(e->{
                var ids=e.getKey().split("-");
                var a=RailStation.ALL.get(ids[0]);
                var b=RailStation.ALL.get(ids[1]);
                var path=new ArrayList<Point>();
                for(var pair:e.getValue())path.add(new Point(pair.get(0).asDouble(),pair.get(1).asDouble()));
                if(path.size()<2 || FootGraph.distance(path.getFirst(),a.point())>1
                        || FootGraph.distance(path.getLast(),b.point())>1)
                    throw new IllegalStateException("Invalid railway alignment: "+e.getKey());
                path.set(0,a.point());
                path.set(path.size()-1,b.point());
                paths.put(e.getKey(),make(path,true));
                paths.put(b.code()+"-"+a.code(),make(path.reversed(),true));
            });
        } catch(IOException ex) {throw new UncheckedIOException(ex);}
        return Map.copyOf(paths);
    }
}
