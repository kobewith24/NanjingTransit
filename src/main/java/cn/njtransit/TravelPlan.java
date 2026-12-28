package cn.njtransit;

import java.text.Normalizer;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;

/** Local Beijing times throughout the import boundary. Only confirmed, typed fields are persisted. */
record TravelPlan(String title, String origin, LocalDateTime startAt, Integer maxWalk, Integer maxTransfers,
                  Ticket ticket, List<Visit> visits, String taxi) {
    TravelPlan {
        if(taxi==null)taxi="off"; // Records saved before the optional feeder setting.
    }
    TravelPlan(String title,String origin,LocalDateTime startAt,Integer maxWalk,Integer maxTransfers,
               Ticket ticket,List<Visit> visits) {
        this(title,origin,startAt,maxWalk,maxTransfers,ticket,visits,"off");
    }
    static final LocalDate EXAMPLE_DAY = LocalDate.of(2026,12,14);
    static final int MAX_VISITS = 6;

    record Ticket(LocalDate date, String number, String from, String to, LocalTime departure,
                  LocalDateTime arrival, boolean usePrintedTimes) {
        LocalDateTime leaves() { return date.atTime(departure); }
        String identity() { return date+"/"+number+"/"+from+"/"+to; }
        Ticket verified(LocalDateTime dep, LocalDateTime arr) {
            return new Ticket(date,number,from,to,dep.toLocalTime(),arr,false);
        }
    }
    record Visit(String name, String place, LocalDateTime at, Integer advance, Integer duration, String sourceRef) {
        Visit(String name,String place,LocalDateTime at,Integer advance,Integer duration) {
            this(name,place,at,advance,duration,null);
        }
        LocalDateTime deadline() { return at.minusMinutes(advance); }
        LocalDateTime end() { return at.plusMinutes(duration); }
    }
    record AnalysisRequest(TravelPlan plan, String id, Integer delayMinutes, boolean archive, boolean trial) {
        AnalysisRequest(TravelPlan plan,String id,Integer delayMinutes,boolean archive){
            this(plan,id,delayMinutes,archive,false);
        }
    }
    record Saved(String id, long revision, TravelPlan plan, Instant updatedAt) {}
    record Issue(String code, String level, String message, Integer visitIndex, Long seconds) {}
    record RailCheck(String status, String source, LocalDate snapshotDate, Ticket ticket,
                     int entryMinutes, int exitMinutes, List<String> notes) {}
    record Segment(String origin, String destination, LocalDateTime departure, LocalDateTime arrival,
                   LocalDateTime deadline, Integer visitIndex, Model.Result routes, FeederCheck feeder) {}
    record FeederCheck(String status,String message,LocalDateTime publicStationArrival,
                       LocalDateTime publicArrival,Long publicSpareSeconds) {}
    record Backup(String number, String from, String to, LocalDateTime departure, LocalDateTime arrival) {}
    record Analysis(TravelPlan plan, boolean archive, String status, RailCheck rail,
                    List<Segment> segments, List<Issue> issues, List<Backup> alternatives,
                    LocalDateTime stationDeadline, LocalDateTime stationArrival, Long spareSeconds,
                    LocalDateTime latestStart, Integer delayMinutes, int walked, int transfers, Taxi.Estimate latestTaxi) {}

    static String field(String value, String label, int limit) {
        String text = value==null ? "" : Normalizer.normalize(value,Normalizer.Form.NFKC).strip();
        if(text.isEmpty() || text.length()>limit || text.codePoints().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException(label+"请填写 1 至 "+limit+" 个字符");
        return text;
    }

    // Stop labels include Chinese full-width parentheses. Keep the spelling
    // used by PlaceIndex and the opaque IDs of ambiguous locations.
    static String place(String input, String label) {
        field(input,label,80);
        return input.strip();
    }

    static int range(Integer n, int fallback, int max, String label) {
        if(n==null)return fallback;
        if(n<0 || n>max) throw new IllegalArgumentException(label+"应在 0 到 "+max+" 之间");
        return n;
    }

    private static final Pattern STATION_SUFFIX = Pattern.compile("(?:站)?(?:[（(]国铁[）)])?$");

    static RailStation station(String value) {
        String label=field(value,"铁路车站",40).replace(" ","");
        String bare=STATION_SUFFIX.matcher(label).replaceFirst("");
        return RailStation.ALL.values().stream()
                .filter(s->s.code().equalsIgnoreCase(label) || s.name().equals(bare))
                .findFirst().orElseThrow(()->new IllegalArgumentException("未覆盖国铁站「"+label+"」，请从车站列表选择"));
    }

    private static void checkDate(LocalDate date) {
        if(date==null || date.getYear()<2000 || date.getYear()>2100)
            throw new IllegalArgumentException("请核对行程日期");
    }

    TravelPlan normalized() {
        if(ticket==null && (visits==null || visits.isEmpty()))
            throw new IllegalArgumentException("请先导入一张车票或一条活动通知");
        if(visits!=null && visits.size()>MAX_VISITS)
            throw new IllegalArgumentException("每个行程最多安排 "+MAX_VISITS+" 个活动");
        String from=place(origin,"出发地");
        if(startAt!=null) checkDate(startAt.toLocalDate());
        Ticket t=null;
        if(ticket!=null) {
            checkDate(ticket.date);
            var a=station(ticket.from);
            var b=station(ticket.to);
            String number=field(ticket.number,"车次",8).toUpperCase(Locale.ROOT);
            if(RailTimetable.type(number,ticket.date)==null)
                throw new IllegalArgumentException("车次格式不正确或当前不支持该车次类型");
            if(a.city().equals(b.city()))throw new IllegalArgumentException("请选择跨市直达列车的上、下车站");
            if(ticket.arrival!=null) {
                checkDate(ticket.arrival.toLocalDate());
                if(ticket.departure!=null) {
                    Duration span=Duration.between(ticket.leaves(),ticket.arrival);
                    if(span.isNegative() || span.isZero() || span.toHours()>=24)
                        throw new IllegalArgumentException("车票到达时间须在发车后 24 小时内，跨午夜请填写次日日期");
                }
            }
            t=new Ticket(ticket.date,number,a.label(),b.label(),ticket.departure,ticket.arrival,ticket.usePrintedTimes);
        }
        List<Visit> meetings=new ArrayList<>();
        if(visits!=null) for(Visit v:visits) {
            if(v==null || v.at==null)throw new IllegalArgumentException("请填写每项活动的开始时间");
            checkDate(v.at.toLocalDate());
            if(v.sourceRef!=null && !v.sourceRef.matches("[a-f0-9]{64}"))
                throw new IllegalArgumentException("通知版本标记无效，请重新导入。");
            String name=v.name==null || v.name.isBlank()?"活动":field(v.name,"活动名称",60);
            meetings.add(new Visit(name,place(v.place,"活动地点"),v.at,
                    range(v.advance,0,720,"提前到达分钟数"),range(v.duration,0,1440,"活动时长分钟数"),v.sourceRef));
        }
        String defaultName=t==null?meetings.getFirst().name:t.number+" · "+t.from+" → "+t.to;
        String name=(title==null || title.isBlank())?defaultName:field(title,"行程名称",100);
        if(maxTransfers!=null)range(maxTransfers,0,20,"换乘上限");
        return new TravelPlan(name,from,startAt,range(maxWalk,5000,50000,"步行上限"),maxTransfers,t,List.copyOf(meetings),Taxi.policy(taxi));
    }

    TravelPlan withTicket(Ticket replacement) {
        return new TravelPlan(title,origin,startAt,maxWalk,maxTransfers,replacement,visits,taxi);
    }
}
