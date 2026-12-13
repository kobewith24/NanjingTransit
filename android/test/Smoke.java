package cn.njtransit;

import com.fasterxml.jackson.databind.*;
import java.nio.file.*;
import java.util.*;

/** Runs on the desktop JVM with the same converted sources and mobile data, no web service. */
public class Smoke {
    private static void check(boolean yes,String message) {
        if(!yes)throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        Path work=Path.of("android/build/verify",MobileVersion.DATA_VERSION).toAbsolutePath();
        Files.createDirectories(work);
        var json=new ObjectMapper();
        PhoneData.install(p->Files.newInputStream(p.startsWith("pack/")?Path.of("android/build",p):Path.of("src/main/resources",p)),work.toFile());
        long start=System.nanoTime();
        try(var app=new PhoneEngine(work.toFile(),false)) {
            System.out.printf("Cold start %.1f s%n",(System.nanoTime()-start)/1e9);
            var api=json.readTree(app.request("/api/rail/trains",Map.of("origin","扬州","destination","南京","date","2026-12-14"),true));
            check(api.path("trains").size()==45 && api.path("source").asText().equals("archive"),api.toString().substring(0,90));
            var tests=List.of(
                new String[]{"扬州市图书馆","总统府","15:44","auto","8278","C3868"},
                new String[]{"扬州市图书馆","总统府","15:44","off","10234","扬州西—南京南"},
                new String[]{"南京南站","常州北站","08:30","auto","5820","G7431"},
                new String[]{"明故宫","总统府","08:00","auto","718",""},
                new String[]{"南京南站","仙林中心","08:30","auto","2467",""},
                new String[]{"常州站","南京站","22:36","only","7200","D182"});
            for(var t:tests){
                long at=System.nanoTime();
                var data=json.readTree(app.request("/api/routes",Map.of("origin",t[0],"destination",t[1],
                        "departure","2026-12-14T"+t[2],"mode","forecast","rail",t[3]),true));
                var best=data.at("/routes/0");
                System.out.printf("%s - %s %s %ds (%.2fs)%n",t[0],t[1],t[3],best.path("seconds").asInt(),(System.nanoTime()-at)/1e9);
                if(best.path("seconds").asInt()!=Integer.parseInt(t[4]))for(var step:best.path("steps"))System.out.println(step.get("line")+" "+step.get("from")+"->"+step.get("to"));
                check(best.path("seconds").asInt()==Integer.parseInt(t[4]) && best.toString().contains(t[5]),Arrays.toString(t));
                check(data.has("decision") && data.has("dayLabel") && best.has("overnightWaitSeconds"),"Missing UI fields");
                check(best.at("/steps/0/shape").size()>=2,"Missing geometry");
                if(t[3].equals("off"))check(!data.toString().contains("RAIL"),"Rail excluded");
            }
            var names=json.readTree(app.request("/api/map/names",Map.of("q","扬州·人民医院","details","true"),false));
            check(names.size()>=3&&names.get(0).path("id").asText().startsWith("stop:"),"Ambiguous stops");
            System.gc();
            var vm=Runtime.getRuntime();
            System.out.printf("Heap after queries %.2f MiB%n",(vm.totalMemory()-vm.freeMemory())/1048576.0);
        }
    }
}
