package cn.njtransit;

import static cn.njtransit.Model.*;
import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.util.*;
import java.util.zip.GZIPInputStream;
import org.springframework.stereotype.Component;

/** Round-based mixed timetable and frequency candidate search on archived, directed stop sequences. */
@Component
class LocalNetwork {
    record Stop(String name,Point point) {}
    private record Link(int node,int metres) {}
    private record Line(String name,String terminal,Mode mode,String first,String last,int[] ids,int[] distances,int[] times,Trace trace) {}
    private record Trace(List<Point> points,int[] offset,int[] gaps) {}
    record Label(Label before,Leg leg,int seconds,int walked) {}
    private final List<Stop> stops=new ArrayList<>();
    private final List<Line> lines=new ArrayList<>();
    private final List<List<Link>> changes=new ArrayList<>();
    private final int[][] linesAt;
    private final PlaceIndex places;
    private final Map<Long,List<Integer>> grid=new HashMap<>();

    private final FootGraph foot;
    private final Map<Point,Integer> metro=new HashMap<>();
    private final Map<Integer,List<WalkLink>> transfers=new java.util.concurrent.ConcurrentHashMap<>();

    LocalNetwork(ObjectMapper mapper) throws IOException {
        try (var in=new GZIPInputStream(Objects.requireNonNull(getClass().getResourceAsStream("/network/nanjing.json.gz")))) {
            var graph=mapper.readTree(in);
            for(var row:graph.path("stops")) {
                var point=new Point(row.get(1).asDouble(),row.get(2).asDouble());
                var name=row.get(0).asText();
                grid.computeIfAbsent(cell(x(point),y(point)),c->new ArrayList<>()).add(stops.size());
                stops.add(new Stop(name,point));
            }
            Map<Long,List<Point>> tracks=new HashMap<>();
            for(var row:graph.path("busTracks")) {
                var points=new ArrayList<Point>();
                for(var pair:row.get(2)) points.add(new Point(pair.get(0).asDouble(),pair.get(1).asDouble()));
                tracks.put(cell(row.get(0).asInt(),row.get(1).asInt()),points);
            }
            for(var row:graph.path("lines")) {
                int[] ids=mapper.treeToValue(row.get(5),int[].class);
                if(row.get(2).asText().equals("METRO"))for(int id:ids)metro.put(stops.get(id).point,id);
                var time=HubTime.find(row.get(0).asText(),row.get(1).asText());
                boolean override=time!=null && !time.first().isEmpty();
                lines.add(new Line(row.get(0).asText(),row.get(1).asText(),
                        Mode.valueOf(row.get(2).asText()),override?time.first():row.get(3).asText(),override?time.last():row.get(4).asText(),ids,
                        mapper.treeToValue(row.get(6),int[].class),mapper.treeToValue(row.get(7),int[].class),
                        trace(ids,tracks)));
            }
        }
        var regularServices = lines.stream().filter(line -> line.name.equals("地铁S2号线")).toList();
        for (var line : regularServices) lines.add(expressService(line));

        var terminals=new HashMap<String,Integer>();
        for(var trip:Coaches.routes.values()){
            var points=trip.path().stream().map(p->new Point(p[0],p[1])).toList();
            int a=terminals.computeIfAbsent(trip.start(),n->terminal(n,points.getFirst()));
            int b=terminals.computeIfAbsent(trip.end(),n->terminal(n,points.getLast()));
            var path=new Trace(points,new int[]{0,points.size()-1},new int[2]);
            lines.add(new Line(trip.line(),trip.end(),Mode.BUS,"","",new int[]{a,b},new int[]{trip.meters()},
                    new int[]{trip.minutes()*60},path));
        }
        linesAt=indexLines();
        places=new PlaceIndex(stops,metro.keySet(),id->Arrays.stream(linesAt[id])
                .mapToObj(i->Region.bare(lines.get(i).name)).min(String::compareTo).orElse("站点"));
        foot=new FootGraph();
        // Cross-operator platforms often sit on opposite sides of a transport hub.
        for(var stop:stops){
            var links=nearby(stop.point,490);
            links.removeIf(link->link.metres>167 && !(link.metres<355 && (metro.containsKey(stop.point) || metro.containsKey(stops.get(link.node).point))) && Region.operator(stop.name)==Region.operator(stops.get(link.node).name));
            changes.add(links);
        }
        for(int id:terminals.values()){
            for(var link:nearby(stops.get(id).point,750)){
                if(link.node==id || changes.get(id).contains(link))continue;
                changes.get(id).add(link);
                changes.get(link.node).add(new Link(id,link.metres));
            }
        }
    }
    private Line expressService(Line regular) {
        int count = NingmaExpress.STOPS.size();
        int[] ids = new int[count], distances = new int[count - 1], times = new int[count - 1];
        int[] offsets = new int[count], gaps = new int[count];
        int matched = 0, distance = 0, seconds = 0;
        for (int i = 0; i < regular.ids.length; i++) {
            if (i > 0) {
                distance += regular.distances[i - 1];
                seconds += regular.times[i - 1];
            }
            if (!NingmaExpress.STOPS.contains(stops.get(regular.ids[i]).name)) {
                seconds -= 32; // Same dwell allowance used to build the base S2 network.
                continue;
            }
            if (matched > 0) {
                distances[matched - 1] = distance;
                times[matched - 1] = seconds;
            }
            ids[matched] = regular.ids[i];
            offsets[matched] = regular.trace.offset[i];
            gaps[matched] = regular.trace.gaps[i];
            matched++;
            distance = 0;
            seconds = 0;
        }
        if (matched != count) throw new IllegalStateException("S2 express stops do not match base network");
        return new Line(NingmaExpress.LINE, regular.terminal, Mode.METRO, "0600", "2200",
                ids, distances, times, new Trace(regular.trace.points, offsets, gaps));
    }

    private final Set<Integer> coachStops=new HashSet<>();
    private int terminal(String name,Point p){
        int id=stops.size();
        grid.computeIfAbsent(cell(x(p),y(p)),k->new ArrayList<>()).add(id);
        stops.add(new Stop(name,p));
        coachStops.add(id);

        return id;
    }
    // Keep stop indices even at loops and opposite platforms with identical names.
    private Trace trace(int[] ids, Map<Long,List<Point>> tracks) {
        List<Point> points=new ArrayList<>();
        int[] offset=new int[ids.length], gaps=new int[ids.length];
        for(int i=0;i<ids.length;i++) {
            if(i>0) {
                var path=tracks.get(cell(ids[i-1],ids[i]));
                gaps[i]=gaps[i-1];
                if(path==null) gaps[i]++;
                else points.addAll(path);
            }
            offset[i]=points.size();
            points.add(stops.get(ids[i]).point);
        }
        return new Trace(points,offset,gaps);
    }

    record MapStop(String name,double lat,double lng) {}
    List<MapStop> around(double lon,double lat,int radius) {
        if(!Double.isFinite(lon) || !Double.isFinite(lat) || Region.find(new Point(lon,lat),false)==null || radius<1 || radius>2500)
            throw new IllegalArgumentException("地图范围无效");
        return nearby(new Point(lon,lat),radius).stream().limit(300).map(n->stops.get(n.node))
                .map(s->new MapStop(s.name,s.point.lat(),s.point.lng())).distinct().toList();
    }
    private static int x(Point p){return (int)Math.floor(p.lng()*94000/250);}
    private static int y(Point p){return (int)Math.floor(p.lat()*111000/250);}
    private static long cell(int x,int y){return ((long)x<<32)|(y&0xffffffffL);}
    private List<Link> nearby(Point point,int radius) {
        var list=new ArrayList<Link>();
        int cells=(int)Math.ceil(radius/250.0);
        for (int dx=-cells;dx<=cells;dx++) for (int dy=-cells;dy<=cells;dy++) {
            for(int i:grid.getOrDefault(cell(x(point)+dx,y(point)+dy),List.of())) {
                int meters=(int)Math.ceil(FootGraph.distance(point,stops.get(i).point));
                if(meters<=radius) list.add(new Link(i,meters));
            }
        }
        list.sort(Comparator.comparingInt(Link::metres));
        return list;
    }
    // Adjacency lists include loops. BitSet coalesces duplicate visits and preserves tie order.
    private int[][] indexLines() {
        int[] counts=new int[stops.size()];
        for (var line:lines) for(int id:line.ids) counts[id]++;
        int[][] result=new int[counts.length][];
        for(int i=0;i<counts.length;i++) result[i]=new int[counts[i]];
        for(int i=lines.size()-1;i>=0;i--)
            for(int id:lines.get(i).ids) result[id][--counts[id]]=i;
        return result;
    }

    List<String> suggest(String input) { return places.suggest(input); }
    List<PlaceIndex.Suggestion> suggestions(String input) { return places.suggestions(input); }
    boolean requiresLocal(String input) { return places.requiresLocal(input); }

    boolean canResolve(String input) {
        try { resolve(input); return true; }
        catch(IllegalArgumentException unavailable) { return false; }
    }

    boolean crossCityIfKnown(String origin, String destination) {
        try {
            return !Region.require(resolve(origin).point, false)
                    .equals(Region.require(resolve(destination).point, false));
        } catch (IllegalArgumentException unknown) {
            return false;
        }
    }

    private Stop resolve(String name) { return places.resolve(name); }

    private Leg walk(Stop from,int stationA,Stop to,int stationB,int limit,int buffer) {
        double gap=FootGraph.distance(from.point,to.point);
        if ((from.name.equals("禄口机场城际班车点") && to.name.equals("禄口机场"))
                || (to.name.equals("禄口机场城际班车点") && from.name.equals("禄口机场"))) {
            if(limit<500)return null;
            return new Leg(Mode.WALK,"步行",from.name,to.name,"",600,500,0,"","",
                    List.of(from.point,to.point),false,List.of(new Portal(to.point,"机场城际班车区","枢纽内换乘",500)));
        }
        if(gap==0)
            return new Leg(Mode.WALK,"步行",from.name,to.name,"",buffer,0,0,"","",
                    List.of(from.point,to.point),true);
        if(gap>limit+0.5)return null;
        if ((from.name.equals("南京汽车客运南站") && to.name.equals("南京南站") && metro.containsKey(to.point))
                || (to.name.equals("南京汽车客运南站") && from.name.equals("南京南站") && metro.containsKey(from.point))) {
            // The north concourse is not connected in the outdoor foot graph.
            if(limit<400)return null;
            return new Leg(Mode.WALK,"步行",from.name,to.name,"",480,400,0,"","",
                    List.of(from.point,to.point),false,
                    List.of(new Portal(to.point,"南京南站北广场","枢纽内换乘",400)));
        }
        var path=foot.route(from.point,stationA,to.point,stationB,limit);
        if(path==null)return null;
        int seconds=buffer+(int)Math.ceil(path.meters()/1.2);
        return new Leg(Mode.WALK,"步行",from.name,to.name,"",seconds,path.meters(),0,"","",
                path.points(),false,path.portals());
    }
    private record WalkLink(int node,Leg leg) {}
    private List<WalkLink> access(Stop point,int limit,boolean entering,int innerRadius,int radius) {
        return access(point,limit,entering,innerRadius,radius,false);
    }
    private List<WalkLink> access(Stop point,int limit,boolean entering,int innerRadius,int radius,boolean hubsOnly) {
        var result=new ArrayList<WalkLink>();
        int budget=Math.max(limit,50);
        for(var link:nearby(point.point,Math.min(radius,budget+1))){
            if(link.metres<=innerRadius)continue;
            int id=link.node;
            var stop=stops.get(id);
            if(hubsOnly && !metro.containsKey(stop.point) && !coachStops.contains(id))continue;
            var start=entering?point:stop;
            var end=entering?stop:point;
            if(metro.containsKey(stop.point) && FootGraph.distance(point.point,stop.point)<50){
                result.add(new WalkLink(id,new Leg(Mode.WALK,"步行",start.name,end.name,"",0,0,0,"","",
                        List.of(start.point,end.point))));
                continue;
            }
            int endpointId=metro.getOrDefault(point.point,-1);
            var leg=walk(start,entering?endpointId:id,end,entering?id:endpointId,budget,0);
            if(leg==null)continue;
            if(leg.shortAccess())leg=new Leg(Mode.WALK,"步行",leg.from(),leg.to(),"",0,0,0,"","",leg.shape());
            if(leg.meters()<=limit)result.add(new WalkLink(id,leg));
        }
        return result;
    }
    private List<WalkLink> transfers(int id){
        return transfers.computeIfAbsent(id,source->{
            var result=new ArrayList<WalkLink>();
            for(var link:changes.get(source)){
                int dest=link.node;
                var leg=walk(stops.get(source),source,stops.get(dest),dest,coachStops.contains(source)||coachStops.contains(dest)?1200:650,60);
                if(leg!=null)result.add(new WalkLink(dest,leg));
            }
            return result;
        });
    }
    List<Candidate> routes(String origin,String destination,int maxWalk,java.time.Instant departure) {
        return routes(origin,destination,maxWalk,departure,null);
    }
    List<Candidate> routes(String origin,String destination,int maxWalk,java.time.Instant departure, Forecast forecast) {
        return routes(origin,destination,maxWalk,departure,forecast,new LinkedHashSet<>());
    }
    List<Candidate> routes(String origin,String destination,int maxWalk,java.time.Instant departure, Forecast forecast,Set<String> notes) {
        return routes(origin,destination,maxWalk,departure,forecast,notes,"fast");
    }
    List<Candidate> routes(String origin,String destination,int maxWalk,java.time.Instant departure,
                           Forecast forecast,Set<String> notes,String preference) {
        return routes(origin,destination,maxWalk,departure,forecast,notes,preference,Coaches.calendar);
    }
    List<Candidate> routes(String origin,String destination,int maxWalk,java.time.Instant departure,
                           Forecast forecast,Set<String> notes,String preference,CoachCalendar calendar) {
        var a=resolve(origin);var b=resolve(destination);
        boolean regional=!Region.require(a.point,false).equals(Region.require(b.point,false));
        if (regional) calendar.addNote(notes, departure);
        int rounds=regional?9:FootGraph.distance(a.point,b.point)>20000?6:4;
        if(a.point.equals(b.point)) throw new IllegalArgumentException("起点和终点重合");
        var result=new ArrayList<Candidate>();
        var direct=walk(a,metro.getOrDefault(a.point,-1),b,metro.getOrDefault(b.point,-1),maxWalk,0);
        if(direct!=null)result.add(new Candidate(List.of(direct)));
        var access=new ArrayList<WalkLink>();
        var exit=new ArrayList<WalkLink>();
        var unconfirmed = new ArrayList<Candidate>();
        int previous=-1;
        for(int radius:new int[]{1365,2600,5000}){
            if(previous>=maxWalk || previous>0 && !result.isEmpty())break;
            access.addAll(access(a,maxWalk,true,previous,radius));
            exit.addAll(access(b,maxWalk,false,previous,radius));
            if(previous<0 && maxWalk>1365){
                int hubRadius = Math.min(5000,maxWalk);
                access.addAll(access(a,maxWalk,true,1365,hubRadius,true));
                exit.addAll(access(b,maxWalk,false,1365,hubRadius,true));
            }
            previous=radius;
            if(access.isEmpty() || exit.isEmpty())continue;
            for(Mode only:new Mode[]{null,Mode.BUS,Mode.METRO})
                scan(calendar,access,exit,only,0,maxWalk,result,departure,forecast,only==null?rounds:Math.min(rounds,6),regional);
            if(regional)scan(calendar,access,exit,null,0,maxWalk,result,departure,forecast,Math.min(rounds,6),false);
            if(preference.equals("walk"))scan(calendar,access,exit,null,86400,maxWalk,result,departure,forecast,rounds,regional);
            scan(calendar,access,exit,null,3,maxWalk,result,departure,forecast,rounds,regional);
            // Candidate discovery for real-time arrivals cannot displace timetable-backed paths.
            if (forecast == null && Planner.night(departure))
                scan(calendar,access,exit,null,0,maxWalk,unconfirmed,departure,null,rounds,regional,true);
        }
        result.addAll(unconfirmed);
        if(result.isEmpty()){
            if(access.isEmpty() || exit.isEmpty()){
                String side=access.isEmpty()?(exit.isEmpty()?"起点和终点":"起点"):"终点";
                notes.add(side+"附近没有找到符合步行上限的可达站点。可把图钉移到实际出入口或公交站旁，再查询。");
            }else{
                notes.add("两端都能接入站点，但在所选时段、步行上限和换乘范围内未找到通路。");
            }
        }
        return result.stream().distinct().toList();
    }

    // Only compare arrivals at the same exit in the same boarding round.
    // A faster feeder may leave too little walking budget for the final leg.
    static void addArrival(List<Label> front,Label next) {
        for(var old:front)
            if(old.seconds<=next.seconds && old.walked<=next.walked) return;
        front.removeIf(old->next.seconds<=old.seconds && next.walked<=old.walked);
        front.add(next);
    }

    private static long score(Label l,int penalty){return (long)l.seconds+(long)penalty*l.walked;}
    private static void offer(Label[] next,int i,Label value,int penalty) {
        if (next[i]==null || score(value,penalty)<score(next[i],penalty)) next[i]=value;
    }
    private void scan(CoachCalendar calendar,List<WalkLink> access,List<WalkLink> exit,Mode only,int penalty,int limit,List<Candidate> out,java.time.Instant departure,Forecast forecast,int rounds,boolean includeCoaches) {
        scan(calendar,access,exit,only,penalty,limit,out,departure,forecast,rounds,includeCoaches,false);
    }
    private void scan(CoachCalendar calendar,List<WalkLink> access,List<WalkLink> exit,Mode only,int penalty,int limit,List<Candidate> out,java.time.Instant departure,Forecast forecast,int rounds,boolean includeCoaches,boolean probe) {
        var startTime=departure.atZone(Planner.ZONE);
        var serviceDate=startTime.toLocalDate();
        int startSecond=startTime.toLocalTime().toSecondOfDay();
        var exits=new BitSet(stops.size());
        Map<Integer,List<Label>> fronts=new HashMap<>();
        for(var path:exit) {
            exits.set(path.node);
            fronts.computeIfAbsent(path.node,k->new ArrayList<>());
        }
        Label[] ready=new Label[stops.size()], reached=new Label[stops.size()];
        BitSet changed=new BitSet(stops.size()), arrived=new BitSet(stops.size()), active=new BitSet(lines.size());
        for(var n:access) {
            changed.set(n.node);
            offer(ready,n.node,new Label(null,n.leg,n.leg.seconds(),n.leg.meters()),penalty);
        }
        for(int round=0;round<rounds;round++) {
            if(changed.isEmpty()) break;
            active.clear();
            fronts.values().forEach(List::clear);
            for(int id=changed.nextSetBit(0); id>=0; id=changed.nextSetBit(id+1))
                for(int lineId:linesAt[id]) active.set(lineId);
            for(int index=active.nextSetBit(0); index>=0; index=active.nextSetBit(index+1)) {
                var line=lines.get(index);
                boolean coach=Coaches.paid(line.name);
                if(coach && !includeCoaches || only!=null && line.mode!=only) continue;
                var notices = ServiceNotices.on(line.name, serviceDate);
                var schedule = HubTime.on(line.name,line.terminal,serviceDate);
                var ridingNotices = notices;
                String boardFirst="",boardLast="";
                String city=Region.operator(line.name).name();
                Label boarding=null;
                HubTime.Run boardedRun=null;
                int boardSeconds=0, arrivalSeconds=0;
                int defaultWait=line.mode==Mode.METRO?180:360;
                int boardIndex=0,running=0,meters=0,offset=0,startOffset=0;
                for(int i=0;i<line.ids.length;i++) {
                    int id=line.ids[i];
                    if(i>0) offset+=line.times[i-1];
                    if (boarding != null && !ridingNotices.isEmpty() && ridingNotices.stream().anyMatch(n -> n.affects(stops.get(id).name)))
                        boarding = null;
                    if(boarding!=null) {
                        running+=line.times[i-1]; meters+=line.distances[i-1];
                        int ride=boardedRun==null && line.mode==Mode.BUS && RoadProfile.available(city) && !coach && !line.name.equals("扬州·仪征99路")
                                ? Forecast.busSeconds(running,departure.plusSeconds(boardSeconds),city) : running;
                        int seconds=boardedRun==null ? boardSeconds+ride
                                : Math.toIntExact(boardedRun.at(offset).getEpochSecond()-departure.getEpochSecond());
                        arrivalSeconds=seconds;
                        boolean better=reached[id]==null || seconds+(long)penalty*boarding.walked<score(reached[id],penalty);
                        if(better || exits.get(id)) {
                            var leg=new Leg(line.mode,line.name,stops.get(line.ids[boardIndex]).name,stops.get(id).name,
                                    line.terminal,running,meters,defaultWait,
                                    boardFirst,boardLast,
                                    line.trace.points.subList(line.trace.offset[boardIndex],line.trace.offset[i]+1),
                                    line.trace.gaps[i]!=line.trace.gaps[boardIndex],List.of(),startOffset);
                            var arrival=new Label(boarding,leg,seconds,boarding.walked);
                            if(exits.get(id)) addArrival(fronts.get(id),arrival);
                            if(better) {
                                arrived.set(id);
                                reached[id]=arrival;
                            }
                        }
                    }
                    Label here=ready[id];
                    if(i+1==line.ids.length || here==null || sameService(here,line)) continue;
                    int wait=forecast!=null && line.mode==Mode.METRO
                            ? forecast.metroWait(line.name,departure.plusSeconds(here.seconds)) : defaultWait;
                    var readyAt = departure.plusSeconds(here.seconds);
                    int readySecond=startSecond+here.seconds;
                    var day=readySecond<86400?serviceDate:readyAt.atZone(Planner.ZONE).toLocalDate();
                    var table = day.equals(serviceDate) ? schedule : HubTime.on(line.name,line.terminal,day);
                    if (line.mode == Mode.BUS && readySecond%86400 < 6*3600 && !coach) {
                        var operating = HubTime.serviceDay(line.name,line.terminal,readyAt,offset,city,day,table);
                        day = operating.date();
                        table = operating.table();
                    }
                    var rules = day.equals(serviceDate) ? notices : ServiceNotices.on(line.name,day);
                    if (!rules.isEmpty() && rules.stream().anyMatch(n -> n.wholeLine() || n.affects(stops.get(id).name))) continue;
                    if (table != null && table.waitSeconds() < 0) continue;
                    boolean window = table != null && !table.first().isEmpty();
                    String first = shifted(window?table.first():line.first,offset);
                    String last = shifted(window?table.last():line.last,offset);
                    if (line.name.equals(NingmaExpress.LINE))
                        wait = NingmaExpress.waitSeconds(line.terminal, readyAt, first);
                    HubTime.Run nextRun = null;
                    if (line.mode==Mode.BUS) {
                        if (table != null && table.times().length > 0) {
                            nextRun = table.nextRun(readyAt,offset,city,day);
                            if (nextRun==null) continue;
                            wait = Math.toIntExact(nextRun.at(offset).getEpochSecond()-readyAt.getEpochSecond());
                        } else {
                            wait=coach?Coaches.routes.get(line.name).next(readyAt,calendar).seconds():
                                    BorderBus.estimate(line.name,line.terminal,readyAt,wait,first,table).seconds();
                        }
                    }
                    if(wait<0)continue;
                    int proposed=here.seconds+wait;
                    if(boarding!=null && proposed+(long)penalty*here.walked >= arrivalSeconds+(long)penalty*boarding.walked)
                        continue;
                    boolean incomplete = first.isEmpty() || last.isEmpty();
                    boolean canProbe = probe && line.mode==Mode.BUS && incomplete && proposed < 3*3600;
                    if (table!=null && table.times().length==0 && !table.first().isEmpty()
                            && !new HubTime.ServiceDay(day,table).withinWindow(departure.plusSeconds(proposed),offset)) continue;
                    if (!coach && nextRun==null && !canProbe && (!Planner.inService((startSecond+proposed)%86400/60,first,last)
                            || incomplete && (line.name.contains("夜间") || line.name.contains("高峰")))) continue;
                    boarding=here;
                    boardFirst=first;
                    boardLast=last;
                    ridingNotices=rules;
                    boardedRun=nextRun;
                    boardSeconds=proposed;
                    boardIndex=i;
                    running=0;
                    meters=0;
                    startOffset=offset;
                }
            }
            List<Label> finishes=new ArrayList<>();
            for(var n:exit) {
                var last=n.leg;
                for(var best:fronts.get(n.node)) {
                    int totalWalk=best.walked+last.meters();
                    if(totalWalk<=limit) finishes.add(new Label(best,last,best.seconds+last.seconds(),totalWalk));
                }
            }
            finishes.sort(Comparator.comparingLong(l->score(l,penalty)));
            finishes.stream().map(LocalNetwork::candidate).filter(c -> !c.returnsToStop())
                    .limit(forecast==null?2:6).forEach(out::add);
            // A six-ride itinerary via Yizheng can beat a four-ride detour via Zhenjiang.
            if(round+1==rounds) break;
            for(int id=changed.nextSetBit(0);id>=0;id=changed.nextSetBit(id+1)) ready[id]=null;
            changed.clear();
            for(int id=arrived.nextSetBit(0);id>=0;id=arrived.nextSetBit(id+1)) {
                var best=reached[id];
                reached[id]=null;
                for(var n:transfers(id)) {
                    if(best.walked+n.leg.meters()>limit) continue;
                    var transfer=n.leg;
                    int seconds=best.seconds+transfer.seconds(), walked=best.walked+n.leg.meters();
                    if(ready[n.node]!=null && seconds+(long)penalty*walked>=score(ready[n.node],penalty))continue;
                    changed.set(n.node);
                    ready[n.node]=new Label(best,transfer,seconds,walked);
                }
            }
            arrived.clear();
        }
    }
    private static boolean sameService(Label label,Line next) {
        for(var last=label;last!=null;last=last.before) {
            if (last.leg.mode()!=Mode.WALK)
                return last.leg.line().equals(next.name) && (next.mode==Mode.METRO || last.leg.direction().equals(next.terminal));
        }
        return false;
    }
    private static final String[] CLOCKS=java.util.stream.IntStream.range(0,1440)
            .mapToObj(m->Integer.toString(10000+(m/60)*100+m%60).substring(1)).toArray(String[]::new);
    private static String shifted(String raw,int seconds) {
        if (raw.length()!=4 || raw.charAt(0)<'0' || raw.charAt(0)>'9') return "";
        int t=Integer.parseInt(raw);
        int m=(t/100*60+t%100+seconds/60)%1440;
        return CLOCKS[m];
    }
    private static Candidate candidate(Label end) {
        var legs=new ArrayList<Leg>();
        for(var label=end;label!=null;label=label.before) legs.add(label.leg);
        Collections.reverse(legs);
        return new Candidate(List.copyOf(legs));
    }
}
