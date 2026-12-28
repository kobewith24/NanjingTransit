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
    record Label(Label before,Leg leg,int seconds,int walked,boolean usedRail) {
        Label(Label before,Leg leg,int seconds,int walked) {
            this(before,leg,seconds,walked,(before!=null && before.usedRail) || (leg!=null && leg.mode()==Mode.RAIL));
        }
    }
    private final Map<String,Integer> railIds=new HashMap<>();
    private final Map<Integer,RailStation> stations=new HashMap<>();
    private final Map<Point,Integer> railPoints=new HashMap<>();
    private final List<Stop> stops=new ArrayList<>();
    private final List<Line> lines=new ArrayList<>();
    private final List<List<Link>> changes=new ArrayList<>();
    private final int[][] linesAt;
    private final int[][] transferOrigins;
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
        for(var station:RailStation.ALL.values()) {
            int id=stops.size();
            railIds.put(station.code(),id);
            stations.put(id,station);
            railPoints.put(station.point(),id);
            stops.add(new Stop(station.choice(),station.point()));
            grid.computeIfAbsent(cell(x(station.point()),y(station.point())),k->new ArrayList<>()).add(id);
        }
        linesAt=indexLines();
        places=new PlaceIndex(stops,metro.keySet(),id->Arrays.stream(linesAt[id])
                .mapToObj(i->Region.bare(lines.get(i).name)).min(String::compareTo).orElse("站点"));
        foot=new FootGraph();
        // Cross-operator platforms often sit on opposite sides of a transport hub.
        for(var stop:stops){
            if(railPoints.containsKey(stop.point)) {
                changes.add(new ArrayList<>());
                continue;
            }
            var links=nearby(stop.point,490);
            links.removeIf(link->stations.containsKey(link.node));
            links.removeIf(link->link.metres>167 && !(link.metres<355 && (metro.containsKey(stop.point) || metro.containsKey(stops.get(link.node).point))) && Region.operator(stop.name)==Region.operator(stops.get(link.node).name));
            changes.add(links);
        }
        for(int id:terminals.values()){
            for(var link:nearby(stops.get(id).point,750)){
                if(link.node==id || stations.containsKey(link.node) || changes.get(id).contains(link))continue;
                changes.get(id).add(link);
                changes.get(link.node).add(new Link(id,link.metres));
            }
        }
        // No arbitrary jumps across station tracks. Only mapped concourse exits are connected.
        stations.forEach((id,station)->{
            for(var link:nearby(station.point(),600)) {
                int other=link.node;
                if(linesAt[other].length==0 || !station.platforms().contains(stops.get(other).name)) continue;
                changes.get(id).add(link);
                changes.get(other).add(new Link(id,link.metres));
            }
            if(changes.get(id).isEmpty() && !station.platforms().isEmpty())
                throw new IllegalStateException("Unmatched railway interchange "+station.name());
        });
        transferOrigins=indexTransfers();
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
    // Build short workings from existing geometry, including when loading an
    // older mobile pack. Their final stop must never reach the through terminus.
    private void addShortTurns() {
        for (var section:MetroTimetable.SECTIONS) {
            if (lines.stream().anyMatch(l->l.name.equals(section.line()) && l.terminal.equals(section.end())))continue;
            var line=lines.stream().filter(l->l.name.equals(section.line()) && l.terminal.equals(section.through()))
                    .findFirst().orElse(null);
            if (line==null)continue;
            for (int i=1;i<line.ids.length-1;i++) {
                if (!stops.get(line.ids[i]).name.equals(section.end()))continue;
                lines.add(new Line(line.name,section.end(),line.mode,line.first,line.last,
                        Arrays.copyOf(line.ids,i+1),Arrays.copyOf(line.distances,i),Arrays.copyOf(line.times,i),line.trace));
                break;
            }
        }
    }

    // Adjacency lists include loops. BitSet coalesces duplicate visits and preserves tie order.
    private int[][] indexLines() {
        addShortTurns();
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

    RailTimetable.Key railKey(String origin,String destination,java.time.LocalDate date) {
        var from=Region.require(resolve(origin).point,false);
        var to=Region.require(resolve(destination).point,false);
        return new RailTimetable.Key(date,from.name(),to.name());
    }

    boolean crossCityIfKnown(String origin, String destination) {
        try {
            return !Region.require(resolve(origin).point, false)
                    .equals(Region.require(resolve(destination).point, false));
        } catch (IllegalArgumentException unknown) {
            return false;
        }
    }

    boolean sameLocation(String a,String b) { return resolve(a).point.equals(resolve(b).point); }
    private Stop resolve(String name) { return places.resolve(name); }

    private int endpointId(Stop point) {
        return railPoints.getOrDefault(point.point,metro.getOrDefault(point.point,-1));
    }

    private Leg concourse(Stop from,Stop to,int limit,int buffer,RailStation station) {
        int meters=Math.max(100,(int)Math.ceil(FootGraph.distance(from.point,to.point)*1.25));
        if(meters>limit)return null;
        return new Leg(Mode.WALK,"步行",from.name,to.name,"",buffer+(int)Math.ceil(meters/1.2),meters,
                0,"","",List.of(from.point,to.point),true,
                List.of(new Portal(to.point,station.label(),"站区接驳",meters)));
    }

    // An endpoint near a station may enter through a connected bus or metro plaza.
    // The outdoor part uses the directed foot graph. Include both parts in the walk limit.
    private Leg accessRail(Stop from,int stationA,Stop to,int stationB,int limit,int buffer) {
        boolean leaving=stations.containsKey(stationA);
        int id=leaving?stationA:stationB;
        var hub=stations.get(id);
        var other=leaving?to:from;
        if(hub.platforms().contains(other.name) && FootGraph.distance(from.point,to.point)<=600)
            return concourse(from,to,limit,buffer,hub);
        if(stations.containsKey(stationA) && stations.containsKey(stationB))return null;
        Leg best=null;
        for(var gateway:changes.get(id)) {
            var stop=stops.get(gateway.node);
            var inside=leaving?concourse(from,stop,limit,0,hub):concourse(stop,to,limit,0,hub);
            if(inside==null)continue;
            int left=limit-inside.meters();
            if(FootGraph.distance(stop.point,other.point)>left+.5)continue;
            var outside=leaving?walk(stop,gateway.node,to,stationB,left,buffer)
                    :walk(from,stationA,stop,gateway.node,left,buffer);
            if(outside==null)continue;
            var first=leaving?inside:outside;
            var last=leaving?outside:inside;
            int distance=inside.meters()+outside.meters();
            if(best!=null && best.meters()<=distance)continue;
            var path=new ArrayList<>(first.shape());
            path.addAll(last.shape().subList(1,last.shape().size()));
            var portals=new ArrayList<>(first.portals());
            portals.addAll(last.portals());
            best=new Leg(Mode.WALK,"步行",from.name,to.name,"",first.seconds()+last.seconds(),
                    distance,0,"","",List.copyOf(path),true,List.copyOf(portals));
        }
        return best;
    }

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
        if(stations.containsKey(stationA) || stations.containsKey(stationB))
            return accessRail(from,stationA,to,stationB,limit,buffer);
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
    private record WalkLink(int node,Leg leg,TaxiRoads.Link car) {
        WalkLink(int node,Leg leg){this(node,leg,null);}

        Label extend(Label before,java.time.Instant departure) {
            int elapsed=before==null?0:before.seconds;
            int walked=before==null?0:before.walked;
            if(car==null)return new Label(before,leg,elapsed+leg.seconds(),walked+leg.meters());
            var first=car.access();
            var last=car.exit();
            var access=new Label(before,first,elapsed+first.seconds(),walked+first.meters());
            int board=access.seconds+leg.waitEstimate();
            int drive=Taxi.seconds(leg,departure.plusSeconds(board));
            var ride=new Label(access,leg,board+drive,access.walked);
            return new Label(ride,last,ride.seconds+last.seconds(),ride.walked+last.meters());
        }
    }

    // A curb is usable only if the passenger can reach it on foot. For rail
    // stations walk() routes through an existing, mapped interchange entrance.
    private List<TaxiRoads.Curb> curbs(TaxiRoads roads,Stop place,int stopId,boolean pickup,boolean hub,int limit) {
        int radius=hub?900:450;
        var result=new ArrayList<TaxiRoads.Curb>();
        var candidates=new LinkedHashSet<>(roads.nearby(place.point,radius));
        if(hub && stations.containsKey(stopId)) {
            for(var gate:changes.get(stopId))
                candidates.addAll(roads.nearby(stops.get(gate.node).point,160).stream().limit(2).toList());
        }
        int budget=hub?Math.min(1200,limit):Math.min(650,Math.max(limit,50));
        for(int id:candidates) {
            var curb=new Stop(place.name+(pickup?"附近上车点":"附近下车点"),roads.point(id));
            var leg=pickup?walk(place,stopId,curb,-1,budget,hub?60:0)
                    :walk(curb,-1,place,stopId,budget,hub?60:0);
            if(leg==null)continue;
            if(!hub && leg.shortAccess())
                leg=new Leg(Mode.WALK,"步行",leg.from(),leg.to(),"",0,0,0,"","",leg.shape());
            if(leg.meters()<=limit)result.add(new TaxiRoads.Curb(id,leg));
        }
        result.sort(Comparator.comparingInt(c->c.walk().seconds()));
        return result.stream().limit(5).toList();
    }

    // Match the actual, directed walk to the same station, including its
    // concourse. The opposite end's walking distance is known only at finish.
    private List<WalkLink> taxiLinks(Taxi.Request request,Stop point,Set<Integer> hubs,List<WalkLink> walks,
                                     boolean start,int limit) {
        if(!Taxi.allowed(request.mode,start) || hubs.isEmpty())return List.of();
        var roads=TaxiRoads.local();
        if(roads==null)return List.of();
        var city=Region.require(point.point,false);
        var result=new ArrayList<WalkLink>();
        for(int id:hubs) {
            var station=stops.get(id);
            double gap=FootGraph.distance(station.point,point.point);
            if(gap>Taxi.MAX_METERS || !city.equals(Region.find(station.point,false)))continue;
            Integer direct=walks.stream().filter(w->w.node==id).map(w->w.leg.meters()).min(Integer::compare).orElse(null);
            if(direct!=null && direct==0)continue;
            var path=request.find(point.point,id,start,limit,()->{
                var outside=curbs(roads,point,endpointId(point),start,false,limit);
                if(outside.isEmpty())return null;
                var terminal=curbs(roads,station,id,!start,true,limit);
                return roads.route(start?outside:terminal,start?terminal:outside,limit,city.name(),start,direct);
            });
            if(path!=null && (direct==null || direct>path.ride().walking().curbMeters()))
                result.add(new WalkLink(id,path.ride(),path));
        }
        return result;
    }

    private void taxiCandidates(Taxi.Request request,Stop a,Stop b,List<WalkLink> access,List<WalkLink> exit,
                                int limit,List<Candidate> out,java.time.Instant departure,Forecast model,
                                CoachCalendar calendar,RailTimetable rail,boolean coaches) {
        var starts=new TreeSet<Integer>();
        var ends=new TreeSet<Integer>();
        if(coaches) {
            for(int id:coachStops) {
                if(!Region.require(a.point,false).equals(Region.find(stops.get(id).point,false)))continue;
                for(int lineId:linesAt[id]) {
                    var line=lines.get(lineId);
                    if(line.ids[0]!=id || !Coaches.paid(line.name))continue;
                    int destination=line.ids[line.ids.length-1];
                    if(!Region.require(b.point,false).equals(Region.find(stops.get(destination).point,false)))continue;
                    if(Coaches.routes.get(line.name).next(departure,calendar).seconds()<0)continue;
                    starts.add(id);ends.add(destination);
                }
            }
        } else for(var link:rail.links()) {
            starts.add(railIds.get(link.pair().from().code()));
            ends.add(railIds.get(link.pair().to().code()));
        }
        var first=taxiLinks(request,a,starts,access,true,limit);
        var last=taxiLinks(request,b,ends,exit,false,limit);
        // Run separately so faster or lower-walk taxi feeders can never remove
        // the ordinary transit candidates. Each taxi also consumes one ride.
        if(!first.isEmpty() && !exit.isEmpty())
            scan(calendar,first,new Targets(exit),null,0,limit,out,departure,model,8,coaches,false,rail);
        if(!last.isEmpty() && !access.isEmpty())
            scan(calendar,access,new Targets(last),null,0,limit,out,departure,model,8,coaches,false,rail);
        if(!first.isEmpty() && !last.isEmpty())
            scan(calendar,first,new Targets(last),null,0,limit,out,departure,model,1,coaches,false,rail);
    }
    // Ordinary stop discovery tops out at 5 km. A larger user allowance still
    // needs a real sidewalk comparison at each relevant rail/coach terminal.
    private void longerStationWalks(Stop point,boolean entering,int limit,BitSet terminals,List<WalkLink> out) {
        int user=endpointId(point);
        var city=Region.require(point.point,false);
        for(int id=terminals.nextSetBit(0);id>=0;id=terminals.nextSetBit(id+1)) {
            var station=stops.get(id);
            double gap=FootGraph.distance(point.point,station.point);
            if(gap<=5000 || gap>limit+.5 || !city.equals(Region.find(station.point,false)))continue;
            var path=entering?walk(point,user,station,id,limit,0):walk(station,id,point,user,limit,0);
            if(path!=null && path.meters()<=limit)out.add(new WalkLink(id,path));
        }
    }

    private List<WalkLink> access(Stop point,int limit,boolean entering,int innerRadius,int radius,
                                  boolean hubsOnly,BitSet railTerminals) {
        var result=new ArrayList<WalkLink>();
        int budget=Math.max(limit,50);
        for(var link:nearby(point.point,Math.min(radius,budget+1))){
            if(link.metres<=innerRadius)continue;
            int id=link.node;
            var stop=stops.get(id);
            if(stations.containsKey(id) && !railTerminals.get(id))continue;
            if(hubsOnly && !metro.containsKey(stop.point) && !coachStops.contains(id) && !stations.containsKey(id))continue;
            var start=entering?point:stop;
            var end=entering?stop:point;
            // An explicitly selected national railway stop is distinct from its
            // neighbouring metro platform even when their map centres almost coincide.
            if (!railPoints.containsKey(point.point) && (metro.containsKey(stop.point) || stations.containsKey(id))
                    && FootGraph.distance(point.point,stop.point)<50){
                result.add(new WalkLink(id,new Leg(Mode.WALK,"步行",start.name,end.name,"",0,0,0,"","",
                        List.of(start.point,end.point))));
                continue;
            }
            int endpointId=endpointId(point);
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
                var leg=walk(stops.get(source),source,stops.get(dest),dest,coachStops.contains(source)||coachStops.contains(dest)||stations.containsKey(source)||stations.containsKey(dest)?1200:650,60);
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
        return routes(origin,destination,maxWalk,departure,forecast,notes,preference,calendar,RailTimetable.EMPTY,false);
    }
    List<Candidate> routes(String origin,String destination,int maxWalk,java.time.Instant departure,
                           Forecast forecast,Set<String> notes,String preference,CoachCalendar calendar,
                           RailTimetable rail,boolean railOnly) {
        return routes(origin,destination,maxWalk,departure,forecast,notes,preference,calendar,rail,railOnly,new Taxi.Request("off"));
    }
    List<Candidate> routes(String origin,String destination,int maxWalk,java.time.Instant departure,
                           Forecast forecast,Set<String> notes,String preference,CoachCalendar calendar,
                           RailTimetable rail,boolean railOnly,Taxi.Request taxi) {
        if(!rail.links().isEmpty()) {
            rail=new RailTimetable(rail.links().stream().filter(link->link.best(departure)!=null).toList());
            if(rail.links().isEmpty()) notes.add("计入进站预留后，当日已无可赶上的国铁班次。");
        }
        if(railOnly && rail.links().isEmpty())return List.of();
        var a=resolve(origin);var b=resolve(destination);
        boolean regional=!Region.require(a.point,false).equals(Region.require(b.point,false));
        if (regional && !railOnly) calendar.addNote(notes, departure);
        int rounds=regional?9:FootGraph.distance(a.point,b.point)>20000?6:4;
        if(a.point.equals(b.point)) throw new IllegalArgumentException("起点和终点重合");
        var result=new ArrayList<Candidate>();
        var direct=railOnly?null:walk(a,endpointId(a),b,endpointId(b),maxWalk,0);
        if(direct!=null)result.add(new Candidate(List.of(direct)));
        var access=new ArrayList<WalkLink>();
        var exit=new ArrayList<WalkLink>();
        var unconfirmed = new ArrayList<Candidate>();
        var railTerminals=new BitSet();
        for(var link:rail.links()) {
            railTerminals.set(railIds.get(link.pair().from().code()));
            railTerminals.set(railIds.get(link.pair().to().code()));
        }
        int previous=-1;
        for(int radius:new int[]{1365,2600,5000}){
            if(previous>=maxWalk || previous>0 && !result.isEmpty())break;
            access.addAll(access(a,maxWalk,true,previous,radius,false,railTerminals));
            exit.addAll(access(b,maxWalk,false,previous,radius,false,railTerminals));
            if(previous<0 && maxWalk>1365){
                int hubRadius = Math.min(5000,maxWalk);
                access.addAll(access(a,maxWalk,true,1365,hubRadius,true,railTerminals));
                exit.addAll(access(b,maxWalk,false,1365,hubRadius,true,railTerminals));
                if(taxi.enabled() && regional && maxWalk>hubRadius) {
                    var hubs=(BitSet)railTerminals.clone();
                    if(!railOnly)for(int id:coachStops)hubs.set(id);
                    if(Taxi.allowed(taxi.mode,true))longerStationWalks(a,true,maxWalk,hubs,access);
                    if(Taxi.allowed(taxi.mode,false))longerStationWalks(b,false,maxWalk,hubs,exit);
                }
            }
            previous=radius;
            if(access.isEmpty() || exit.isEmpty())continue;
            var targets=new Targets(exit);
            if(!rail.links().isEmpty()) {
                int penalty=preference.equals("walk")?86400:0;
                scan(calendar,access,targets,null,penalty,maxWalk,result,departure,forecast,rounds,false,false,rail);
                if(preference.equals("walk") || result.isEmpty() && maxWalk<3000)
                    scan(calendar,access,targets,null,penalty==0?86400:0,maxWalk,result,departure,forecast,rounds,false,false,rail);
                if(forecast==null && Planner.night(departure))
                    scan(calendar,access,targets,null,0,maxWalk,unconfirmed,departure,null,rounds,false,true,rail);
            }
            if(railOnly)continue;
            for(Mode only:new Mode[]{null,Mode.BUS,Mode.METRO})
                scan(calendar,access,targets,only,0,maxWalk,result,departure,forecast,only==null?rounds:Math.min(rounds,6),regional);
            if(regional)scan(calendar,access,targets,null,0,maxWalk,result,departure,forecast,Math.min(rounds,6),false);
            if(preference.equals("walk"))scan(calendar,access,targets,null,86400,maxWalk,result,departure,forecast,rounds,regional);
            scan(calendar,access,targets,null,3,maxWalk,result,departure,forecast,rounds,regional);
            // Candidate discovery for real-time arrivals cannot displace timetable-backed paths.
            if (forecast == null && Planner.night(departure))
                scan(calendar,access,targets,null,0,maxWalk,unconfirmed,departure,null,rounds,regional,true,RailTimetable.EMPTY);
        }
        result.addAll(unconfirmed);
        if(taxi.enabled() && regional) {
            int ordinary=result.size();
            if(!rail.links().isEmpty())
                taxiCandidates(taxi,a,b,access,exit,maxWalk,result,departure,forecast,calendar,rail,false);
            if(!railOnly)
                taxiCandidates(taxi,a,b,access,exit,maxWalk,result,departure,forecast,calendar,RailTimetable.EMPTY,true);
            if(result.size()>ordinary)notes.add(Taxi.BASIS);
            else notes.add(TaxiRoads.local()==null?"本地驾车路网不可用，仅计算公共交通。":
                    "步行能满足全程上限时优先步行。未找到需要打车且能衔接班次的方案。");
        } else if(taxi.enabled())notes.add("打车仅用于跨市列车或城际客车的站前、站后接驳。同城行程沿用公共交通。");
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

    // Desktop uses possible interchanges. The phone has already packed the
    // directed footpaths. Invert the edges explicitly in either case.
    private int[][] indexTransfers() {
        int[] counts=new int[stops.size()];
        for(int sourceStop=0;sourceStop<counts.length;sourceStop++)
            for(var link:changes.get(sourceStop))counts[link.node]++;
        int[][] incoming=new int[counts.length][];
        for(int i=0;i<counts.length;i++)incoming[i]=new int[counts[i]];
        for(int sourceStop=0;sourceStop<counts.length;sourceStop++)
            for(var link:changes.get(sourceStop))incoming[link.node][--counts[link.node]]=sourceStop;
        return incoming;
    }

    // Optimistic lower bound on the remaining number of rides. Scan the stop
    // sequences backwards, ignoring service hours and walking distances. The
    // forward search still checks actual footpaths, times and remaining budget.
    private record Remaining(int[] board,int[] alight) {}
    private record ScanMode(Mode mode,int rounds,boolean coach,boolean train) {}

    // Preference and live probe passes share the same destination and railway
    // snapshot within a single radius. Do not retain location data across requests.
    private final class Targets {
        final List<WalkLink> exits;
        final Map<ScanMode,Remaining> reach=new HashMap<>();
        Targets(List<WalkLink> exits) { this.exits=exits; }
        Remaining bounds(Mode mode,int rounds,boolean coaches,RailTimetable rail) {
            var key=new ScanMode(mode,rounds,coaches,!rail.links().isEmpty());
            return reach.computeIfAbsent(key,k->remainingRides(exits,mode,rounds,coaches,rail));
        }
    }

    private Remaining remainingRides(List<WalkLink> exits,Mode only,int rounds,
                                     boolean includeCoaches,RailTimetable rail) {
        int[] board=new int[stops.size()],alight=new int[stops.size()];
        Arrays.fill(board,rounds+1);
        Arrays.fill(alight,rounds+1);
        var next=new BitSet(stops.size());
        var linesToScan=new BitSet(lines.size());
        for(var path:exits) {
            alight[path.node]=0;
            next.set(path.node);
        }
        for(int k=1;k<=rounds && !next.isEmpty();k++) {
            linesToScan.clear();
            for(int id=next.nextSetBit(0);id>=0;id=next.nextSetBit(id+1))
                for(int index:linesAt[id])linesToScan.set(index);
            next.clear();
            for(var link:rail.links()) {
                int target=railIds.get(link.pair().to().code());
                if(alight[target]<k)
                    markBoarding(railIds.get(link.pair().from().code()),k,board,alight,next);
            }
            for(int index=linesToScan.nextSetBit(0);index>=0;index=linesToScan.nextSetBit(index+1)) {
                var line=lines.get(index);
                if(only!=null && only!=line.mode || !includeCoaches && Coaches.paid(line.name))continue;
                boolean downstream=false;
                for(int i=line.ids.length-1;i>=0;i--) {
                    int id=line.ids[i];
                    if(downstream)markBoarding(id,k,board,alight,next);
                    if(alight[id]<k)downstream=true;
                }
            }
        }
        return new Remaining(board,alight);
    }

    private void markBoarding(int id,int k,int[] board,int[] alight,BitSet next) {
        if(board[id]<=k)return;
        board[id]=k;
        for(int from:transferOrigins[id]) {
            if(alight[from]<=k)continue;
            alight[from]=k;
            next.set(from);
        }
    }

    private static long score(Label l,int penalty){return (long)l.seconds+(long)penalty*l.walked;}
    // A passenger reaching the same platform a little later may still board the
    // same train and have enough walking allowance left for the destination.
    // Keep these alternatives together through boarding, riding and transferring.
    private static boolean dominates(int t,int w,int otherT,int otherW,int penalty,boolean pareto) {
        return pareto ? t<=otherT && w<=otherW : t+(long)penalty*w<=otherT+(long)penalty*otherW;
    }

    private static final class StopLabels {
        private final List<Label>[] values;
        private final boolean pareto;
        private final int penalty;
        @SuppressWarnings("unchecked")
        StopLabels(int size,boolean pareto,int penalty) {
            values=(List<Label>[])new List<?>[size];
            this.pareto=pareto;
            this.penalty=penalty;
        }
        List<Label> at(int id) { return values[id]==null ? List.of() : values[id]; }
        boolean accepts(int id,int seconds,int walked,boolean rail) {
            var list=values[id];
            if(list!=null) for(int i=0;i<list.size();i++) {
                var old=list.get(i);
                if(old.usedRail==rail && dominates(old.seconds,old.walked,seconds,walked,penalty,pareto))return false;
            }
            return true;
        }
        void put(int id,Label label) {
            var list=values[id];
            if(list==null)list=values[id]=new ArrayList<>(1);
            for(int i=list.size()-1;i>=0;i--) {
                var old=list.get(i);
                if(old.usedRail==label.usedRail && dominates(label.seconds,label.walked,old.seconds,old.walked,penalty,pareto))
                    list.remove(i);
            }
            list.add(label);
        }
        void clear(int id) { values[id].clear(); }
    }

    private static final class Rider {
        final Label source;
        final int index,board,offset,distance;
        final String first,last;
        final HubTime.Run run;
        final List<ServiceNotices.Notice> notices;
        int arrival;
        Rider(Label source,int index,int board,int offset,int distance,String first,String last,
              HubTime.Run run,List<ServiceNotices.Notice> notices) {
            this.source=source;
            this.index=index;
            this.board=this.arrival=board;
            this.offset=offset;
            this.distance=distance;
            this.first=first;
            this.last=last;
            this.run=run;
            this.notices=notices;
        }
    }

    private void scan(CoachCalendar calendar,List<WalkLink> access,Targets targets,Mode only,int penalty,int limit,List<Candidate> out,java.time.Instant departure,Forecast forecast,int rounds,boolean includeCoaches) {
        scan(calendar,access,targets,only,penalty,limit,out,departure,forecast,rounds,includeCoaches,false,RailTimetable.EMPTY);
    }
    private void scan(CoachCalendar calendar,List<WalkLink> access,Targets targets,Mode only,int penalty,int limit,List<Candidate> out,java.time.Instant departure,Forecast forecast,int rounds,boolean includeCoaches,boolean probe,RailTimetable rail) {
        var exit=targets.exits;
        var remainingRides=targets.bounds(only,rounds,includeCoaches,rail);
        boolean railway=!rail.links().isEmpty();
        String originCity=railway?rail.links().getFirst().pair().from().city():"";
        String targetCity=railway?rail.links().getFirst().pair().to().city():"";
        var startTime=departure.atZone(Planner.ZONE);
        var serviceDate=startTime.toLocalDate();
        int startSecond=startTime.toLocalTime().toSecondOfDay();
        var exits=new BitSet(stops.size());
        Map<Integer,List<Label>> fronts=new HashMap<>();
        for(var path:exit) {
            exits.set(path.node);
            fronts.computeIfAbsent(path.node,k->new ArrayList<>());
        }
        boolean pareto=!probe && only==null && (penalty==0 && railway || includeCoaches && (penalty==0 || penalty==86400));
        var ready=new StopLabels(stops.size(),pareto,penalty);
        var reached=new StopLabels(stops.size(),pareto,penalty);
        // A label from a prior round also used fewer rides.
        var previous=pareto?new StopLabels(stops.size(),true,0):null;
        var earlierArrivals=pareto?new StopLabels(stops.size(),true,0):null;
        var riders=new ArrayList<Rider>();
        // For the same train, the least walking and the largest entry margin
        // can come from different feeders. Share the onward scan, then restore
        // the earliest feasible feeder once the total onward walk is known.
        var feeders=new IdentityHashMap<Label,List<Label>>();
        int bestArrival=Integer.MAX_VALUE;
        int lastAccess=railway?latestAccess(rail,departure,bestArrival):Integer.MAX_VALUE;
        BitSet changed=new BitSet(stops.size()), arrived=new BitSet(stops.size()), active=new BitSet(lines.size());
        var atOrigin=new BitSet();
        for(var n:access) {
            if (remainingRides.board[n.node]>rounds)continue;
            var initial=n.extend(null,departure);
            if(railway && stations.containsKey(n.node) && n.leg.meters()==0) atOrigin.set(n.node);
            changed.set(n.node);
            if(ready.accepts(n.node,initial.seconds,initial.walked,false))ready.put(n.node,initial);
        }
        for(int round=0;round<rounds;round++) {
            if(changed.isEmpty()) break;
            int left=rounds-round-1;
            active.clear();
            fronts.values().forEach(List::clear);
            for(int id=changed.nextSetBit(0); id>=0; id=changed.nextSetBit(id+1))
                for(int lineId:linesAt[id]) active.set(lineId);
            for(var link:rail.links()) {
                var pair=link.pair();
                int sourceId=railIds.get(pair.from().code());
                if(round>0 && atOrigin.get(sourceId))continue;
                var choices=ready.at(sourceId);
                var alternatives=choices.size()>1?List.copyOf(choices):List.<Label>of();
                for(var source:choices) {
                    if(source.usedRail)continue;
                    var run=link.best(departure.plusSeconds(source.seconds));
                    if(run==null)continue;
                    int dest=railIds.get(pair.to().code());
                    var leg=railLeg(link,run);
                    int seconds=Math.toIntExact(run.arrival().getEpochSecond()-departure.getEpochSecond()+link.exitSeconds());
                    var label=new Label(source,leg,seconds,source.walked);
                    if(!alternatives.isEmpty())feeders.put(label,alternatives);
                    if(exits.get(dest))addArrival(fronts.get(dest),label);
                    if(reached.accepts(dest,seconds,label.walked,true)) {
                        reached.put(dest,label);
                        arrived.set(dest);
                    }
                }
            }
            for(int index=active.nextSetBit(0); index>=0; index=active.nextSetBit(index+1)) {
                var line=lines.get(index);
                boolean coach=Coaches.paid(line.name);
                if(coach && !includeCoaches || only!=null && line.mode!=only) continue;
                // No later alighting point can reach the destination in time
                // for the remaining rounds. Skip its boarding and timing work.
                int lastStop=line.ids.length-1;
                while(lastStop>0 && remainingRides.alight[line.ids[lastStop]]>left)lastStop--;
                if(lastStop==0)continue;
                var notices = ServiceNotices.on(line.name, serviceDate);
                var schedule = HubTime.on(line.name,line.terminal,serviceDate);
                String city=Region.operator(line.name).name();
                if(railway && !city.equals(originCity) && !city.equals(targetCity))continue;
                int defaultWait=line.mode==Mode.METRO?180:360;
                int meters=0,offset=0;
                boolean profile=line.mode==Mode.BUS && RoadProfile.available(city) && !coach && !line.name.equals("扬州·仪征99路");
                riders.clear();
                for(int i=0;i<=lastStop;i++) {
                    int id=line.ids[i];
                    if(i>0) { offset+=line.times[i-1]; meters+=line.distances[i-1]; }
                    if(line.mode==Mode.METRO && MetroTimetable.passOnly(line.name,stops.get(id).name))continue;
                    for(int k=riders.size()-1;k>=0;k--) {
                        var rider=riders.get(k);
                        if(!rider.notices.isEmpty() && rider.notices.stream().anyMatch(n->n.affects(stops.get(id).name))) {
                            riders.remove(k);
                            continue;
                        }
                        var boarding=rider.source;
                        int running=offset-rider.offset;
                        int ride=rider.run==null && profile
                                ? Forecast.busSeconds(running,departure.plusSeconds(rider.board),city) : running;
                        int seconds=rider.run==null ? rider.board+ride
                                : Math.toIntExact(rider.run.at(offset).getEpochSecond()-departure.getEpochSecond());
                        rider.arrival=seconds;
                        if (remainingRides.alight[id]>left)continue;
                        boolean better=reached.accepts(id,seconds,boarding.walked,boarding.usedRail)
                                && (earlierArrivals==null || earlierArrivals.accepts(id,seconds,boarding.walked,boarding.usedRail));
                        if(better || exits.get(id)) {
                            var leg=new Leg(line.mode,line.name,stops.get(line.ids[rider.index]).name,stops.get(id).name,
                                    line.terminal,running,meters-rider.distance,defaultWait,rider.first,rider.last,
                                    line.trace.points.subList(line.trace.offset[rider.index],line.trace.offset[i]+1),
                                    line.trace.gaps[i]!=line.trace.gaps[rider.index],List.of(),rider.offset);
                            var arrival=new Label(boarding,leg,seconds,boarding.walked);
                            if(exits.get(id)) addArrival(fronts.get(id),arrival);
                            if(better) {
                                arrived.set(id);
                                reached.put(id,arrival);
                            }
                        }
                    }
                    if(i==lastStop || !changed.get(id))continue;
                    boarding: for(var here:ready.at(id)) {
                        if(sameService(here,line))continue;
                        if(railway && !city.equals(here.usedRail?targetCity:originCity))continue;
                        int wait=defaultWait;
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
                        if (line.name.equals(NingmaExpress.LINE)) {
                            wait = NingmaExpress.waitSeconds(line.terminal, readyAt, first);
                        } else if (line.mode==Mode.METRO) {
                            var next=MetroTimetable.next(line.name,line.terminal,stops.get(id).name,readyAt,first,last);
                            if (next==null) continue;
                            wait=Math.toIntExact(next.at().getEpochSecond()-readyAt.getEpochSecond());
                        }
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
                        for(int k=0;k<riders.size();k++) {
                            var old=riders.get(k);
                            if(dominates(old.arrival,old.source.walked,proposed,here.walked,penalty,pareto))
                                continue boarding;
                        }
                        boolean incomplete = first.isEmpty() || last.isEmpty();
                        boolean canProbe = probe && line.mode==Mode.BUS && incomplete && proposed < 3*3600;
                        if (table!=null && table.times().length==0 && !table.first().isEmpty()
                                && !new HubTime.ServiceDay(day,table).withinWindow(departure.plusSeconds(proposed),offset)) continue;
                        if ((line.mode==Mode.BUS || line.name.equals(NingmaExpress.LINE))
                                && !coach && nextRun==null && !canProbe && (!Planner.inService((startSecond+proposed)%86400/60,first,last)
                                || incomplete && (line.name.contains("夜间") || line.name.contains("高峰")))) continue;
                        for(int k=riders.size()-1;k>=0;k--) {
                            var old=riders.get(k);
                            if(dominates(proposed,here.walked,old.arrival,old.source.walked,penalty,pareto))
                                riders.remove(k);
                        }
                        riders.add(new Rider(here,i,proposed,offset,meters,first,last,nextRun,rules));
                    }
                }
            }
            List<Label> finishes=new ArrayList<>();
            for(var n:exit) {
                for(var best:fronts.get(n.node)) {
                    if(railway && !best.usedRail)continue;
                    var finish=n.extend(best,departure);
                    if(finish.walked<=limit)finishes.add(finish);
                }
            }
            finishes.sort(Comparator.comparingLong((Label l)->score(l,penalty)).thenComparingInt(Label::walked));
            int remaining=forecast==null?2:6;
            for(var finish:finishes) {
                var path=candidate(finish);
                if(path.returnsToStop())continue;
                // Keep the faster, walkable template for comparison: a dominated
                // detour must not qualify the same station for a taxi.
                boolean walkable=Taxi.usesCar(path) && !Taxi.needed(path,finish.walked,limit);
                out.add(path);
                if(!feeders.isEmpty())addEarlierFeeder(finish,feeders,limit,out);
                if(walkable)continue;
                if(railway && pareto && forecast!=null && finish.seconds<bestArrival) {
                    bestArrival=finish.seconds;
                    lastAccess=latestAccess(rail,departure,bestArrival);
                }
                if(--remaining==0)break;
            }
            // A six-ride itinerary via Yizheng can beat a four-ride detour via Zhenjiang.
            if(round+1==rounds) break;
            for(int id=changed.nextSetBit(0);id>=0;id=changed.nextSetBit(id+1)){
                if(previous!=null)for(var label:ready.at(id))previous.put(id,label);
                ready.clear(id);
            }
            changed.clear();
            for(int id=arrived.nextSetBit(0);id>=0;id=arrived.nextSetBit(id+1)) {
                var links=transfers(id);
                for(var best:reached.at(id)) {
                    if(earlierArrivals!=null && earlierArrivals.accepts(id,best.seconds,best.walked,best.usedRail))
                        earlierArrivals.put(id,best);
                    for(var n:links) {
                        if(remainingRides.board[n.node]>left)continue;
                        if(stations.containsKey(n.node) && (!railway || best.usedRail))continue;
                        var transfer=n.leg;
                        int walked=best.walked+transfer.meters();
                        if(walked>limit)continue;
                        int seconds=best.seconds+transfer.seconds();
                        if(seconds>(best.usedRail?bestArrival:lastAccess))continue;
                        if(!ready.accepts(n.node,seconds,walked,best.usedRail)
                                || previous!=null && !previous.accepts(n.node,seconds,walked,best.usedRail))continue;
                        changed.set(n.node);
                        ready.put(n.node,new Label(best,transfer,seconds,walked));
                    }
                }
                reached.clear(id);
            }
            arrived.clear();
        }
    }
    private static int latestAccess(RailTimetable rail,java.time.Instant departure,int latest) {
        int seconds=-1;
        for(var link:rail.links())for(var run:link.byArrival()) {
            if(run.arrival().getEpochSecond()+link.exitSeconds()-departure.getEpochSecond()>latest)break;
            seconds=Math.max(seconds,Math.toIntExact(run.departure().getEpochSecond()-departure.getEpochSecond()-link.entrySeconds()));
        }
        return seconds;
    }

    private static void addEarlierFeeder(Label finish,IdentityHashMap<Label,List<Label>> feeders,
                                         int limit,List<Candidate> out) {
        var train=finish;
        while(train!=null && train.leg.mode()!=Mode.RAIL)train=train.before;
        var options=feeders.get(train);
        if(options==null)return;
        var earliest=train.before;
        int budget=limit-(finish.walked-earliest.walked);
        for(var candidate:options)
            if(!candidate.usedRail && candidate.walked<=budget && candidate.seconds<earliest.seconds)
                earliest=candidate;
        if(earliest==train.before)return;
        var suffix=new ArrayList<Leg>();
        for(var p=finish;p!=train.before;p=p.before)suffix.add(p.leg);
        Collections.reverse(suffix);
        var legs=new ArrayList<>(candidate(earliest).legs());
        legs.addAll(suffix);
        var option=new Candidate(List.copyOf(legs));
        if(!option.returnsToStop())out.add(option);
    }

    private static Leg railLeg(RailTimetable.Link link,RailTimetable.Run run) {
        var a=link.pair().from();
        var b=link.pair().to();
        int duration=Math.toIntExact(java.time.Duration.between(run.departure(),run.arrival()).toSeconds());
        var alignment=RailGeometry.between(a,b);
        return new Leg(Mode.RAIL,run.label(),a.label(),b.label(),b.label(),duration,
                alignment.meters(),0,"","",alignment.points(),true,List.of(),-1,link);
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
