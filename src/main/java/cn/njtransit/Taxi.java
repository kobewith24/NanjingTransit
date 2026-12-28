package cn.njtransit;

import java.time.*;
import java.util.*;
import static cn.njtransit.Model.*;

/** Taxis are optional feeders of a ticketed ride. No dispatch or fare quote is involved. */
final class Taxi {
    static final int PICKUP_SECONDS=300;
    static final int MAX_METERS=30_000;
    static final String START="打车到站", END="出站打车";
    static final String BASIS="仅在全程步行上限内无法步行接驳时比较打车。打车按本地道路估算，每次另预留 5 分钟等车。上下车点为示意，请核实可停车位置。预算不含动态加价、过路费和夜间附加费。";

    // Geometry only lives for this query (including backward departure probes).
    // Each boarding is re-timed against its actual ready time by the planner.
    static final class Request {
        private record Key(Point point,int terminal,boolean start,int limit) {}
        final String mode;
        private final Map<Key,Optional<TaxiRoads.Link>> links=new HashMap<>();
        Request(String mode){this.mode=policy(mode);}
        boolean enabled(){return !mode.equals("off");}
        TaxiRoads.Link find(Point point,int terminal,boolean start,int limit,
                            java.util.function.Supplier<TaxiRoads.Link> search) {
            var key=new Key(point,terminal,start,limit);
            return links.computeIfAbsent(key,k->Optional.ofNullable(search.get())).orElse(null);
        }
    }

    static String policy(String input) {
        if (input==null || input.isBlank() || input.equals("false")) return "off";
        if (input.equals("true")) return "both";
        if (!Set.of("off","start","end","both").contains(input))
            throw new IllegalArgumentException("请选择不打车、仅去车站、仅出站后或两端均可。");
        return input;
    }

    static boolean allowed(String policy,boolean start) {
        return "both".equals(policy) || (start ? "start" : "end").equals(policy);
    }

    // Ignore the small access walks when checking adjacency. A city bus or
    // a metro ride by itself cannot turn an end-to-end taxi into a feeder.
    static boolean usesCar(Candidate candidate) {
        for(var leg:candidate.legs())if(leg.mode()==Mode.TAXI)return true;
        return false;
    }

    static int sides(Candidate candidate) {
        int result=0;
        for(var leg:candidate.legs())if(leg.mode()==Mode.TAXI)result|=START.equals(leg.line()) ? 1 : 2;
        return result;
    }

    static int cost(Option option) {
        var fare=option.taxi();
        return fare==null?0:fare.highYuan();
    }

    static boolean valid(Candidate candidate) {
        var rides=candidate.legs().stream().filter(l->l.mode()!=Mode.WALK).toList();
        int ticket=-1;
        for(int i=0;i<rides.size();i++) {
            var leg=rides.get(i);
            if(leg.mode()==Mode.RAIL || Coaches.paid(leg.line())) {
                if(ticket>=0)return false;
                ticket=i;
            }
        }
        if(ticket<0 || rides.size()>9)return false;
        for(int i=0;i<rides.size();i++) {
            var leg=rides.get(i);
            if(leg.mode()!=Mode.TAXI)continue;
            boolean first=i==0 && ticket==1 && START.equals(leg.line());
            boolean last=i==rides.size()-1 && ticket==i-1 && END.equals(leg.line());
            if(!first && !last || leg.meters()<=0 || leg.meters()>MAX_METERS)return false;
        }
        return true;
    }

    // Direct walking replaces BOTH walks to and from this car. Keep all
    // other transfers and the other end's access in the route-wide budget.
    // A missing direct path means none was found within the search limit.
    record Walking(Integer directMeters,int curbMeters) {
        boolean needsCar(int totalWalk,int limit) {
            return totalWalk<=limit && (directMeters==null || totalWalk-curbMeters+directMeters>limit);
        }
    }

    static boolean needed(Candidate path,int totalWalk,int limit) {
        if(totalWalk>limit)return false;
        for(var leg:path.legs()) {
            if(leg.mode()==Mode.TAXI && (leg.walking()==null || !leg.walking().needsCar(totalWalk,limit)))return false;
        }
        return true;
    }

    static int seconds(Leg ride,Instant board) {
        return Forecast.busSeconds(ride.seconds(),board,ride.direction());
    }

    record Estimate(int rides,int meters,int waitSeconds,int rideSeconds,int lowYuan,int highYuan,
                    boolean toStation,boolean fromStation) {}

    static Estimate estimate(List<Step> steps) {
        int rides=0,meters=0,wait=0,drive=0,low=0,high=0;
        boolean start=false,end=false;
        for(var step:steps) {
            if(step.mode()!=Mode.TAXI)continue;
            rides++; meters+=step.meters(); wait+=step.waitSeconds();
            drive+=Math.toIntExact(Duration.between(step.board(),step.end()).toSeconds());
            // A deliberately broad planning range, charged separately for each pickup.
            int extra=Math.max(0,step.meters()-3000);
            low+=10+extra*2/1000;
            high+=12+(extra*35+9999)/10000;
            start|=START.equals(step.line());
            end|=END.equals(step.line());
        }
        return rides==0?null:new Estimate(rides,meters,wait,drive,low,high,start,end);
    }
}
