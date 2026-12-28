package cn.njtransit;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.time.*;
import java.util.*;

/** One read-only network shared by normal planning and the explicitly labelled archive demo. */
final class PhoneEngine implements AutoCloseable {
    private final ObjectMapper json=Compat.mapper();
    private final LocalNetwork network;
    private final History history;
    private final History archiveHistory;
    private final TransitService normal,demo;
    private final RailService trains,archiveTrains;

    PhoneEngine(File privateDir, boolean online) throws IOException {
        network=new LocalNetwork();
        var remote=new Remote(json,online);
        var today=Clock.systemUTC();
        var replay=Clock.fixed(Instant.parse("2026-12-07T00:00:00Z"),Planner.ZONE);
        history=new History(new PhoneObservations(json,new File(privateDir,"observations.jsonl")),today);
        archiveHistory=new History(new PhoneObservations(json,null),replay);
        trains=new RailService(remote,online,false,30,5);
        archiveTrains=new RailService(remote,false,true,30,5);
        normal=new TransitService(network,history,today,false,trains,new Feeds(remote));
        demo=new TransitService(network,archiveHistory,replay,true,archiveTrains,new Feeds(new Remote(json,false)));
    }

    byte[] request(String path,Map<String,String> args,boolean replay) throws IOException {
        var service=replay?demo:normal;
        String from=args.getOrDefault("origin","明故宫").trim();
        String to=args.getOrDefault("destination","总统府").trim();
        Object result=switch(path) {
            case "/api/status" -> Compat.map("status","UP","city","南京","demo",replay,
                    "cityRoutingConfigured",false,"coachDates",Coaches.calendar.dates(),
                    "coachRefreshFailed",false,"rail",(replay?archiveTrains:trains).status());
            case "/api/map/config" -> Compat.map("jsKey","");
            case "/api/map/names" -> "true".equals(args.get("details"))
                    ?network.suggestions(args.getOrDefault("q","")):network.suggest(args.getOrDefault("q",""));
            case "/api/map/stops" -> network.around(Double.parseDouble(args.getOrDefault("lng","NaN")),
                    Double.parseDouble(args.getOrDefault("lat","NaN")),Integer.parseInt(args.getOrDefault("radius","1800")));
            case "/api/rail/trains" -> service.trains(from,to,args.getOrDefault("date",""));
            case "/api/routes" -> service.plan(from,to,args.getOrDefault("mode","live"),
                    args.getOrDefault("departure",""),Integer.parseInt(args.getOrDefault("maxWalk","5000")),
                    args.getOrDefault("preference","fast"),args.getOrDefault("rail","auto"),
                    Planner.Limits.NONE,args.getOrDefault("taxi","off"));
            default -> throw new IllegalArgumentException("没有这个接口");
        };
        return json.writeValueAsBytes(result);
    }
    public void close() {
        normal.close();
        demo.close();
        history.close();
        archiveHistory.close();
    }
}
