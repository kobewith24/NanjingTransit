package cn.njtransit;

import java.time.*;
import com.github.benmanes.caffeine.cache.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import static cn.njtransit.Planner.ZONE;
import static cn.njtransit.RailTimetable.*;

/** Only a city pair and boarding date leave the application. Never query tickets per candidate. */
@Component
final class RailService {
    private static final String ENDPOINT="https://kyfw.12306.cn/otn/leftTicketPrice/queryAllPublicPrice";
    private final Remote remote;
    private final boolean online;
    private final int entry,exit;
    private final Map<Key,RailTimetable> archived;

    RailService(Remote remote, @Value("${transit.rail-online:true}") boolean online,
                @Value("${transit.demo:false}") boolean demo,
                @Value("${transit.rail-entry-minutes:30}") int entryMinutes,
                @Value("${transit.rail-exit-minutes:5}") int exitMinutes) {
        if(entryMinutes<1 || entryMinutes>120 || exitMinutes<1 || exitMinutes>60)
            throw new IllegalArgumentException("国铁进站时间须为 1–120 分钟，出站时间须为 1–60 分钟");
        this.remote=remote;
        this.online=online && !demo;
        entry=entryMinutes*60;
        exit=exitMinutes*60;
        archived=archive(entry,exit);
    }

    Map<String,Object> status(){
        return Map.of("online",online,"entryMinutes",entry/60,"exitMinutes",exit/60,
                "stations",RailStation.ALL.size(),"archiveDates",archived.keySet().stream()
                        .map(Key::day).distinct().sorted().toList());
    }

    record Lookup(RailTimetable table,String source,Instant checkedAt) {}
    record Departure(String trainNumber,String type,String from,String to,String fromCode,String toCode,
                     LocalDateTime departure,LocalDateTime arrival,long durationMinutes) {}
    record Schedule(LocalDate date,String origin,String destination,String source,Instant checkedAt,
                    LocalDate snapshotDate,String timezone,String reference,String ticketUrl,List<Departure> trains,List<String> notes) {}

    // Cache validated, parsed trips only. Remote coalesces in-flight HTTP calls even with ttl=0.
    private final Cache<Key,Lookup> recent=Caffeine.newBuilder().maximumSize(256)
            .expireAfter(com.github.benmanes.caffeine.cache.Expiry.<Key,Lookup>creating((key,value)->
                    value.table().links().isEmpty()?Duration.ofSeconds(30):Duration.ofMinutes(5))).build();
    private final Cache<Key,Boolean> failed=Caffeine.newBuilder().maximumSize(256)
            .expireAfterWrite(Duration.ofSeconds(30)).build();

    private Lookup query(Key key,LocalDate today) {
        var cached=recent.getIfPresent(key);
        if(cached!=null)return cached;
        if(failed.getIfPresent(key)!=null)throw new ProviderError("铁路时刻稍后再试");
        try {
            var json=remote.get(ENDPOINT,Map.of(
                    "leftTicketDTO.train_date",key.day().toString(),
                    "leftTicketDTO.from_station",RailStation.CITY_CODES.get(key.fromCity()),
                    "leftTicketDTO.to_station",RailStation.CITY_CODES.get(key.toCity()),
                    "purpose_codes","ADULT"),0);
            var result=new Lookup(parsePublic(json,key,today,entry,exit),"online",Instant.now());
            recent.put(key,result);
            return result;
        } catch(ProviderError e) {
            if(!Thread.currentThread().isInterrupted())failed.put(key,true);
            throw e;
        }
    }

    Lookup find(Key key,Instant observed,LiveQuery budget,Set<String> notes) {
        LocalDate today=observed.atZone(ZONE).toLocalDate();
        boolean inWindow=!key.day().isBefore(today) && !key.day().isAfter(today.plusDays(14));
        Lookup result=null;
        if(online && inWindow) {
            result=budget.await(budget.submit(()->query(key,today)),"12306 在线时刻暂不可用。");
        } else if(!inWindow) {
            notes.add("该日期超出国铁常规预售期（含今天 15 天），不查询在线铁路班次。");
        }
        if(result==null) {
            var snapshot=archived.get(key);
            if(snapshot==null) {
                notes.add(key.day()+" 暂缺该方向的铁路时刻，未使用其他日期的车次。");
                return new Lookup(EMPTY,!inWindow?"outside_window":online?"unavailable":"offline",null);
            }
            result=new Lookup(snapshot,"archive",null);
        }
        if(result.table.links().isEmpty()) {
            notes.add("12306 本次未返回可匹配的直达高铁、动车或城际列车。");
        } else {
            notes.add(result.table.links().getFirst().basis()+"。仅比较同一乘车日的直达国铁区间，预留进站 "
                    +entry/60+" 分钟、出站 "+exit/60+" 分钟。未核验余票、停运及正晚点，购票前请在铁路12306确认。");
        }
        return result;
    }

    Schedule schedule(String from,String to,LocalDate date,Instant observed,LiveQuery budget,Set<String> notes) {
        var key=new Key(date,city(from),city(to));
        if(key.fromCity().equals(key.toCity()))throw new IllegalArgumentException("请选择不同城市的国铁站");
        var result=find(key,observed,budget,notes);
        return renderSchedule(from,to,date,result,notes);
    }

    Schedule archiveSchedule(String from,String to,LocalDate date,Instant observed) {
        var key=new Key(date,city(from),city(to));
        var table=archived.get(key);
        return renderSchedule(from,to,date,new Lookup(table==null ? EMPTY : table,
                table==null?"offline":"archive",observed),new LinkedHashSet<>());
    }

    int entryMinutes() { return entry/60; }
    int exitMinutes() { return exit/60; }

    private Schedule renderSchedule(String from,String to,LocalDate date,Lookup result,Set<String> notes) {
        var rows=new ArrayList<Departure>();
        for(var link:result.table.links()) {
            var a=link.pair().from();
            var b=link.pair().to();
            if(!matches(from,a) || !matches(to,b))continue;
            for(var train:link.runs()) {
                rows.add(new Departure(train.number(),train.type(),a.label(),b.label(),a.code(),b.code(),
                        LocalDateTime.ofInstant(train.departure(),ZONE),LocalDateTime.ofInstant(train.arrival(),ZONE),
                        Duration.between(train.departure(),train.arrival()).toMinutes()));
            }
        }
        if(rows.isEmpty() && !result.table.links().isEmpty())notes.add("该站对没有匹配的直达车次，请检查站名或按城市查询。");
        rows.sort(Comparator.comparing(Departure::departure).thenComparing(Departure::arrival));
        var snapshot=result.source.equals("archive")?result.table.links().getFirst().captured():null;
        return new Schedule(date,from,to,result.source,result.checkedAt,snapshot,ZONE.getId(),SOURCE,TICKETS,
                List.copyOf(rows),List.copyOf(notes));
    }

    private static String city(String input) {
        if(RailStation.CITY_CODES.containsKey(input))return input;
        return RailStation.ALL.values().stream().filter(s->matches(input,s)).map(RailStation::city).findFirst()
                .orElseThrow(()->new IllegalArgumentException("未覆盖的国铁站或城市："+input));
    }
    private static boolean matches(String input,RailStation station) {
        return input.equals(station.city()) || input.equals(station.label()) || input.equals(station.name())
                || input.equals(station.choice()) || input.equalsIgnoreCase(station.code());
    }
}
