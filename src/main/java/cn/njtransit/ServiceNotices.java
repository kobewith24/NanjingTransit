package cn.njtransit;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;

final class ServiceNotices {
    record Notice(LocalDate start, LocalDate end, Set<String> stops) {
        boolean active(LocalDate date) {
            return !date.isBefore(start) && !date.isAfter(end);
        }
        boolean wholeLine() { return stops.contains("*"); }
        boolean affects(String stop) {
            return stops.contains(Region.bare(stop).replaceFirst("[（(].*?[）)]$", ""));
        }
    }
    private static final Map<String,List<Notice>> notices = load();

    static List<Notice> on(String line, LocalDate date) {
        var items = notices.get(line);
        return items == null ? List.of() : items.stream().filter(n -> n.active(date)).toList();
    }

    static boolean blocksBoarding(String line, String from, String to, LocalDate day) {
        return on(line, day).stream().anyMatch(n -> n.wholeLine() || n.affects(from) || n.affects(to));
    }

    private static Map<String,List<Notice>> load() {
        var result = new HashMap<String,List<Notice>>();
        try(var in=ServiceNotices.class.getResourceAsStream("/static/service-notices.tsv");
            var reader=new BufferedReader(new InputStreamReader(Objects.requireNonNull(in), StandardCharsets.UTF_8))) {
            for (var row : reader.lines().skip(1).toList()) {
                String[] f=row.split("\t", -1);
                var end = f[2].isBlank() ? LocalDate.MAX : LocalDate.parse(f[2]);
                result.computeIfAbsent(f[0], k -> new ArrayList<>()).add(
                        new Notice(LocalDate.parse(f[1]), end, Set.of(f[3].split("\\|"))));
            }
        } catch (IOException ex) { throw new UncheckedIOException(ex); }
        return result;
    }
}
