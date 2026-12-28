package cn.njtransit;

import com.github.benmanes.caffeine.cache.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.time.*;
import java.util.*;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;
import static cn.njtransit.TravelPlan.*;

/** The browser may edit a draft, but only a server-checked snapshot can be committed. */
@RestController
@RequestMapping("/api/itineraries")
final class ItineraryApi {
    private final ItineraryStore store;
    private final TicketResolver resolver;
    private final LocalTripInterpreter model;
    private final DocumentImport documents;
    private final LocalImageReader images;
    private final ItineraryPlanner planner;

    record Preview(String previewId,Analysis analysis) {}
    record Confirm(String previewId,Long revision,boolean acceptConflict) {}
    private record Pending(String scope,String id,Long revision,TravelPlan plan,boolean conflict,List<Issue> external) {}
    private final Cache<String,Pending> pending=Caffeine.newBuilder().maximumSize(256)
            .expireAfterWrite(Duration.ofMinutes(15)).build();

    ItineraryApi(ItineraryStore store,TicketResolver resolver,LocalTripInterpreter model,
                 DocumentImport documents,LocalImageReader images,ItineraryPlanner planner) {
        this.store=store;this.resolver=resolver;this.model=model;
        this.documents=documents;this.images=images;this.planner=planner;
    }

    @ModelAttribute void noStore(HttpServletResponse response){
        response.setHeader("Cache-Control","no-store");
    }

    private String scope(String key,boolean archive) {
        String space=ItineraryStore.workspace(key);
        return resolver.replay(archive)?ItineraryStore.digest(space+"/replay"):space;
    }

    @GetMapping("/config")
    Map<String,Object> config() {
        return Map.of("ai",model.enabled(),"ocr",images.available(),"storage",store.engine(),
              "demo",resolver.replay(false),"entry",resolver.entry(),"exit",resolver.exit(),
              "exampleDay",EXAMPLE_DAY,"today",LocalDateTime.ofInstant(resolver.asOf(false),Planner.ZONE).toLocalDate(),
              "stations",RailStation.ALL.values().stream().map(RailStation::label).sorted().toList());
    }

    @PostMapping(value="/image",consumes={"image/jpeg","image/png"})
    Map<String,String> image(HttpServletRequest request)throws IOException {
        if(request.getContentLengthLong()>LocalImageReader.MAX_BYTES)
            throw new IllegalArgumentException("截图最大 6 MB，请先裁剪。");
        return Map.of("text",images.recognize(request.getInputStream()));
    }

    @PostMapping(value="/import",consumes=MediaType.APPLICATION_JSON_VALUE)
    DocumentImport.Draft parse(@RequestBody DocumentImport.Request request) {
        return documents.read(request);
    }

    @PostMapping(value="/preview",consumes=MediaType.APPLICATION_JSON_VALUE)
    Preview preview(@RequestHeader(name="X-Itinerary-Key",defaultValue="") String key,
                    @RequestBody AnalysisRequest input) {
        String space=scope(key,input.archive());
        List<Saved> others=store.list(space);
        if(input.id()!=null && others.stream().noneMatch(s->s.id().equals(input.id())))
            throw new ItineraryStore.Missing();
        var result=planner.analyze(input,others);
        if(input.trial() || result.status().equals("unverified") || result.delayMinutes()!=0
                || result.issues().stream().anyMatch(i->i.code().equals("DUPLICATE_TICKET")))
            return new Preview(null,result);
        String token=UUID.randomUUID().toString();
        var external=result.issues().stream().filter(issue->issue.code().equals("OTHER_TRIP")).toList();
        Long revision=others.stream().filter(s->s.id().equals(input.id())).map(Saved::revision).findFirst().orElse(null);
        pending.put(token,new Pending(space,input.id(),revision,result.plan(),result.status().equals("conflict"),external));
        return new Preview(token,result);
    }

    @PostMapping(value="/confirm",consumes=MediaType.APPLICATION_JSON_VALUE)
    Saved confirm(@RequestHeader(name="X-Itinerary-Key",defaultValue="") String key,
                  @RequestBody Confirm request) {
        var p=request.previewId()==null?null:pending.getIfPresent(request.previewId());
        if(p==null || !p.scope.equals(scope(key,false)) && !p.scope.equals(scope(key,true)))
            throw new ItineraryStore.Stale("核对结果已失效，请重新规划。");
        if(!Objects.equals(p.revision,request.revision()))throw new ItineraryStore.Stale("行程已更新，请重新打开最新版本。");
        if(p.conflict && !request.acceptConflict())
            throw new IllegalArgumentException("行程存在冲突，请先调整，或明确选择仍然保存。");
        synchronized(store) {
            var saved=store.list(p.scope);
            var external=ItineraryChecks.conflicts(p.plan,p.id,saved,resolver.entry(),resolver.exit()).stream()
                    .filter(issue->issue.code().equals("OTHER_TRIP")).toList();
            if(!external.equals(p.external))throw new ItineraryStore.Stale("其它行程已发生变化，请重新检查时间冲突。");
            return store.save(p.scope,p.id,request.revision(),p.plan);
        }
    }

    @GetMapping
    List<Saved> list(@RequestHeader(name="X-Itinerary-Key",defaultValue="") String key,
                     @RequestParam(defaultValue="false") boolean archive) {
        return store.list(scope(key,archive));
    }

    @GetMapping("/{id}/history")
    List<Saved> history(@RequestHeader(name="X-Itinerary-Key",defaultValue="") String key,
                        @PathVariable String id,@RequestParam(defaultValue="false") boolean archive) {
        return store.history(scope(key,archive),id);
    }

    @DeleteMapping("/{id}")
    ResponseEntity<Void> delete(@RequestHeader(name="X-Itinerary-Key",defaultValue="") String key,
                                @PathVariable String id,@RequestParam long revision,
                                @RequestParam(defaultValue="false") boolean archive) {
        String space=scope(key,archive);
        synchronized(store) {
            store.delete(space,id,revision);
            pending.asMap().entrySet().removeIf(entry->space.equals(entry.getValue().scope));
        }
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String,String>> input(IllegalArgumentException error) {
        return error(400,Objects.toString(error.getMessage(),"请检查输入字段。"));
    }
    @ExceptionHandler({HttpMessageNotReadableException.class,DateTimeException.class,ArithmeticException.class})
    ResponseEntity<Map<String,String>> format() {return error(400,"请检查日期、时刻或分钟数的格式。");}
    @ExceptionHandler(ItineraryStore.Missing.class)
    ResponseEntity<Map<String,String>> missing(){return error(404,"没有找到该行程，请刷新列表。");}
    @ExceptionHandler(ItineraryStore.Stale.class)
    ResponseEntity<Map<String,String>> stale(ItineraryStore.Stale e){return error(409,e.getMessage());}
    @ExceptionHandler(ItineraryStore.Unavailable.class)
    ResponseEntity<Map<String,String>> unavailable(ItineraryStore.Unavailable e){return error(503,e.getMessage());}
    @ExceptionHandler(SearchBusy.class)
    ResponseEntity<Map<String,String>> busy(){return error(429,"正在处理其它请求，请稍后重试。");}
    @ExceptionHandler({IOException.class,ProviderError.class,MissingKey.class})
    ResponseEntity<Map<String,String>> external(){return error(503,"当前服务暂不可用，请稍后重试或直接粘贴文字。");}

    private static ResponseEntity<Map<String,String>> error(int code,String message) {
        return ResponseEntity.status(code).cacheControl(CacheControl.noStore()).body(Map.of("message",message));
    }
}
