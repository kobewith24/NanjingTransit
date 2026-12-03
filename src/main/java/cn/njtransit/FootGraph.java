package cn.njtransit;

import static cn.njtransit.Model.*;
import java.io.*;
import java.util.*;
import java.util.zip.GZIPInputStream;

/** Local OSM foot routing. Intersections share node IDs, so overpasses never join by proximity. */
final class FootGraph {
    private record Edge(int a,int b,int direction) {
        boolean forward(){return (direction&1)!=0;}
        boolean backward(){return (direction&2)!=0;}
    }
    private record Exit(Point point,String name,int mode) {}
    private record Snap(Edge edge,Point projection,Portal portal,double connector) {
        boolean canLeave(int id){
            return id==edge.a ? edge.backward() : edge.forward();
        }
        boolean canEnter(int id){
            return id==edge.a ? edge.forward() : edge.backward();
        }
    }
    record Path(List<Point> points,int meters,List<Portal> portals) {}
    private record Visit(int node,double cost,double estimate,Visit prev,Snap start) {}
    private record Finish(Snap start,Visit via,Snap end,double length) {}

    private final Point[] nodes;
    private final int[] head,neighbor,next;
    private final Map<Long,List<Edge>> tiles=new HashMap<>();
    private final Map<Integer,List<Exit>> exits=new HashMap<>();
    private final BitSet isolated=new BitSet();
    private int arcs;
    private final AreaAccess areas=new AreaAccess();

    FootGraph() throws IOException {
        try(var stream=Objects.requireNonNull(getClass().getResourceAsStream("/network/foot.bin.gz"));
            var in=new DataInputStream(new BufferedInputStream(new GZIPInputStream(stream)))) {
            int count=in.readInt(),edges=in.readInt();
            nodes=new Point[count]; head=new int[count];
            Arrays.fill(head,-1);
            neighbor=new int[edges*2]; next=new int[edges*2];
            for(int i=0;i<count;i++)nodes[i]=new Point(in.readInt()/1e6,in.readInt()/1e6);
            int[] components=new int[count];
            Arrays.fill(components,-1);
            for(int i=0;i<edges;i++){
                var e=new Edge(in.readInt(),in.readInt(),in.readUnsignedByte());
                join(components,e.a,e.b);
                if(e.forward())arc(e.a,e.b);
                if(e.backward())arc(e.b,e.a);
                Point a=nodes[e.a], b=nodes[e.b];
                int samples=Math.max(1,(int)Math.ceil(distance(a,b)/65));
                long prev=-1;
                for(int k=0;k<=samples;k++){
                    Point p=interpolate(a,b,k/(double)samples);
                    long tile=tile(p,0,0);
                    if(tile!=prev)tiles.computeIfAbsent(tile,key->new ArrayList<>()).add(e);
                    prev=tile;
                }
            }
            for(int i=0;i<count;i++)
                if(-components[root(components,i)]<32)isolated.set(i);
            int size=in.readInt();
            for(int i=0;i<size;i++){
                int station=in.readInt();
                Point p=new Point(in.readDouble(),in.readDouble());
                int mode=in.readUnsignedByte();
                String name=new String(in.readNBytes(in.readUnsignedShort()),java.nio.charset.StandardCharsets.UTF_8);
                exits.computeIfAbsent(station,k->new ArrayList<>()).add(new Exit(p,name,mode));
            }
        }
    }
    // Negative root values store the size of each weakly connected component.
    private static int root(int[] components,int id){
        if(components[id]<0)return id;
        return components[id]=root(components,components[id]);
    }
    private static void join(int[] components,int left,int right){
        int a=root(components,left), b=root(components,right);
        if(a==b)return;
        if(components[a]>components[b]){
            int swap=a;
            a=b;
            b=swap;
        }
        components[a]+=components[b];
        components[b]=a;
    }
    private void arc(int a,int b){
        neighbor[arcs]=b;
        next[arcs]=head[a];
        head[a]=arcs++;
    }
    static double distance(Point a,Point b){
        return Math.hypot((a.lng()-b.lng())*94400,(a.lat()-b.lat())*111000);
    }
    private static long tile(Point p,int dx,int dy){
        return (((long)(p.lng()*94400/150)+dx)<<32) | ((int)(p.lat()*111000/150)+dy);
    }
    private static Point interpolate(Point a,Point b,double ratio){
        return new Point(a.lng()+ratio*(b.lng()-a.lng()),a.lat()+ratio*(b.lat()-a.lat()));
    }
    private Point project(Edge edge,Point p){
        Point a=nodes[edge.a],b=nodes[edge.b];
        double x=(b.lng()-a.lng())*94400, y=(b.lat()-a.lat())*111000;
        if(x==0 && y==0)return a;
        double dot=(p.lng()-a.lng())*94400*x+(p.lat()-a.lat())*111000*y;
        return interpolate(a,b,Math.clamp(dot/(x*x+y*y),0,1));
    }
    private Snap snap(Point center,Portal portal){
        return snap(center,portal,false);
    }
    private Snap snap(Point center,Portal portal,boolean streetOnly){
        Point p=portal==null?center:portal.point();
        double best=streetOnly?35:100;
        Edge match=null;
        Point projected=null;
        for(int i=-1;i<=1;i++)for(int j=-1;j<=1;j++){
            for(Edge e:tiles.getOrDefault(tile(p,i,j),List.of())){
                if(streetOnly && isolated.get(e.a))continue;
                Point candidate=project(e,p);
                double d=distance(candidate,p);
                if(d<best){best=d;match=e;projected=candidate;}
            }
        }
        return match==null?null:new Snap(match,projected,portal,best+(portal!=null && portal.estimatedMeters()>0 ? portal.estimatedMeters() : distance(center,p)));
    }
    private List<Snap> connections(Point p,int station,boolean leaving){
        if(!exits.containsKey(station)){
            Snap direct=snap(p,null);
            if(direct!=null)return List.of(direct);
            // Only user endpoints can use site estimates. Transfers must stay on the graph.
            if(station>=0)return List.of();
            var options=new ArrayList<Snap>();
            for(var anchor:areas.options(p,leaving)){
                Snap connection=snap(p,anchor);
                if(connection!=null)options.add(connection);
            }
            return options;
        }
        var options=new ArrayList<Snap>();
        for(Exit e:exits.get(station)){
            if((e.mode & (leaving?2:1))==0)continue;
            Snap s=snap(p,new Portal(e.point,e.name,leaving?"出站":"进站"));
            if(s==null)continue;
            options.add(s);
            // Underground stairs may be disconnected from nearby surface ways in OSM.
            if(isolated.get(s.edge.a)){
                Snap street=snap(p,s.portal,true);
                if(street!=null)options.add(street);
            }
        }
        return options;
    }

    // Multi-source A*: all usable station entrances compete on complete door-to-door distance.
    Path route(Point from,int stationA,Point to,int stationB,int limit){
        var starts=connections(from,stationA,true);
        var ends=connections(to,stationB,false);
        if(starts.isEmpty() || ends.isEmpty())return null;
        var queue=new PriorityQueue<Visit>(Comparator.comparingDouble(Visit::estimate));
        var best=new HashMap<Integer,Visit>();
        var targets=new HashMap<Integer,List<Snap>>();
        Finish result=null;
        double bound=limit+0.5;
        for(Snap end:ends){
            for(int id:new int[]{end.edge.a,end.edge.b})
                if(end.canEnter(id) || distance(nodes[id],end.projection)<0.01)
                    targets.computeIfAbsent(id,k->new ArrayList<>()).add(end);
        }
        for(Snap start:starts){
            for(Snap end:ends){
                if(!start.edge.equals(end.edge))continue;
                Point a=nodes[start.edge.a];
                boolean forward=distance(a,start.projection)<=distance(a,end.projection);
                if(!(forward?start.edge.forward():start.edge.backward()))continue;
                double cost=start.connector+end.connector+distance(start.projection,end.projection);
                if(cost<bound){bound=cost;result=new Finish(start,null,end,cost);}
            }
            for(int id:new int[]{start.edge.a,start.edge.b}){
                double partial=distance(start.projection,nodes[id]);
                if(!start.canLeave(id) && partial>=0.01)continue;
                double cost=start.connector+partial;
                if(!best.containsKey(id) || best.get(id).cost>cost){
                    var v=new Visit(id,cost,cost+distance(nodes[id],to),null,start);
                    best.put(id,v);queue.add(v);
                }
            }
        }
        while(!queue.isEmpty()){
            var v=queue.poll();
            if(v.estimate>=bound)break;
            if(best.get(v.node)!=v)continue;
            Point here=nodes[v.node];
            for(Snap end:targets.getOrDefault(v.node,List.of())){
                double cost=v.cost+distance(here,end.projection)+end.connector;
                if(cost<bound){bound=cost;result=new Finish(v.start,v,end,cost);}
            }
            for(int edge=head[v.node];edge!=-1;edge=next[edge]){
                int id=neighbor[edge];
                double cost=v.cost+distance(here,nodes[id]);
                Visit known=best.get(id);
                if(known!=null && known.cost<=cost)continue;
                double estimate=cost+distance(nodes[id],to);
                if(estimate>=bound)continue;
                var n=new Visit(id,cost,estimate,v,v.start);
                best.put(id,n);queue.add(n);
            }
        }
        if(result==null)return null;
        var path=new ArrayList<Point>();
        var portals=new ArrayList<Portal>();
        for(Visit v=result.via;v!=null;v=v.prev)path.add(nodes[v.node]);
        path.add(result.start.projection);
        if(result.start.portal!=null){
            portals.add(result.start.portal);
            path.add(result.start.portal.point());
        }
        path.add(from);
        Collections.reverse(path);
        path.add(result.end.projection);
        if(result.end.portal!=null){
            portals.add(result.end.portal);
            path.add(result.end.portal.point());
        }
        path.add(to);
        return new Path(path,(int)Math.round(result.length),portals);
    }
}
