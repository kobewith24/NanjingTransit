package cn.njtransit;

import java.time.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

record HubTime(String first,String last,int[] times,int waitSeconds,String source) {
    private static final Map<String,Map<String,HubTime>> entries = read();
    static HubTime find(String line,String terminal){
        var directions=entries.get(line);
        return directions==null ? null : directions.get(terminal);
    }
    static HubTime season(String line,String terminal,int month){
        boolean longDay=month>=3 && month<=10, summer=month>=5 && month<=9;
        String note="2026 分季表参考 · ";
        if(line.equals("宣城·118路")){
            boolean extended=terminal.contains("狸桥")?longDay:summer;
            return new HubTime(extended?"0600":"0630",extended?"1800":"1730",new int[0],0,note+"首末班，候车估算");
        }
        if(line.equals("宣城·122路")){
            if(terminal.contains("昝村"))
                return new HubTime(summer?"0620":"0630","1450",
                        new int[]{summer?380:390,560,640,890},0,note+"中途站顺延估算");
            if(longDay)return new HubTime("0600","1800",new int[0],2700,note+"班距约 90 分钟");
            return new HubTime("0700","1650",new int[]{420,510,645,750,1010},0,note+"中途站顺延估算");
        }
        return null;
    }
    private static int minutes(String value){
        int hhmm=Integer.parseInt(value);
        return hhmm/100*60+hhmm%100;
    }
    private static Map<String,Map<String,HubTime>> read(){
        var rows=new HashMap<String,Map<String,HubTime>>();
        try(var in=HubTime.class.getResourceAsStream("/static/hub-times.tsv");
            var reader=new BufferedReader(new InputStreamReader(Objects.requireNonNull(in),StandardCharsets.UTF_8))){
            for(var line:reader.lines().skip(1).toList()){
                String[] f=line.split("\t"), values=f[3].split("[,-]");
                boolean band=f[2].equals("band");
                int wait=band?15*(Integer.parseInt(values[0])+Integer.parseInt(values[1])):0;
                int[] times=f[2].equals("times")?Arrays.stream(values).mapToInt(HubTime::minutes).toArray():new int[0];
                String range=values[0].equals(values[values.length-1])?values[0]:f[3];
                String note=f[4]+" 资料参考 · "+(band?"班距约 "+range+" 分钟":
                        times.length>0?"按首站发车表推算，中途到站为估算":"首末班参考 · 候车估算");
                var entry=new HubTime(band?"":values[0],band?"":values[values.length-1],times,wait,note);
                rows.computeIfAbsent(f[0],k->new HashMap<>()).put(f[1],entry);
            }
        }catch(IOException e){throw new UncheckedIOException(e);}
        return rows;
    }
    BorderBus.Wait next(LocalTime at,String firstAtStop,int fallback){
        if(times.length==0)return new BorderBus.Wait(waitSeconds==0?fallback:waitSeconds,source);
        int offset=firstAtStop.isEmpty()?0:minutes(firstAtStop)-times[0];
        for(int minute:times){
            int delta=(minute+offset)*60-at.toSecondOfDay();
            if(delta>=0)return new BorderBus.Wait(delta,source);
        }
        return new BorderBus.Wait(-1,source);
    }
}
