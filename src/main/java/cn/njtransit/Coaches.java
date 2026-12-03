package cn.njtransit;

import java.time.*;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;

final class Coaches {
    record Service(String line,String start,String end,int minutes,int meters,List<String> times,
                   List<String> fares,String day,List<double[]> path,String source) {
        BorderBus.Wait next(Instant ready){
            var time=ready.atZone(Planner.ZONE).toLocalTime();
            for(int i=0;i<times.size();i++){
                int seconds=LocalTime.parse(times.get(i)).toSecondOfDay()-time.toSecondOfDay();
                if(seconds>=600+(time.getNano()==0?0:1))
                    return new BorderBus.Wait(seconds,(fares.get(i).isEmpty()?"机场班车 · "+day+" 公开表，票价及乘车资格待核实":"城际客运 ¥"+fares.get(i)+" 起 · "+day+" 售票页参考")+
                            " · 需购票，开行及余票待确认 · 至少 10 分钟进站");
            }
            return new BorderBus.Wait(-1,"无可赶上的参考班次");
        }
    }
    static final Map<String,Service> routes=read();
    static boolean paid(String name){return routes.containsKey(name);}
    private static Map<String,Service> read(){
        try(var in=Objects.requireNonNull(Coaches.class.getResourceAsStream("/network/coaches.json"))){
            var routes=new LinkedHashMap<String,Service>();
            for(var row:new ObjectMapper().readValue(in,Service[].class)) routes.put(row.line(),row);
            return Collections.unmodifiableMap(routes);
        }catch(IOException e){throw new UncheckedIOException(e);}
    }
}
