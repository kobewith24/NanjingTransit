package cn.njtransit;

import java.time.*;

/** Estimates for infrequent border links. A negative wait means no remaining service. */
final class BorderBus {
    record Wait(int seconds,String note){}
    static Wait estimate(String line,String direction,Instant ready,int fallback){
        return estimate(line,direction,ready,fallback,"");
    }
    private static final Wait DEFAULT_BUS_WAIT=new Wait(360,"候车估算");
    private static final int[] WEST={380,400,420,440,465,500,540,580,620,660,690,720,750,770,790,820,850,880,910,940,980,1020,1060,1100}, EAST={390,430,470,500,530,560,580,600,630,660,690,730,770,810,840,870,900,920,940,970,1000,1030,1060,1100};
    static Wait estimate(String line,String direction,Instant ready,int fallback,String first){
        return estimate(line,direction,ready,fallback,first,HubTime.on(line,direction,ready.atZone(Planner.ZONE).toLocalDate()));
    }
    static Wait estimate(String line,String direction,Instant ready,int fallback,String first,HubTime hub){
        if(Coaches.paid(line)) return Coaches.routes.get(line).next(ready);
        if(hub==null && !line.equals("镇江·606路") && !line.equals("宣城·狸高毗邻1路")
                && !line.equals("扬州·仪征99路") && !line.equals("扬州·1路")) {
            if(line.equals("D13路"))return new Wait(990,"参考班距约 33 分钟");
            if(line.equals("滁州·来安N06路"))return new Wait(900,"按约 30 分钟班距估算");
            return fallback==360?DEFAULT_BUS_WAIT:new Wait(fallback,"候车估算");
        }
        var local=ready.atZone(Planner.ZONE);
        if(hub!=null)return hub.next(local.toLocalTime(),first,fallback);
        int minute=local.getHour()*60+local.getMinute();
        if(line.equals("镇江·606路")){
            var times=direction.contains("经天路")?WEST:EAST;
            int hhmm=first.isEmpty()?0:Integer.parseInt(first);
            int offset=hhmm==0?0:hhmm/100*60+hhmm%100-times[0];
            for(int t:times){
                int seconds=(t+offset)*60-local.toLocalTime().toSecondOfDay();
                if(seconds>=0)return new Wait(seconds,"2026 年 8 月公开发车表参考 · 中途站时刻按车程推算");
            }
            return new Wait(-1,"超出班次");
        }
        if(line.equals("宣城·狸高毗邻1路")){
            int[] departures=direction.contains("高淳") ? new int[]{390,450,540,600,690,750,840,960}
                    : new int[]{450,510,600,660,750,870,930,1020};
            for(int departure:departures){
                int seconds=departure*60-local.toLocalTime().toSecondOfDay();
                if(seconds>=0 && seconds<=3*3600)
                    return new Wait(seconds,"2026 年公开发车表推算 · 仅首末站 · 请核实当日班次");
            }
            return new Wait(-1,"超出班次");
        }
        if(line.equals("扬州·仪征99路")){
            int peak=direction.contains("枢纽")?450:390;
            int band=minute>=peak && minute<peak+60 ? 20:30;
            return new Wait(30*band,"仪征 99 路参考班距 "+band+" 分钟 · 雄州端沿用历史站位");
        }
        if(line.equals("扬州·1路") && minute<17*60+30)
            return new Wait(300,"白天参考班距约 10 分钟");
        return new Wait(fallback,"候车估算");
    }
}
