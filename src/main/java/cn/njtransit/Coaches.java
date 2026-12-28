package cn.njtransit;

import java.time.*;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;

final class Coaches {
    record Service(String line,String start,String end,int minutes,int meters,List<String> times,
                   List<String> fares,String day,List<double[]> path,String source) {
        boolean airportTable() {
            return source.startsWith("https://www.modiauto.com.cn/");
        }

        List<CoachCalendar.Trip> archivedTrips() {
            var result = new ArrayList<CoachCalendar.Trip>();
            for (int i = 0; i < times.size(); i++)
                result.add(new CoachCalendar.Trip(LocalTime.parse(times.get(i)), fares.get(i)));
            return List.copyOf(result);
        }

        List<CoachCalendar.Trip> departures(LocalDate date,CoachCalendar calendar) {
            return airportTable() ? airportTrips.get(line) : calendar.departures(this, date);
        }

        BorderBus.Wait next(Instant ready) { return next(ready,calendar); }

        BorderBus.Wait next(Instant ready,CoachCalendar calendar) {
            var at = ready.atZone(Planner.ZONE);
            var trips = departures(at.toLocalDate(),calendar);
            for (var trip : trips) {
                var board = at.toLocalDate().atTime(trip.time()).atZone(Planner.ZONE).toInstant();
                if (board.isBefore(ready.plusSeconds(ENTRY_SECONDS))) continue;
                String sourceNote = airportTable()
                        ? "机场班车 · " + day + " 常规表参考 · 资格和开行待核实"
                        : "城际客运 ¥" + trip.fare() + " 起 · " + at.toLocalDate() + " 乘车日售票记录 · 余票待查";
                int seconds = trip.time().toSecondOfDay() - at.toLocalTime().toSecondOfDay();
                return new BorderBus.Wait(seconds, sourceNote + " · 预留 10 分钟进站");
            }
            // Only the airport reference timetable recurs daily. Arriving just
            // before midnight cannot be worse than reaching the same stop at 00:01.
            if (airportTable() && !trips.isEmpty() && Planner.night(ready)) {
                var first=at.toLocalDate().plusDays(1).atTime(trips.getFirst().time()).atZone(Planner.ZONE);
                int seconds=Math.toIntExact(first.toEpochSecond()-ready.getEpochSecond());
                if (!first.toInstant().isBefore(ready.plusSeconds(ENTRY_SECONDS)))
                    return new BorderBus.Wait(seconds,"机场班车 · 次日首班 · "+day+" 常规表参考 · 资格和开行待核实 · 预留 10 分钟进站");
            }
            return new BorderBus.Wait(-1, trips.isEmpty() ? "缺少该乘车日班次" : "已过可赶上的末班");
        }
    }
    static final int ENTRY_SECONDS = 600;
    static final Map<String,Service> routes=read();
    static final CoachCalendar calendar = new CoachCalendar(routes.values());
    private static final Map<String,List<CoachCalendar.Trip>> airportTrips = routes.values().stream()
            .filter(Service::airportTable)
            .collect(java.util.stream.Collectors.toUnmodifiableMap(Service::line, Service::archivedTrips));
    static boolean paid(String name){return routes.containsKey(name);}
    private static Map<String,Service> read(){
        try(var in=Objects.requireNonNull(Coaches.class.getResourceAsStream("/network/coaches.json"))){
            var routes=new LinkedHashMap<String,Service>();
            for(var row:new ObjectMapper().readValue(in,Service[].class)) routes.put(row.line(),row);
            return Collections.unmodifiableMap(routes);
        }catch(IOException e){throw new UncheckedIOException(e);}
    }
}
