package cn.njtransit;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;

/** Local metro departures. The last train can pass a platform on the next calendar day. */
final class MetroTimetable {
    private record Platform(String line, String direction, String station) {}
    private record Window(int first, int last, int fridaySaturday) {}
    record Boarding(Instant at, String basis) {}

    private static final Map<Platform, Window> WINDOWS = load();

    // Extra columns on the operator's map apply only to a section. Keep the
    // extension (minutes past the through train) tied to that section's stops.
    record Section(String line, String through, String end, int normal, int fridaySaturday) {}
    static final List<Section> SECTIONS=List.of(
            new Section("地铁1号线", "中国药科大学", "安德门", 16, 0),
            new Section("地铁S3号线", "高家冲", "刘村", 60, 0),
            new Section("地铁S8号线", "金牛湖", "凤凰山公园", 20, 40));

    private static Section section(String line,String direction) {
        for (var s:SECTIONS) if (s.line.equals(line) && s.end.equals(direction)) return s;
        return null;
    }

    private static Map<Platform, Window> load() {
        var result = new HashMap<Platform, Window>();
        try (var in = MetroTimetable.class.getResourceAsStream("/network/metro-hours.tsv");
             var reader = new BufferedReader(new InputStreamReader(Objects.requireNonNull(in), StandardCharsets.UTF_8))) {
            reader.readLine();
            for (String row; (row=reader.readLine())!=null; ) {
                var f = row.split("\t", -1);
                var key = new Platform(f[0], f[1], f[2]);
                var window = new Window(seconds(f[3]), seconds(f[4]), seconds(f[5]));
                if (window.first >= window.last || window.fridaySaturday < window.last
                        || result.put(key, window) != null)
                    throw new IllegalArgumentException("地铁首末班表无效 " + key);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return Map.copyOf(result);
    }

    // Times after midnight are stored as 24xx against the originating service day.
    private static int seconds(String clock) {
        int value = Integer.parseInt(clock);
        if (clock.length()!=4 || value<0 || value>=2500 || value%100>=60)
            throw new IllegalArgumentException("地铁时刻无效 " + clock);
        return (value/100*60 + value%100)*60;
    }

    static Boarding next(String line, String direction, String station, Instant ready,
                         String fallbackFirst, String fallbackLast) {
        var section=section(line,direction);
        var window = WINDOWS.get(new Platform(line, section==null?direction:section.through, station));
        var predicted = ready.plusSeconds(Forecast.metroWait(line, ready));
        if (window == null) {
            if (section != null) return null;
            return Planner.inService(predicted, fallbackFirst, fallbackLast) ? new Boarding(predicted, "") : null;
        }
        var local = ready.atZone(Planner.ZONE);
        var date = local.toLocalDate();
        // All published night services finish before 01:00. The morning search starts at 04:30.
        if (local.getHour() < 4) date = date.minusDays(1);
        int weekday = date.getDayOfWeek().getValue();
        boolean extended = (weekday==5 || weekday==6) && !TravelDay.of(date).holiday();
        var start = date.atStartOfDay(Planner.ZONE).toInstant();
        var last = start.plusSeconds(extended ? window.fridaySaturday : window.last);
        if (section!=null) {
            var end=last.plusSeconds(60L*(extended?section.fridaySaturday:section.normal));
            if (!ready.isAfter(last) || ready.isAfter(end)) return null;
            return predicted.isBefore(end) ? new Boarding(predicted,"南京地铁 · 区间车按班距估算")
                    : new Boarding(end,"南京地铁 · 区间末班时刻，注意提前进站");
        }
        if (ready.isAfter(last)) {
            // A long wait outside the station can still beat a night-bus detour
            // followed by the same morning train. Never invent a late-night departure.
            var morning=date.plusDays(1).atStartOfDay(Planner.ZONE).toInstant().plusSeconds(window.first);
            return new Boarding(morning, "南京地铁 · 已过末班，需等候早晨首班");
        }
        var first = start.plusSeconds(window.first);
        if (!ready.isAfter(first)) return new Boarding(first, "南京地铁 · 本站首班时刻");
        if (!predicted.isBefore(last)) return new Boarding(last, "南京地铁 · 本站末班时刻，注意提前进站");
        return new Boarding(predicted, "");
    }

    // The old track geometry still contains this point, but the operator lists no passenger service.
    static boolean passOnly(String line, String station) {
        return line.equals("地铁6号线") && station.equals("白马公园");
    }
}
