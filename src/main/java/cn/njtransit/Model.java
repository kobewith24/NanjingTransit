package cn.njtransit;

import java.time.Instant;
import java.util.List;

final class Model {
    private Model() {}
    enum Mode { WALK, BUS, METRO }
    record Point(double lng, double lat) {
        String coord() { return lng + "," + lat; }
        static Point parse(String raw) {
            String[] parts = raw.split(",", -1);
            if (parts.length != 2) throw new IllegalArgumentException("坐标格式应为经度,纬度");
            double x = Double.parseDouble(parts[0]), y = Double.parseDouble(parts[1]);
            if (!Double.isFinite(x) || !Double.isFinite(y) || Math.abs(x)>180 || Math.abs(y)>90)
                throw new IllegalArgumentException("坐标超出范围");
            return new Point(x,y);
        }
    }
    record Portal(Point point, String name, String action, int estimatedMeters) {
        Portal(Point point,String name,String action){this(point,name,action,0);}
    }
    record Leg(Mode mode, String line, String from, String to, String direction,
               int seconds, int meters, int waitEstimate, String first, String last, List<Point> shape, boolean schematic, List<Portal> portals) {
        Leg(Mode mode, String line, String from, String to, String direction, int seconds, int meters,
            int waitEstimate, String first, String last, List<Point> shape, boolean schematic) {
            this(mode,line,from,to,direction,seconds,meters,waitEstimate,first,last,shape,schematic,List.of());
        }
        boolean shortAccess() { return mode==Mode.WALK && meters<50; }
        Leg(Mode mode, String line, String from, String to, String direction, int seconds, int meters,
            int waitEstimate, String first, String last, List<Point> shape) {
            this(mode,line,from,to,direction,seconds,meters,waitEstimate,first,last,shape,shape.size()<2);
        }
    }
    record Candidate(List<Leg> legs) {}
    record BusKey(String station, String line, String direction) {}
    record Road(int seconds, String source) {}
    record Step(Mode mode, String line, String from, String to, String direction, int meters,
                Instant board, Instant end, int waitSeconds, String waitSource, String rideSource, List<Point> shape, boolean schematic, List<Portal> portals) {}
    record Option(int seconds, int walkMeters, int transfers, Instant arrival, List<Step> steps) {}
    record Result(String mode, Instant asOf, String origin, String destination,
                  List<Option> routes, List<String> notes, String crs) {
        Result(String mode, Instant asOf, String origin, String destination, List<Option> routes, List<String> notes) {
            this(mode,asOf,origin,destination,routes,notes,"WGS84");
        }
        @com.fasterxml.jackson.annotation.JsonProperty("dayLabel")
        public String dayLabel() {
            if (!mode.equals("forecast")) return "";
            var local = asOf.atZone(Planner.ZONE);
            var day = TravelDay.of(local.toLocalDate());
            return day.label()+" · "+day.period(local.getHour());
        }
        @com.fasterxml.jackson.annotation.JsonProperty("decision")
        public Decision decision() {
            Option bus = singleRide(Mode.BUS), metro = singleRide(Mode.METRO);
            if (bus == null || metro == null) return null;
            Step ride = bus.steps().stream().filter(s -> s.mode()==Mode.BUS).findFirst().orElseThrow();
            long afterBoarding = java.time.Duration.between(ride.board(),bus.arrival()).toSeconds();
            return new Decision(ride.line(),ride.from(),ride.board(),metro.arrival().minusSeconds(afterBoarding),
                    metro.steps().stream().filter(s->s.mode()==Mode.METRO).findFirst().orElseThrow().line(),ride.waitSource());
        }
        private Option singleRide(Mode mode) {
            return routes.stream().filter(r -> r.transfers()==0 && r.steps().stream().anyMatch(s -> s.mode()==mode))
                    .min(java.util.Comparator.comparingInt(Option::seconds)).orElse(null);
        }
    }
    record Decision(String line,String station,Instant expectedBoard,Instant latestBoard,String alternate,String source) {}
}
