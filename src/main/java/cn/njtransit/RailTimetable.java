package cn.njtransit;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;
import static cn.njtransit.Planner.ZONE;

/** Immutable directional journeys for a single boarding date. */
record RailTimetable(List<Link> links) {
    static final RailTimetable EMPTY=new RailTimetable(List.of());
    static final String SOURCE="https://kyfw.12306.cn/otn/view/queryPublicIndex.html";
    static final String TICKETS="https://www.12306.cn/index/";
    static final LocalDate RENUMBERING=LocalDate.of(2026,12,28);
    private static final Pattern CODE=Pattern.compile("[GDCTK][0-9]{1,5}");
    private static final Pattern TIME=Pattern.compile("(?:[01][0-9]|2[0-3]):[0-5][0-9]");
    record Key(LocalDate day,String fromCity,String toCity) {}
    record Pair(RailStation from,RailStation to) {}
    record Run(String number,String type,Instant departure,Instant arrival) {
        String label(){ return type+" "+number; }
    }

    record Link(Pair pair,List<Run> runs,LocalDate day,LocalDate captured,boolean online,
                int entrySeconds,int exitSeconds,List<Run> byArrival) {
        Link(Pair pair,List<Run> runs,LocalDate day,LocalDate captured,boolean online,int entry,int exit) {
            this(pair,runs.stream().distinct().sorted(Comparator.comparing(Run::departure)
                            .thenComparing(Run::arrival).thenComparing(Run::number)).toList(),
                    day,captured,online,entry,exit,
                    runs.stream().distinct().sorted(Comparator.comparing(Run::arrival)
                            .thenComparing(Run::departure).thenComparing(Run::number)).toList());
        }
        // Departure order serves the station board. Arrival order handles faster later trains.
        Run best(Instant ready) { return select(ready,0); }

        Run select(Instant ready,int choice) {
            if(!ready.atZone(ZONE).toLocalDate().equals(day))return null;
            var cutoff=ready.plusSeconds(entrySeconds);
            for(var r:byArrival)
                if(!r.departure.isBefore(cutoff) && choice--==0)return r;
            return null;
        }

        Run following(Run run) {
            for(var r:runs)if(r.departure.isAfter(run.departure))return r;
            return null;
        }
        String basis() {
            if(!online && captured==null)return "用户确认的票面时刻 · 未获得同日班表核验";
            return "铁路12306 · "+day+" 乘车日 · "+(online?"在线时刻（缓存最多 5 分钟）":"归档时刻（"+captured+" 查询）");
        }
    }

    static String type(String number,LocalDate date) {
        if(!CODE.matcher(number).matches())return null;
        return switch(number.charAt(0)) {
            case 'G' -> "高铁";
            case 'D' -> "动车";
            case 'C' -> "城际";
            case 'T','K' -> date.isBefore(RENUMBERING)?null:"动车组";
            default -> null;
        };
    }

    static Run parseRun(LocalDate date,String number,String leaves,String arrives,String overnight) {
        var type=type(number,date);
        if(type==null || !TIME.matcher(leaves).matches() || !TIME.matcher(arrives).matches()
                || !("0".equals(overnight) || "1".equals(overnight)))return null;
        var start=date.atTime(LocalTime.parse(leaves)).atZone(ZONE).toInstant();
        var finish=date.plusDays(Integer.parseInt(overnight)).atTime(LocalTime.parse(arrives)).atZone(ZONE).toInstant();
        if(!finish.isAfter(start) || finish.isAfter(start.plus(Duration.ofHours(12)))) return null;
        return new Run(number,type,start,finish);
    }

    private static RailTimetable group(Key key,Map<Pair,List<Run>> trips,LocalDate captured,
                                       boolean online,int entry,int exit) {
        var links=trips.entrySet().stream()
                .map(e->new Link(e.getKey(),e.getValue(),key.day,captured,online,entry,exit))
                .sorted(Comparator.comparing((Link l)->l.pair.from.code()).thenComparing(l->l.pair.to.code()))
                .toList();
        return new RailTimetable(links);
    }

    static RailTimetable parsePublic(JsonNode json,Key key,LocalDate captured,int entry,int exit) {
        if(!json.path("status").asBoolean(false) || !json.path("data").isArray())
            throw new ProviderError("铁路时刻查询未返回有效数据");
        Map<Pair,List<Run>> groups=new LinkedHashMap<>();
        int recognized=0;
        for(var item:json.path("data")) {
            JsonNode train=item.path("queryLeftNewDTO");
            String number=train.path("station_train_code").asText("");
            if(number.isBlank())continue;
            if(item.path("buttonTextInfo").asText().contains("停运")) { recognized++; continue; }
            if(type(number,key.day)==null) { recognized++; continue; }
            // The train's ultimate origin and terminus are often outside the requested corridor.
            var from=RailStation.ALL.get(train.path("from_station_telecode").asText());
            var to=RailStation.ALL.get(train.path("to_station_telecode").asText());
            if(from==null || to==null || !from.city().equals(key.fromCity) || !to.city().equals(key.toCity)
                    || !from.name().equals(train.path("from_station_name").asText())
                    || !to.name().equals(train.path("to_station_name").asText()))continue;
            var run=parseRun(key.day,number,train.path("start_time").asText(),train.path("arrive_time").asText(),
                    train.path("day_difference").asText());
            if(run==null)continue;
            recognized++;
            groups.computeIfAbsent(new Pair(from,to),p->new ArrayList<>()).add(run);
        }
        if(recognized==0 && !json.path("data").isEmpty())throw new ProviderError("未识别铁路区间");
        return group(key,groups,captured,true,entry,exit);
    }

    static Map<Key,RailTimetable> archive(int entry,int exit) {
        Map<Key,Map<Pair,List<Run>>> byDay=new HashMap<>();
        Map<Key,LocalDate> captured=new HashMap<>();
        try(var in=RailTimetable.class.getResourceAsStream("/static/rail-calendar.tsv");
            var reader=new BufferedReader(new InputStreamReader(Objects.requireNonNull(in),StandardCharsets.UTF_8))) {
            reader.readLine();
            for(String row;(row=reader.readLine())!=null;) {
                String[] f=row.split("\t",-1);
                var a=RailStation.ALL.get(f[1]);
                var b=RailStation.ALL.get(f[2]);
                if(a==null || b==null || a.city().equals(b.city()))throw new IOException("Unknown rail segment: "+row);
                var key=new Key(LocalDate.parse(f[0]),a.city(),b.city());
                var run=parseRun(key.day,f[3],f[4],f[5],f[6]);
                var capture=LocalDate.parse(f[7]);
                if(run==null || !captured.computeIfAbsent(key,k->capture).equals(capture))
                    throw new IOException("Invalid railway snapshot: "+row);
                byDay.computeIfAbsent(key,k->new HashMap<>()).computeIfAbsent(new Pair(a,b),p->new ArrayList<>()).add(run);
            }
        } catch(IOException ex) { throw new UncheckedIOException(ex); }
        Map<Key,RailTimetable> result=new HashMap<>();
        byDay.forEach((key,rows)->result.put(key,group(key,rows,captured.get(key),false,entry,exit)));
        return Map.copyOf(result);
    }
}
