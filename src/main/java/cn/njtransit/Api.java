package cn.njtransit;

import java.util.Map;
import java.util.concurrent.CompletionException;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
class Api {
    private final TransitService service;
    private final Amap amap;
    private final LocalNetwork network;
    private final CalendarStore calendars;
    private final RailService railService;
    @org.springframework.beans.factory.annotation.Value("${transit.demo:false}") private boolean demo;
    Api(TransitService service,Amap amap,LocalNetwork network,CalendarStore calendars,RailService railService) {
        this.railService=railService;
        this.calendars=calendars; this.service=service; this.amap=amap; this.network=network; }
    @GetMapping("/map/stops")
    java.util.List<LocalNetwork.MapStop> mapStops(@RequestParam double lng,@RequestParam double lat,@RequestParam(defaultValue="1800") int radius) {
        return network.around(lng,lat,radius);
    }

    @GetMapping("/map/names")
    java.util.List<String> suggest(@RequestParam String q) {return network.suggest(q);}

    @GetMapping(value="/map/names",params="details=true")
    java.util.List<PlaceIndex.Suggestion> suggestions(@RequestParam String q) {
        return network.suggestions(q);
    }

    // The archive page checks this public, read-only endpoint only on exit.
    @CrossOrigin(origins={"http://127.0.0.1:8766","http://localhost:8766"})
    @GetMapping("/status")
    Map<String,Object> status() { return Map.of("status","UP","version","v1.5.2","cityRoutingConfigured",!demo && amap.configured(),"city","南京",
            "demo",demo,"rail",railService.status(),"coachDates",calendars.snapshot().dates(),"coachRefreshFailed",calendars.failed()); }

    @GetMapping("/rail/trains")
    ResponseEntity<RailService.Schedule> trains(@RequestParam String origin,@RequestParam String destination,
                                                 @RequestParam(defaultValue="") String date) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.trains(origin.strip(),destination.strip(),date.strip()));
    }

    @GetMapping("/routes")
    ResponseEntity<Model.Result> routes(@RequestParam(defaultValue="明故宫") String origin,
            @RequestParam(defaultValue="总统府") String destination,@RequestParam(defaultValue="live") String mode,
            @RequestParam(defaultValue="") String departure,@RequestParam(defaultValue="5000") int maxWalk,
            @RequestParam(defaultValue="fast") String preference,@RequestParam(defaultValue="auto") String rail,
            @RequestParam(defaultValue="") String arriveBy,@RequestParam(required=false) Integer maxTransfers,
            @RequestParam(defaultValue="off") String taxi) {
        java.time.Instant deadline;
        try {
            deadline = arriveBy.isBlank() ? null : java.time.LocalDateTime.parse(arriveBy).atZone(Planner.ZONE).toInstant();
        } catch (java.time.DateTimeException invalid) {
            throw new IllegalArgumentException("最晚到达时间应为北京时间，例如 2026-12-14T18:15");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.plan(origin.strip(),destination.strip(),mode,departure,maxWalk,preference,rail,
                        new Planner.Limits(deadline, maxTransfers),taxi));
    }

    @ExceptionHandler(SearchBusy.class)
    ResponseEntity<Map<String,String>> busy(SearchBusy e) {
        return ResponseEntity.status(503).header("Retry-After","1").body(Map.of("message",e.getMessage()));
    }

    @ExceptionHandler({IllegalArgumentException.class,MissingKey.class,ProviderError.class,CompletionException.class})
    ResponseEntity<Map<String,String>> error(RuntimeException e) {
        Throwable cause=e;
        while (cause instanceof CompletionException && cause.getCause()!=null) cause=cause.getCause();
        int status=cause instanceof IllegalArgumentException ? 400 : cause instanceof MissingKey ? 503 : 502;
        String message=cause instanceof IllegalArgumentException || cause instanceof MissingKey || cause instanceof ProviderError
                ? cause.getMessage() : "路线数据暂不可用";
        return ResponseEntity.status(status).body(Map.of("message",message));
    }
}