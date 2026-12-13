package cn.njtransit;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

record TravelDay(String label, String sampleGroup) {
    private static final TravelDay WORK = new TravelDay("工作日", "work");
    private static final TravelDay WEEKEND = new TravelDay("周末", "weekend");
    private static final TravelDay MAKEUP = new TravelDay("调休工作日", "work");
    private static final Map<LocalDate, TravelDay> EXCEPTIONS = calendar();

    // 国办发明电〔2025〕7号、〔2026〕10号
    private static Map<LocalDate, TravelDay> calendar() {
        var days = new HashMap<LocalDate, TravelDay>();
        holiday(days, "元旦", "2026-01-01", 3);
        holiday(days, "春节", "2026-02-15", 9);
        holiday(days, "清明节", "2026-04-04", 3);
        holiday(days, "劳动节", "2026-05-01", 5);
        holiday(days, "端午节", "2026-06-19", 3);
        holiday(days, "中秋节", "2026-09-25", 3);
        holiday(days, "国庆节", "2026-10-01", 7);
        holiday(days, "元旦", "2027-01-01", 3);
        holiday(days, "春节", "2027-02-05", 9);
        holiday(days, "清明节", "2027-04-03", 3);
        holiday(days, "劳动节", "2027-05-01", 5);
        holiday(days, "端午节", "2027-06-09", 1);
        holiday(days, "中秋节", "2027-09-15", 1);
        holiday(days, "国庆节", "2027-10-01", 7);
        for (String date : new String[]{"2026-01-04","2026-02-14","2026-02-28","2026-05-09",
                "2026-09-20","2026-10-10","2027-01-31","2027-02-14","2027-05-08","2027-09-26","2027-10-09"}) {
            days.put(LocalDate.parse(date), MAKEUP);
        }
        return Map.copyOf(days);
    }

    private static void holiday(Map<LocalDate, TravelDay> days, String name, String first, int duration) {
        var start = LocalDate.parse(first);
        for (int i = 0; i < duration; i++) days.put(start.plusDays(i), new TravelDay(name+"假期", name));
    }

    static TravelDay of(LocalDate date) {
        var regular = date.getDayOfWeek().getValue() <= 5 ? WORK : WEEKEND;
        if (date.getYear() < 2026 || date.getYear() > 2027)
            return new TravelDay(regular.label+"（按星期推定，调休未知）", regular.sampleGroup);
        return EXCEPTIONS.getOrDefault(date, regular);
    }

    private static final long FIRST_DAY=LocalDate.of(2026,1,1).toEpochDay();
    private static final java.util.BitSet WORK_DAYS=new java.util.BitSet();
    static {
        for(int i=0;i<730;i++) WORK_DAYS.set(i,of(LocalDate.ofEpochDay(FIRST_DAY+i)).working());
    }
    static boolean workingOn(long epochDay) {
        long delta=epochDay-FIRST_DAY;
        if(delta>=0 && delta<730)return WORK_DAYS.get((int)delta);
        return Math.floorMod(epochDay+3,7)<5; // 1970-01-01 was Thursday
    }

    boolean working() { return sampleGroup.equals("work"); }
    boolean holiday() { return !working() && !sampleGroup.equals("weekend"); }

    String period(int hour) {
        if (!working()) return "休息日分时估算";
        if (hour >= 7 && hour < 9) return "早高峰";
        if (hour >= 17 && hour < 19) return "晚高峰";
        return "平峰";
    }
}