package cn.njtransit;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;

final class Model {
    private Model() {}
    enum Mode { WALK, BUS, METRO, RAIL, TAXI }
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
               int seconds, int meters, int waitEstimate, String first, String last, List<Point> shape, boolean schematic, List<Portal> portals, int offsetSeconds,
               RailTimetable.Link rail,Taxi.Walking walking) {
        Leg(Mode mode,String line,String from,String to,String direction,int seconds,int meters,int waitEstimate,
            String first,String last,List<Point> shape,boolean schematic,List<Portal> portals,int offsetSeconds,
            RailTimetable.Link rail) {
            this(mode,line,from,to,direction,seconds,meters,waitEstimate,first,last,shape,schematic,portals,offsetSeconds,rail,null);
        }
        Leg(Mode mode,String line,String from,String to,String direction,int seconds,int meters,int waitEstimate,
            String first,String last,List<Point> shape,boolean schematic,List<Portal> portals,int offsetSeconds) {
            this(mode,line,from,to,direction,seconds,meters,waitEstimate,first,last,shape,schematic,portals,offsetSeconds,null);
        }
        Leg(Mode mode, String line, String from, String to, String direction, int seconds, int meters,
            int waitEstimate, String first, String last, List<Point> shape, boolean schematic, List<Portal> portals) {
            this(mode,line,from,to,direction,seconds,meters,waitEstimate,first,last,shape,schematic,portals,-1);
        }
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
    record Candidate(List<Leg> legs) {
        boolean returnsToStop() {
            var visited = new HashSet<Point>();
            Point previous = null;
            for (Leg leg : legs) {
                if (leg.shape().isEmpty()) continue;
                for (var point : List.of(leg.shape().getFirst(),leg.shape().getLast())) {
                    if (point.equals(previous)) continue; // Consecutive steps meet on the same platform.
                    if (!visited.add(point)) return true;
                    previous = point;
                }
            }
            return false;
        }
    }
    record BusKey(String station, String line, String direction) {}
    record Road(int seconds, String source) {}
    record Step(Mode mode, String line, String from, String to, String direction, int meters,
                Instant board, Instant end, int waitSeconds, String waitSource, String rideSource, List<Point> shape, boolean schematic, List<Portal> portals,
                CoachConnection coachConnection, RailConnection railConnection) {
        Step(Mode mode,String line,String from,String to,String direction,int meters,Instant board,Instant end,
             int waitSeconds,String waitSource,String rideSource,List<Point> shape,boolean schematic,List<Portal> portals) {
            this(mode,line,from,to,direction,meters,board,end,waitSeconds,waitSource,rideSource,shape,schematic,portals,
                    connection(line,board,waitSeconds,Coaches.calendar),null);
        }

        @com.fasterxml.jackson.annotation.JsonProperty("metroStopCount")
        public Integer metroStopCount() {
            if (mode != Mode.METRO) return null;
            if (line.equals(NingmaExpress.LINE))
                return Math.abs(NingmaExpress.STOPS.indexOf(to) - NingmaExpress.STOPS.indexOf(from));
            return shape.size() > 1 ? shape.size() - 1 : null;
        }

        static CoachConnection connection(String line,Instant board,int waitSeconds,CoachCalendar calendar) {
            var service = Coaches.routes.get(line);
            if (service == null) return null;
            var local = board.atZone(Planner.ZONE);
            var next = service.departures(local.toLocalDate(),calendar).stream()
                    .map(CoachCalendar.Trip::time).filter(t -> t.isAfter(local.toLocalTime()))
                    .findFirst().map(java.time.LocalTime::toString).orElse(null);
            return new CoachConnection(Math.max(0, waitSeconds - Coaches.ENTRY_SECONDS),
                    next, service.airportTable(), service.source());
        }
    }
    record RailConnection(String trainNumber,String type,String fromCode,String toCode,java.time.LocalDate travelDate,
                          int entrySeconds,int exitSeconds,int spareSeconds,String followingDeparture,
                          boolean online,String source,String ticketUrl) {}
    record CoachConnection(int spareSeconds, String followingDeparture, boolean referenceOnly, String source) {}
    record Option(int seconds, int walkMeters, int transfers, Instant arrival, List<Step> steps) {
        @com.fasterxml.jackson.annotation.JsonProperty("taxi")
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        public Taxi.Estimate taxi() { return Taxi.estimate(steps); }

        @com.fasterxml.jackson.annotation.JsonProperty("overnightWaitSeconds")
        public int overnightWaitSeconds() {
            int total=0;
            for (var step:steps) {
                if (step.waitSeconds()<7200) continue;
                var board=step.board().atZone(Planner.ZONE);
                var ready=board.minusSeconds(step.waitSeconds());
                for (var date=ready.toLocalDate(); !date.isAfter(board.toLocalDate()); date=date.plusDays(1)) {
                    var start=date.atStartOfDay(Planner.ZONE);
                    var end=start.plusHours(5);
                    var overlap=java.time.Duration.between(ready.isAfter(start)?ready:start,board.isBefore(end)?board:end);
                    if (overlap.toMinutes()>=60) {total+=step.waitSeconds();break;}
                }
            }
            return total;
        }
    }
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
