package cn.njtransit;

import com.fasterxml.jackson.databind.*;
import java.awt.geom.Path2D;
import java.io.*;
import java.util.*;
import static cn.njtransit.Model.*;

final class Region {
    record City(String name,String code,Path2D wgs,Path2D gcj) {}
    static final List<City> cities=load();
    private static List<City> load(){
        try(var stream=Region.class.getResourceAsStream("/static/region.json")){
            var list=new ArrayList<City>();
            for(var c:new ObjectMapper().readTree(stream))
                list.add(new City(c.path("name").asText(),c.path("code").asText(),path(c.path("wgs")),path(c.path("gcj"))));
            return List.copyOf(list);
        } catch(IOException e){throw new UncheckedIOException(e);}
    }
    private static Path2D path(JsonNode rings){
        var path=new Path2D.Double(Path2D.WIND_EVEN_ODD);
        for(var ring:rings){
            boolean first=true;
            for(var p:ring){
                double x=p.get(0).asDouble(),y=p.get(1).asDouble();
                if(first)path.moveTo(x,y);else path.lineTo(x,y);
                first=false;
            }
            path.closePath();
        }
        return path;
    }
    static City find(Point p,boolean amap){
        for(var c:cities)
            if((amap?c.gcj:c.wgs).contains(p.lng(),p.lat()))return c;
        // Allow for simplified boundaries and small discrepancies between provincial outlines.
        for(var c:cities)
            if((amap?c.gcj:c.wgs).intersects(p.lng()-.004,p.lat()-.004,.008,.008))return c;
        return null;
    }
    static City require(Point p,boolean amap){
        var c=find(p,amap);
        if(c==null) throw new IllegalArgumentException("请选择南京、扬州、镇江、常州、滁州、马鞍山或宣城境内的位置");
        return c;
    }
    static City operator(String name){
        int i=name.indexOf('·');
        if(i>0)for(var c:cities)if(name.substring(0,i).equals(c.name))return c;
        return cities.getFirst();
    }
    static String bare(String s){
        var c=operator(s);
        return s.startsWith(c.name+"·")?s.substring(c.name.length()+1):s;
    }
}