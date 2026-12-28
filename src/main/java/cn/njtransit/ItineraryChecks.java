package cn.njtransit;

import java.time.*;
import java.util.*;
import static cn.njtransit.TravelPlan.*;

/** Half-open time intervals. Adjacent activities can still conflict through transfer time. */
final class ItineraryChecks {
    private ItineraryChecks() {}
    record Block(LocalDateTime start,LocalDateTime end,String name,Integer index) {
        boolean meets(Block other) {return start.isBefore(other.end) && other.start.isBefore(end);}
    }

    private static List<Block> blocks(TravelPlan plan,int entry,int exit) {
        var out=new ArrayList<Block>();
        var t=plan.ticket();
        if(t!=null && t.departure()!=null && t.arrival()!=null)
            out.add(new Block(t.leaves().minusMinutes(entry),t.arrival().plusMinutes(exit),t.number(),null));
        for(int i=0;i<plan.visits().size();i++){
            var v=plan.visits().get(i);
            out.add(new Block(v.deadline(),v.duration()==0?v.at().plusSeconds(1):v.end(),v.name(),i));
        }
        return out;
    }

    static List<Issue> conflicts(TravelPlan plan,String editing,List<Saved> saved,int entry,int exit) {
        var out=new ArrayList<Issue>();
        var windows=blocks(plan,entry,exit);
        for(int i=0;i<windows.size();i++) {
            var a=windows.get(i);
            for(int j=0;j<i;j++) {
                var b=windows.get(j);
                if(a.meets(b))out.add(error("OVERLAP",b.name+"和"+a.name+"的必要时间重叠。",a.index,null));
                else if(a.start.isBefore(b.end))
                    out.add(error("ORDER","请按先乘车、后赴约的时间顺序安排行程，检查「"+a.name+"」。",a.index,null));
            }
        }
        for(var item:saved) {
            if(item.id().equals(editing) || item.plan().equals(plan))continue;
            if(plan.ticket()!=null && item.plan().ticket()!=null
                    && plan.ticket().identity().equals(item.plan().ticket().identity())) {
                out.add(error("DUPLICATE_TICKET","该车票已在「"+item.plan().title()+"」中，请打开原行程更新。",null,null));
                continue;
            }
            var past=blocks(item.plan(),entry,exit);
            for(Block a:windows) {
                var other=past.stream().filter(a::meets).findFirst();
                if(other.isPresent()) {
                    out.add(error("OTHER_TRIP",a.name+"与已保存的「"+item.plan().title()+" · "+other.get().name+"」时间重叠。",a.index,null));
                    break;
                }
            }
        }
        return out;
    }

    static Issue error(String code,String message,Integer index,Long seconds) {
        return new Issue(code,"conflict",message,index,seconds);
    }
    static Issue warning(String code,String message,Integer index,Long seconds) {
        return new Issue(code,"warning",message,index,seconds);
    }
    static String duration(long raw) {
        long s=Math.abs(raw);
        String hours=s>=3600?s/3600+" 小时 ":"";
        String mins=s%3600>=60?s%3600/60+" 分 ":"";
        return (hours+mins+(s%60>0 || s==0?s%60+" 秒":"")).strip();
    }
    static void arrive(List<Issue> issues,Visit visit,int index,LocalDateTime arrival) {
        long late=Duration.between(visit.deadline(),arrival).getSeconds();
        if(late>0)issues.add(error("LATE",visit.name()+"预计比最晚到场时间晚 "+duration(late)+"。",index,late));
        else if(late>-300)issues.add(warning("TIGHT_VISIT",visit.name()+"到场余量只有 "+duration(late)+"。",index,-late));
    }
}
