package cn.njtransit;

import java.time.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

record HubTime(String first,String last,int[] times,int waitSeconds,String source) {
    private static final Map<String,Map<String,HubTime>> entries = read();
    private static final HubTime UNKNOWN = new HubTime("", "", new int[0], -1, "该日没有可核实的班表");
    private record Rule(int start, int end, String days, HubTime schedule) {
        boolean covers(LocalDate date) {
            int md = date.getMonthValue()*100 + date.getDayOfMonth();
            if (start <= end ? md < start || md > end : md < start && md > end) return false;
            var kind = TravelDay.of(date);
            return switch (days) {
                case "all" -> true;
                case "work" -> kind.working();
                case "weekend" -> !kind.working() && !kind.holiday();
                case "holiday" -> kind.holiday();
                default -> (!days.endsWith("-noholiday") || !kind.holiday())
                        && days.contains(Integer.toString(date.getDayOfWeek().getValue()));
            };
        }
    }
    private static final Map<String,Map<String,List<Rule>>> calendars = readCalendars();

    static HubTime on(String line, String terminal, LocalDate date) {
        var directions = calendars.get(line);
        var rules = directions == null ? null : directions.get(terminal);
        if (rules != null) {
            for (var rule : rules) if (rule.covers(date)) return rule.schedule;
            return UNKNOWN;
        }
        var special = season(line, terminal, date.getMonthValue());
        return special == null ? find(line, terminal) : special;
    }

    private static Map<String,Map<String,List<Rule>>> readCalendars() {
        var result = new HashMap<String,Map<String,List<Rule>>>();
        try (var reader = reader("service-calendar")) {
            for (var row : reader.lines().skip(1).toList()) {
                String[] f = row.split("\t");
                var rule = new Rule(Integer.parseInt(f[2]), Integer.parseInt(f[3]), f[4], decode(f[5], f[6], f[7]));
                result.computeIfAbsent(f[0], k -> new HashMap<>()).computeIfAbsent(f[1], k -> new ArrayList<>()).add(rule);
            }
        } catch (IOException e) { throw new UncheckedIOException(e); }
        return result;
    }

    private static BufferedReader reader(String table) {
        var in = HubTime.class.getResourceAsStream("/static/" + table + ".tsv");
        return new BufferedReader(new InputStreamReader(Objects.requireNonNull(in), StandardCharsets.UTF_8));
    }

    private static HubTime decode(String kind, String value, String date) {
        if (kind.equals("closed")) return UNKNOWN;
        String[] parts = value.split("/");
        boolean hasBand = kind.equals("band") || kind.equals("window-band");
        int wait = 0;
        String note = "首末班参考 · 候车估算";
        if (hasBand) {
            String band = parts[parts.length-1];
            String[] bounds = band.split("-");
            wait = 15 * (Integer.parseInt(bounds[0]) + Integer.parseInt(bounds[1]));
            note = "班距约 " + (bounds[0].equals(bounds[1]) ? bounds[0] : band) + " 分钟";
        }
        String[] values = parts[0].split("[,-]");
        int[] times = kind.equals("times") ? Arrays.stream(values).mapToInt(HubTime::minutes).toArray() : new int[0];
        if (times.length > 0) note = "按首站发车表推算，中途到站为估算";
        boolean window = !kind.equals("band");
        return new HubTime(window ? values[0] : "", window ? values[values.length-1] : "",
                times, wait, date + " 资料参考 · " + note);
    }
    static HubTime find(String line,String terminal){
        var directions=entries.get(line);
        return directions==null ? null : directions.get(terminal);
    }
    static HubTime season(String line,String terminal,int month){
        boolean longDay=month>=3 && month<=10, summer=month>=5 && month<=9;
        String note="2026 分季表参考 · ";
        if(line.equals("宣城·118路")){
            boolean extended=terminal.contains("狸桥")?longDay:summer;
            return new HubTime(extended?"0600":"0630",extended?"1800":"1730",new int[0],0,note+"首末班，候车估算");
        }
        if(line.equals("宣城·122路")){
            if(terminal.contains("昝村"))
                return new HubTime(summer?"0620":"0630","1450",
                        new int[]{summer?380:390,560,640,890},0,note+"中途站顺延估算");
            if(longDay)return new HubTime("0600","1800",new int[0],2700,note+"班距约 90 分钟");
            return new HubTime("0700","1650",new int[]{420,510,645,750,1010},0,note+"中途站顺延估算");
        }
        return null;
    }
    private static int minutes(String value){
        int hhmm=Integer.parseInt(value);
        return hhmm/100*60+hhmm%100;
    }
    private static Map<String,Map<String,HubTime>> read(){
        var rows=new HashMap<String,Map<String,HubTime>>();
        try(var reader=reader("hub-times")){
            for(var line:reader.lines().skip(1).toList()){
                String[] f=line.split("\t");
                var entry=decode(f[2], f[3], f[4]);
                rows.computeIfAbsent(f[0],k->new HashMap<>()).put(f[1],entry);
            }
        }catch(IOException e){throw new UncheckedIOException(e);}
        return rows;
    }
    record Run(Instant origin, String city, String source) {
        Instant at(int baseSeconds) {
            return origin.plusSeconds(Forecast.busSeconds(baseSeconds, origin, city));
        }
    }

    record ServiceDay(LocalDate date, HubTime table) {
        boolean withinWindow(Instant board,int offset) {
            if (offset < 0 || table == null || table.first.isEmpty() || table.times.length > 0) return true;
            var midnight=date.atStartOfDay(Planner.ZONE).toInstant();
            int firstMinute=minutes(table.first), lastMinute=minutes(table.last);
            if (lastMinute<firstMinute) lastMinute+=1440;
            var start=midnight.plusSeconds(60L*(firstMinute+offset/60));
            var end=midnight.plusSeconds(60L*lastMinute+offset+59);
            return !board.isBefore(start) && !board.isAfter(end);
        }
    }
    static ServiceDay serviceDay(String line,String terminal,Instant ready,int offset,String city,
                                 LocalDate date,HubTime today) {
        // After midnight a bus can still be working the previous service day's run.
        if (offset >= 0 && ready.atZone(Planner.ZONE).getHour() < 6) {
            var yesterday = date.minusDays(1);
            var prior = on(line,terminal,yesterday);
            if (prior != null && !prior.first.isEmpty() && prior.waitSeconds >= 0) {
                var midnight = yesterday.atStartOfDay(Planner.ZONE).toInstant();
                int firstMinute = minutes(prior.first), lastMinute = minutes(prior.last);
                if (lastMinute < firstMinute) lastMinute += 1440;
                var lastOrigin = midnight.plusSeconds(60L*lastMinute);
                var end = prior.times.length==0 ? lastOrigin.plusSeconds(offset+59)
                        : new Run(lastOrigin,city,prior.source).at(offset);
                var begin = midnight.plusSeconds(60L*firstMinute);
                if (!ready.isBefore(begin) && !ready.isAfter(end)) {
                    if (prior.times.length == 0) return new ServiceDay(yesterday,prior);
                    var run = prior.nextRun(ready,offset,city,yesterday);
                    var other = today == null ? null : today.nextRun(ready,offset,city,date);
                    if (run != null && (other == null || !other.at(offset).isBefore(run.at(offset))))
                        return new ServiceDay(yesterday,prior);
                }
            }
        }
        return new ServiceDay(date,today);
    }

    // Evaluate every stop on the same run against the same terminal departure.
    Run nextRun(Instant ready, int offset, String city, LocalDate serviceDate) {
        var midnight = serviceDate.atStartOfDay(Planner.ZONE).toInstant();
        int low = 0, high = times.length;
        while (low < high) {
            int mid = (low + high) >>> 1;
            var run = new Run(midnight.plusSeconds(times[mid]*60L), city, source);
            if (run.at(offset).isBefore(ready)) low = mid + 1;
            else high = mid;
        }
        return low == times.length ? null : new Run(midnight.plusSeconds(times[low]*60L), city, source);
    }

    BorderBus.Wait next(LocalTime at,String firstAtStop,int fallback){
        if (waitSeconds < 0) return new BorderBus.Wait(-1, source);
        if (times.length == 0) {
            int wait = waitSeconds == 0 ? fallback : waitSeconds;
            if (!first.isEmpty() && !last.isEmpty() && !firstAtStop.isEmpty()) {
                int open = minutes(firstAtStop) * 60;
                int close = open + Math.floorMod(minutes(last) - minutes(first), 1440) * 60;
                int now = at.toSecondOfDay();
                if (close >= 86400 && now < open && now <= close-86400) now += 86400;
                if (now > close || (now == close && at.getNano() > 0)) return new BorderBus.Wait(-1, source);
                wait = now <= open ? open-now : Math.min(wait, close-now);
            }
            return new BorderBus.Wait(wait, source);
        }
        int offset=firstAtStop.isEmpty()?0:minutes(firstAtStop)-times[0];
        for(int minute:times){
            int delta=(minute+offset)*60-at.toSecondOfDay();
            if(delta>0 || delta==0 && at.getNano()==0)return new BorderBus.Wait(delta,source);
        }
        return new BorderBus.Wait(-1,source);
    }
}
