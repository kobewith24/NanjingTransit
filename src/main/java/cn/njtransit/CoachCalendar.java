package cn.njtransit;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;

/** Ticket listings apply to one travel date and one boarding/alighting pair. */
final class CoachCalendar {
    record Trip(LocalTime time, String fare) {}
    private record Key(String line, LocalDate day) {}
    private record PageDay(String source, LocalDate day) {}
    private final Map<Key,List<Trip>> published = new HashMap<>();
    private final Map<PageDay,LocalDate> captures = new HashMap<>();
    private final Map<String,Coaches.Service> known = new HashMap<>();

    CoachCalendar(Collection<Coaches.Service> routes) {
        for (var route : routes) {
            known.put(route.line(), route);
            if (!route.airportTable())
                published.put(new Key(route.line(), LocalDate.parse(route.day())), route.archivedTrips());
        }
        try (var stream = CoachCalendar.class.getResourceAsStream("/static/coach-calendar.tsv");
             var reader = new BufferedReader(new InputStreamReader(Objects.requireNonNull(stream), StandardCharsets.UTF_8))) {
            merge(reader);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private CoachCalendar(CoachCalendar previous) {
        known.putAll(previous.known);
        captures.putAll(previous.captures);
        published.putAll(previous.published);
    }

    CoachCalendar withOverlay(BufferedReader reader) throws IOException {
        var next=new CoachCalendar(this);
        next.merge(reader);
        return next;
    }

    List<LocalDate> dates() {
        return published.keySet().stream().map(Key::day).distinct().sorted().toList();
    }

    private void merge(BufferedReader reader) throws IOException {
        var latest = new HashMap<Key,List<Trip>>();
        var snapshots = new HashMap<PageDay,LocalDate>();
        if (!"乘车日期\t线路\t发车\t起价（元）\t采集日期\t来源".equals(reader.readLine()))
            throw new IOException("Invalid coach calendar header");
        int count=0;
        for (String row; (row = reader.readLine()) != null;) {
            String[] columns = row.split("\t", -1);
            if (columns.length != 6) throw new IOException("Invalid coach calendar row");
            var route = known.get(columns[1]);
            if (route == null || route.airportTable() || !route.source().equals(columns[5]))
                throw new IOException("Unknown ticket route or source: " + columns[1]);
            count++;
            var date = LocalDate.parse(columns[0]);
            var page = new PageDay(route.source(), date);
            var collected = LocalDate.parse(columns[4]);
            if (collected.isBefore(captures.getOrDefault(page, LocalDate.MIN))) continue;
            var previous = snapshots.put(page, collected);
            if (previous != null && !previous.equals(collected))
                throw new IOException("Mixed capture dates for " + page);
            if(!columns[3].matches("[0-9]+([.][0-9]+)?"))throw new IOException("Invalid fare");
            var trip = new Trip(LocalTime.parse(columns[2]), columns[3]);
            latest.computeIfAbsent(new Key(route.line(), date), ignored -> new ArrayList<>()).add(trip);
        }
        if(count==0) throw new IOException("Empty calendar");
        for(var trips:latest.values()) {
            if(trips.stream().map(Trip::time).distinct().count()!=trips.size())throw new IOException("Duplicate trip");
        }
        // Validate a whole file before replacing any stored page/date combination.
        published.keySet().removeIf(key -> snapshots.containsKey(new PageDay(known.get(key.line()).source(), key.day())));
        latest.forEach((key, trips) -> published.put(key, trips.stream().sorted(Comparator.comparing(Trip::time)).toList()));
        captures.putAll(snapshots);
    }

    List<Trip> departures(Coaches.Service service, LocalDate day) {
        return published.getOrDefault(new Key(service.line(), day), List.of());
    }

    void addNote(Set<String> notes, Instant departure) {
        var day = departure.atZone(Planner.ZONE).toLocalDate();
        boolean hasDate = published.keySet().stream().anyMatch(key -> key.day().equals(day));
        notes.add(hasDate
                ? day + " 有部分城际客运售票班次记录，余票与开行状态以车站为准。"
                : day + " 暂缺城际客运售票班表，不能据此判断是否停运。跨市仍可查询公交、轨道和有常规表参考的机场班车。");
    }
}
