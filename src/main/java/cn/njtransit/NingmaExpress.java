package cn.njtransit;

import java.time.*;
import java.util.List;

/** Published terminal departures. Intermediate offsets use the local travel-time model. */
final class NingmaExpress {
    static final String LINE = "地铁S2号线（快车）";
    static final List<String> STOPS = List.of("西善桥", "江宁滨江开发区", "马鞍山·湖北路·二中",
            "马鞍山·雨山东路", "马鞍山·太白");
    private static final LocalDate START = LocalDate.of(2026, 4, 23);

    static int waitSeconds(String terminal, Instant ready, String firstAtStop) {
        var at = ready.atZone(Planner.ZONE);
        if (at.toLocalDate().isBefore(START)) return -1;
        // The graph carries 06:00 plus the modelled offset at the boarding stop.
        var first = LocalTime.of(Integer.parseInt(firstAtStop.substring(0, 2)),
                Integer.parseInt(firstAtStop.substring(2)));
        int offset = first.toSecondOfDay() - 6 * 3600;
        int target = at.toLocalTime().toSecondOfDay() + (at.getNano() == 0 ? 0 : 1);
        int morning = 7 * 3600 + 9 * 60 + offset;
        if (terminal.equals("西善桥") && TravelDay.of(at.toLocalDate()).working() && target <= morning)
            return morning - at.toLocalTime().toSecondOfDay();
        for (int hour = 9; hour <= 16; hour++) {
            int board = hour * 3600 + offset;
            if (board >= target) return board - at.toLocalTime().toSecondOfDay();
        }
        return -1;
    }
}
