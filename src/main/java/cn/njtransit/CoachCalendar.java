package cn.njtransit;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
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
        String local = System.getProperty("transit.coachCalendar");
        if (local != null) {
            try (var reader = Files.newBufferedReader(Path.of(local))) {
                merge(reader);
            } catch (RuntimeException | IOException ex) {
                org.slf4j.LoggerFactory.getLogger(CoachCalendar.class)
                        .warn("本地班表读取失败，采用内置乘车日记录", ex);
            }
        }
    }

    private void merge(BufferedReader reader) throws IOException {
        var latest = new HashMap<Key,List<Trip>>();
        var snapshots = new HashMap<PageDay,LocalDate>();
        if (!"乘车日期\t线路\t发车\t起价（元）\t采集日期\t来源".equals(reader.readLine()))
            throw new IOException("Invalid coach calendar header");
        for (String row; (row = reader.readLine()) != null;) {
            String[] columns = row.split("\t", -1);
            if (columns.length != 6) throw new IOException("Invalid coach calendar row");
            var route = known.get(columns[1]);
            if (route == null || route.airportTable() || !route.source().equals(columns[5]))
                throw new IOException("Unknown ticket route or source: " + columns[1]);
            var date = LocalDate.parse(columns[0]);
            var page = new PageDay(route.source(), date);
            var collected = LocalDate.parse(columns[4]);
            if (collected.isBefore(captures.getOrDefault(page, LocalDate.MIN))) continue;
            var previous = snapshots.put(page, collected);
            if (previous != null && !previous.equals(collected))
                throw new IOException("Mixed capture dates for " + page);
            var trip = new Trip(LocalTime.parse(columns[2]), columns[3]);
            latest.computeIfAbsent(new Key(route.line(), date), ignored -> new ArrayList<>()).add(trip);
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
                : day + " 暂缺城际客运售票班表。跨市仍可查询公交、轨道和有常规表参考的机场班车。");
    }
}
