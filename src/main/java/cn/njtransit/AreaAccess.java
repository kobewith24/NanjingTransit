package cn.njtransit;

import static cn.njtransit.Model.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.geom.Path2D;
import java.io.IOException;
import java.util.*;
import java.util.zip.GZIPInputStream;

/** Bounded endpoint estimates where the pedestrian graph omits the interior of a mapped site. */
final class AreaAccess {
    private record Anchor(Point point,String name) {}
    private record Area(Path2D outline,List<Anchor> anchors) {}
    private final Map<Long,List<Area>> cells=new HashMap<>();

    private static long cell(int x,int y){return ((long)x<<32)|y;}

    AreaAccess() throws IOException {
        try(var in=new GZIPInputStream(Objects.requireNonNull(
                getClass().getResourceAsStream("/network/areas.json.gz")))){
            for(var row:new ObjectMapper().readTree(in)){
                var boundary=new Path2D.Double();
                for(var pair:row.get(1)){
                    double x=pair.get(0).asDouble(), y=pair.get(1).asDouble();
                    if(boundary.getCurrentPoint()==null)boundary.moveTo(x,y);
                    else boundary.lineTo(x,y);
                }
                boundary.closePath();
                var anchors=new ArrayList<Anchor>();
                for(var point:row.get(2))
                    anchors.add(new Anchor(new Point(point.get(1).asDouble(),point.get(2).asDouble()),point.get(0).asText()));
                var area=new Area(boundary,List.copyOf(anchors));
                var bounds=boundary.getBounds2D();
                for(int x=(int)(bounds.getMinX()*100);x<=bounds.getMaxX()*100;x++)
                    for(int y=(int)(bounds.getMinY()*100);y<=bounds.getMaxY()*100;y++)
                        cells.computeIfAbsent(cell(x,y),k->new ArrayList<>()).add(area);
            }
        }
    }

    List<Portal> options(Point endpoint,boolean leaving){
        long index=cell((int)(endpoint.lng()*100),(int)(endpoint.lat()*100));
        var result=new ArrayList<Portal>();
        for(var area:cells.getOrDefault(index,List.of())){
            if(!area.outline.contains(endpoint.lng(),endpoint.lat()))continue;
            for(var anchor:area.anchors){
                double distance=FootGraph.distance(endpoint,anchor.point);
                if(distance>550 || distance<1)continue;
                result.add(new Portal(anchor.point,anchor.name,leaving?"接入路网":"离开路网",
                        (int)Math.ceil(distance*1.25)));
            }
        }
        return result;
    }
}
