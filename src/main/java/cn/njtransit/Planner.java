package cn.njtransit;

import static cn.njtransit.Model.*;
import java.time.*;
import java.util.*;

final class Planner {
    static final int OPTION_LIMIT=5;

    // Apply gates before merging equivalent trips, preference sorting and the top-five cut.
    record Limits(Instant arriveBy, Integer maxTransfers) {
        static final Limits NONE = new Limits(null, null);
        Limits {
            if (maxTransfers != null && (maxTransfers < 0 || maxTransfers > 20))
                throw new IllegalArgumentException("换乘上限应在 0 到 20 次之间");
        }
        boolean allows(Option option) {
            return (arriveBy == null || !option.arrival().isAfter(arriveBy))
                    && (maxTransfers == null || option.transfers() <= maxTransfers);
        }
        void validate(Instant start) {
            if (arriveBy != null && !arriveBy.isAfter(start))
                throw new IllegalArgumentException("最晚到达时间应晚于出发时间，跨日请注明日期");
        }
    }
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    static List<Option> rank(List<Candidate> candidates, Instant now, Map<BusKey,List<Instant>> arrivals,
                             Map<Leg,Road> roads, int maxWalk, String preference) {
        return rank(candidates,now,arrivals,roads,maxWalk,preference,null,now);
    }
    static List<Option> rank(List<Candidate> candidates,Instant now,Map<BusKey,List<Instant>> arrivals,Map<Leg,Road> roads,
                             int maxWalk,String preference,Forecast forecast,Instant cutoff) {
        return rank(candidates,now,arrivals,roads,maxWalk,preference,forecast,cutoff,false);
    }
    static List<Option> rank(List<Candidate> candidates,Instant now,Map<BusKey,List<Instant>> arrivals,Map<Leg,Road> roads,
                             int maxWalk,String preference,Forecast forecast,Instant cutoff,boolean localRoad) {
        return rank(candidates,now,arrivals,roads,maxWalk,preference,forecast,cutoff,localRoad,Coaches.calendar);
    }

    static List<Option> rank(List<Candidate> candidates,Instant now,Map<BusKey,List<Instant>> arrivals,Map<Leg,Road> roads,
                             int maxWalk,String preference,Forecast forecast,Instant cutoff,boolean localRoad,CoachCalendar calendar) {
        return rank(candidates,now,arrivals,roads,maxWalk,preference,forecast,cutoff,localRoad,calendar,Limits.NONE);
    }

    static List<Option> rank(List<Candidate> candidates,Instant now,Map<BusKey,List<Instant>> arrivals,Map<Leg,Road> roads,
                             int maxWalk,String preference,Forecast forecast,Instant cutoff,boolean localRoad,
                             CoachCalendar calendar, Limits limits) {
        if(candidates.stream().noneMatch(Taxi::usesCar))
            return rankGroup(candidates,now,arrivals,roads,maxWalk,preference,forecast,cutoff,localRoad,calendar,limits);
        var ordinary=rankGroup(candidates.stream().filter(c->!Taxi.usesCar(c)).toList(),now,arrivals,roads,
                maxWalk,preference,forecast,cutoff,localRoad,calendar,limits);
        var mixed=rankGroup(candidates.stream().filter(Taxi::usesCar).toList(),now,arrivals,roads,
                maxWalk,preference,forecast,cutoff,localRoad,calendar,limits);
        if(ordinary.isEmpty())return mixed;
        // Only pay for a real improvement under the requested preference. Keep
        // a public alternative visible even if five faster trains are possible.
        var best=ordinary.getFirst();
        var result=new ArrayList<Option>();
        for(var option:mixed) {
            boolean improves=switch(preference) {
                case "walk" -> option.walkMeters()<best.walkMeters() ||
                        option.walkMeters()==best.walkMeters() && option.seconds()<best.seconds();
                case "transfers" -> option.transfers()<best.transfers() ||
                        option.transfers()==best.transfers() && option.seconds()<best.seconds();
                default -> option.seconds()<best.seconds();
            };
            if(improves && result.size()<OPTION_LIMIT-1)result.add(option);
        }
        result.addAll(ordinary.subList(0,Math.min(ordinary.size(),OPTION_LIMIT-result.size())));
        return List.copyOf(result);
    }

    static List<Option> rankGroup(List<Candidate> candidates,Instant now,Map<BusKey,List<Instant>> arrivals,Map<Leg,Road> roads,
                                   int maxWalk,String preference,Forecast forecast,Instant cutoff,boolean localRoad,
                                   CoachCalendar calendar,Limits limits) {
        Comparator<Option> byTime = Comparator.comparingInt(Option::seconds).thenComparingInt(Option::transfers);
        Comparator<Option> sort = switch (preference) {
            case "walk" -> Comparator.comparingInt(Option::walkMeters).thenComparing(byTime);
            case "transfers" -> Comparator.comparingInt(Option::transfers).thenComparing(byTime);
            default -> byTime.thenComparingInt(Taxi::cost).thenComparingInt(Option::walkMeters);
        };
        Map<String, Option> options = new LinkedHashMap<>();
        Map<String,List<Option>> walkable=new HashMap<>();
        for (Candidate candidate : candidates) {
            boolean withTaxi=Taxi.usesCar(candidate);
            if(withTaxi && !Taxi.valid(candidate))continue;
            // A backup departure can use the same short feeder. Do not force an extra
            // transfer just because it was the first candidate that missed the earlier train.
            int choices=candidate.legs().stream().anyMatch(l->l.mode()==Mode.RAIL)?OPTION_LIMIT:1;
            for(int choice=0;choice<choices;choice++) {
                Option option=evaluate(candidate,now,arrivals,roads,forecast,cutoff,localRoad,calendar,choice);
                if(option==null || option.walkMeters()>maxWalk || !limits.allows(option))continue;
                if(withTaxi && !Taxi.needed(candidate,option.walkMeters(),maxWalk)) {
                    walkable.computeIfAbsent(feederKey(option),k->new ArrayList<>()).add(option);
                    continue;
                }
                String identity=option.steps().stream().map(l->l.mode()+"/"+l.line()+"/"+l.from()+"/"+l.to())
                        .collect(java.util.stream.Collectors.joining("|"));
                options.merge(identity,option,(a,b)->sort.compare(a,b)<=0?a:b);
            }
        }
        // A longer transfer on the opposite side of the same departure must
        // not be used to manufacture a walking-budget overrun.
        if(!walkable.isEmpty())options.values().removeIf(o->o.taxi()!=null &&
                walkable.getOrDefault(feederKey(o),List.of()).stream().anyMatch(better->
                        better.seconds()<=o.seconds() && better.transfers()<=o.transfers()
                        && better.walkMeters()<=o.walkMeters()));
        // A trip that needs the next morning's service should not displace
        // a continuous alternative solely because it saves a walk or a transfer.
        int continuous=options.values().stream().filter(o->o.overnightWaitSeconds()==0)
                .mapToInt(Option::seconds).min().orElse(Integer.MAX_VALUE);
        options.values().removeIf(o->o.seconds()>=continuous && o.overnightWaitSeconds()>0);
        // A detour between the same platforms adds no benefit when a direct ride
        // takes less time with no extra walking. Keep other modes and trade-offs.
        var direct=options.values().stream().filter(o->o.transfers()==0).toList();
        // Present the best feeder for each scheduled trip under the chosen preference.
        var seenTrips=new HashSet<String>();
        // For an identical arrival on the same ticket, avoid walking for half an
        // hour just to spend less time in the station. Count local waits as well
        // so a tiny saving in distance need not introduce another bus change.
        var feeder=preference.equals("fast") ? Comparator.comparingInt(Option::seconds)
                .thenComparingInt(Taxi::cost).thenComparingInt(Planner::accessSeconds).thenComparing(sort) : sort;
        var reference=new EnumMap<Ticket,Option>(Ticket.class);
        for(var option:options.values())reference.merge(ticket(option),option,
                (a,b)->byTime.compare(a,b)<=0?a:b);
        var ordered=options.values().stream()
                .filter(o->preference.equals("walk") && o.walkMeters()<reference.get(ticket(o)).walkMeters()
                        || !detour(o,reference.get(ticket(o)))).filter(o->!redundantTransfer(o,direct)).sorted(feeder)
                .filter(o->ticket(o)==Ticket.NONE || seenTrips.add(tripKey(o))).toList();
        // Keep a cheaper, one-taxi way to catch the same train even when the
        // second taxi would save a few seconds. Drop costly dominated variants.
        return ordered.stream().filter(o->o.taxi()==null || o.taxi().rides()<2 ||
                ordered.stream().noneMatch(alt->alt.taxi()!=null && alt.taxi().rides()==1
                        && alt.seconds()<=o.seconds() && alt.walkMeters()<=o.walkMeters()
                        && alt.transfers()<=o.transfers() && Taxi.cost(alt)<=Taxi.cost(o)))
                .sorted(sort).limit(OPTION_LIMIT).toList();
    }

    private static String feederKey(Option option) {
        return tripKey(option)+(option.taxi().toStation()?"/start":"/end");
    }

    private static String tripKey(Option option) {
        String ticket=option.steps().stream().filter(s->Coaches.paid(s.line()) || s.mode()==Mode.RAIL)
                .map(s->s.line()+s.board()+s.from()+s.to()).reduce("",String::concat);
        var taxi=option.taxi();
        return taxi==null?ticket:ticket+"/"+taxi.rides();
    }

    private static int accessSeconds(Option trip) {
        int seconds=0;
        for (var step:trip.steps()) {
            if (step.mode()==Mode.WALK)
                seconds+=Math.toIntExact(Duration.between(step.board(),step.end()).toSeconds());
            else if (step.railConnection()==null && step.coachConnection()==null)
                seconds+=step.waitSeconds();
        }
        return seconds;
    }

    // Do not reward a large geographic detour for saving a short walk.
    static boolean detour(Option trip,Option fastest){
        if(trip.transfers()<=fastest.transfers() || trip.seconds()-fastest.seconds()<=3600)return false;
        long baseline=fastest.steps().stream().mapToLong(Step::meters).sum();
        long distance=trip.steps().stream().mapToLong(Step::meters).sum();
        return baseline>0 && distance>baseline*1.5;
    }

    private enum Ticket { NONE, COACH, RAIL }
    private static Ticket ticket(Option option) {
        for(var step:option.steps()) {
            if(step.mode()==Mode.RAIL)return Ticket.RAIL;
            if(Coaches.paid(step.line()))return Ticket.COACH;
        }
        return Ticket.NONE;
    }

    private static boolean redundantTransfer(Option trip,List<Option> direct) {
        if(trip.transfers()==0)return false;
        var rides=trip.steps().stream().filter(s->s.mode()!=Mode.WALK).toList();
        Step first=rides.getFirst(),last=rides.getLast();
        if(first.mode()!=last.mode())return false;
        for(var shortcut:direct) {
            if(ticket(shortcut)!=ticket(trip) || shortcut.seconds()>trip.seconds() || shortcut.walkMeters()>trip.walkMeters())continue;
            for(var ride:shortcut.steps())
                if(ride.mode()==first.mode() && (ride.from().equals(first.from()) || samePlatform(ride,first,true))
                        && (ride.to().equals(last.to()) || samePlatform(ride,last,false)))
                    return true;
        }
        return false;
    }

    private static boolean samePlatform(Step a, Step b, boolean from) {
        if (a.shape().isEmpty() || b.shape().isEmpty()) return false;
        return from ? a.shape().getFirst().equals(b.shape().getFirst()) : a.shape().getLast().equals(b.shape().getLast());
    }

    private static Option evaluate(Candidate c, Instant start, Map<BusKey,List<Instant>> arrivals, Map<Leg,Road> roads,Forecast forecast,Instant cutoff,boolean localRoad,CoachCalendar calendar,int railChoice) {
        if (c.legs().isEmpty() || c.returnsToStop()) return null;
        Instant cursor = start;
        List<Step> steps = new ArrayList<>();
        int walked = 0, boardings = 0;
        boolean transit=c.legs().stream().anyMatch(l->l.mode()!=Mode.WALK);
        for (int index=0;index<c.legs().size();index++) {
            Leg leg=c.legs().get(index);
            if(transit && (index==0 || index==c.legs().size()-1) && leg.shortAccess())continue;
            if(leg.mode()==Mode.RAIL) {
                // Feeder ETAs, history and the response-time clock may have changed since the scan.
                var link=leg.rail();
                var run=link.select(cursor,railChoice);
                if(run==null)return null;
                var following=link.following(run);
                var pair=link.pair();
                int wait=Math.toIntExact(Duration.between(cursor,run.departure()).toSeconds());
                var connection=new RailConnection(run.number(),run.type(),pair.from().code(),pair.to().code(),
                        link.day(),link.entrySeconds(),link.exitSeconds(),wait-link.entrySeconds(),
                        following==null?null:following.departure().atZone(ZONE).toLocalTime().toString(),
                        link.online(),link.captured()==null && !link.online() ? "" : RailTimetable.SOURCE,RailTimetable.TICKETS);
                steps.add(new Step(Mode.RAIL,run.label(),leg.from(),leg.to(),leg.direction(),leg.meters(),
                        run.departure(),run.arrival(),wait,link.basis(),(RailGeometry.between(pair.from(),pair.to()).alongTrack()
                        ?"铁路走向按 OSM 轨道示意":"站间直线示意")+" · 余票及正晚点待核实",
                        leg.shape(),true,List.of(),null,connection));
                // Keep the exact train arrival and the additional station exit time distinct.
                var point=pair.to().point();
                cursor=run.arrival().plusSeconds(link.exitSeconds());
                steps.add(new Step(Mode.WALK,"国铁出站",leg.to(),leg.to(),"",0,run.arrival(),cursor,
                        0,"","站内出站时间估算",List.of(point,point),true,List.of()));
                boardings++;
                continue;
            }
            Instant board = cursor;
            Instant observedBoard = null;
            HubTime.Run scheduled = null;
            HubTime service = null;
            HubTime.ServiceDay operating = null;
            if (leg.mode() == Mode.BUS) {
                var date = cursor.atZone(ZONE).toLocalDate();
                String city = Region.operator(leg.line()).name();
                operating = HubTime.serviceDay(leg.line(),leg.direction(),cursor,leg.offsetSeconds(),city,
                        date,HubTime.on(leg.line(),leg.direction(),date));
                service = operating.table();
                if (ServiceNotices.blocksBoarding(leg.line(),leg.from(),leg.to(),operating.date())) return null;
                if (service != null && service.waitSeconds() < 0) return null;
                if (forecast == null) {
                    var feed=arrivals.get(new BusKey(leg.from(),leg.line(),leg.direction()));
                    if (feed!=null && !feed.isEmpty()) {
                        var ready=cursor;
                        observedBoard=feed.stream().filter(t->!t.isBefore(ready)).min(Instant::compareTo).orElse(null);
                        // The feed only lists approaching vehicles. A later, timed run may
                        // still serve the stop when the passenger finishes the transfer.
                        if (observedBoard==null && (leg.offsetSeconds()<0 || service==null || service.times().length==0))
                            return null;
                    }
                }
                if (leg.offsetSeconds() >= 0 && service != null && service.times().length > 0 && observedBoard==null) {
                    scheduled = service.nextRun(cursor,leg.offsetSeconds(),city,operating.date());
                    if (scheduled == null) return null;
                }
            }
            String wait = "", ride = "路线预计";
            int duration = leg.seconds();
            if (leg.mode() == Mode.WALK) {
                walked += leg.meters();
            } else if (leg.mode()==Mode.TAXI) {
                boardings++;
                board=cursor.plusSeconds(leg.waitEstimate());
                duration=Taxi.seconds(leg,board);
                wait="等车预留 5 分钟 · 未叫车";
                ride="本地道路估算 · "+(RoadProfile.available(leg.direction())?leg.direction()+"分时路况":"基础车速")+" · 无实时车况";
            } else if (Coaches.paid(leg.line())) {
                boardings++;
                var next=Coaches.routes.get(leg.line()).next(cursor,calendar);
                if(next.seconds()<0)return null;
                board=cursor.plusSeconds(next.seconds()).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
                wait=next.note();
                ride="道路模型估算车程及走向 · 无实时车况";
            } else if (leg.line().equals(NingmaExpress.LINE)) {
                int waitSeconds = NingmaExpress.waitSeconds(leg.direction(), cursor, leg.first());
                if (waitSeconds < 0) return null;
                boardings++;
                board = cursor.plusSeconds(waitSeconds).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
                wait = "宁马快车 · 两端按公布发车时刻，中途按车程推算";
                ride = "按站距和五站停靠估算";
            } else if (leg.mode()==Mode.METRO && leg.offsetSeconds()>=0) {
                // Recheck the actual platform time after any real-time feeder update.
                var next=MetroTimetable.next(leg.line(),leg.direction(),leg.from(),cursor,leg.first(),leg.last());
                if (next==null) return null;
                var estimate=Forecast.metroEstimate(leg,cursor);
                boardings++;
                board=next.at();
                wait=next.basis().isEmpty()?estimate.waitSource():next.basis();
                ride=estimate.rideSource();
            } else if (scheduled != null) {
                boardings++;
                board = scheduled.at(leg.offsetSeconds());
                duration = Math.toIntExact(Duration.between(board, scheduled.at(leg.offsetSeconds()+leg.seconds())).toSeconds());
                wait = scheduled.source();
                ride = RoadProfile.available(scheduled.city()) ? "按同一班车始发时刻和沿途分时路况估算" : "按同一班车始发时刻和基础车程估算";
            } else if (forecast!=null) {
                boardings++;
                var predicted=forecast.estimate(leg,cursor,cutoff,service);
                if(predicted.waitSeconds()<0)return null;
                wait=predicted.waitSource(); ride=predicted.rideSource();
                board=cursor.plusSeconds(predicted.waitSeconds()); duration=predicted.rideSeconds();
                if (!inService(board,leg.first(),leg.last())) return null;
            } else {
                boardings++;
                if (observedBoard != null) {
                    board = observedBoard;
                    wait = "到站预报";
                } else {
                    var estimate=BorderBus.estimate(leg.line(),leg.direction(),cursor,leg.waitEstimate(),leg.first(),service);
                    if(estimate.seconds()<0)return null;
                    board=cursor.plusSeconds(estimate.seconds());
                    wait=estimate.note();
                }
                boolean knownWindow = validClock(leg.first()) && validClock(leg.last());
                if ((knownWindow || observedBoard == null) && !inService(board, leg.first(), leg.last())) return null;
                Road traffic = roads.get(leg);
                if (traffic != null) { duration = traffic.seconds(); ride = traffic.source(); }
                else if(localRoad && leg.mode()==Mode.BUS && !leg.line().equals("扬州·仪征99路")){
                    String city=Region.operator(leg.line()).name();
                    if(RoadProfile.available(city)){
                        duration=Forecast.busSeconds(duration,board,city);
                        ride=city+"历史分时路况估算 · 无实时路速";
                    }else ride="基础车程 · 缺少分时路速";
                }
            }
            if(leg.mode()==Mode.BUS && !Coaches.paid(leg.line()) && (leg.first().isBlank() || leg.last().isBlank())
                    && !wait.equals("到站预报"))ride+=" · 首末班待核实";
            if(leg.line().equals("扬州·仪征99路") && duration==leg.seconds())ride="参考 2025 年单次乘车记录 · 分段和反向估算";
            if (operating != null && !operating.withinWindow(board,leg.offsetSeconds())) return null;
            Instant end = board.plusSeconds(duration);
            int waiting=Math.toIntExact(Duration.between(cursor,board).toSeconds());
            steps.add(new Step(leg.mode(), leg.line(), leg.from(), leg.to(), leg.direction(), leg.meters(),
                    board, end, waiting, wait, ride, leg.shape(), leg.schematic(),leg.portals(),
                    Step.connection(leg.line(),board,waiting,calendar),null));
            cursor = end;
        }
        return new Option(Math.toIntExact(Duration.between(start,cursor).toSeconds()), walked,
                Math.max(0,boardings-1),cursor,List.copyOf(steps));
    }

    static boolean inService(Instant at, String first, String last) {
        return inService(at.atZone(ZONE).toLocalTime().toSecondOfDay()/60,first,last);
    }

    static boolean inService(int m,String first,String last) {
        boolean hasFirst = validClock(first), hasLast = validClock(last);
        if (!hasFirst || !hasLast)
            return m>=360 && m<1260 && (!hasFirst || m >= minute(first)) && (!hasLast || m <= minute(last));
        int a = minute(first), b = minute(last);
        if (a == b) return m == a % 1440;
        if (b >= 1440) return m >= a || m <= b-1440;
        return a < b ? m >= a && m <= b : m >= a || m <= b;
    }
    static boolean validClock(String value) {
        if (value==null) return false;
        int n=value.length();
        if(n!=4 && (n!=5 || value.charAt(2)!=':'))return false;
        return digit(value.charAt(0),'2') && digit(value.charAt(1),'9')
                && digit(value.charAt(n-2),'5') && digit(value.charAt(n-1),'9');
    }
    private static boolean digit(char c,char maximum) {
        return c>='0' && c<=maximum;
    }
    static boolean night(Instant at) {
        int hour = at.atZone(ZONE).getHour();
        return hour >= 21 || hour < 6;
    }
    private static int minute(String value) {
        int n = Integer.parseInt(value.replace(":",""));
        return n / 100 * 60 + n % 100;
    }
}
