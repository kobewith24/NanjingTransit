package cn.njtransit;

import java.io.*;
import java.util.*;
import java.util.zip.GZIPInputStream;
import static cn.njtransit.Model.*;

/** Object-free directed edge storage. Only the small explored part of a trip
 * needs search labels. This dataset is not loaded by a public transport query. */
final class TaxiRoads {
    record Curb(int id,Leg walk) {}
    record Link(Leg access,Leg ride,Leg exit) {}
    private record Visit(int id,double elapsed,double distance,double estimate,Visit prev,Curb start) {}
    private record End(Visit last,Curb curb,double total) {}
    private record Nearby(int id,double meters) {}
    private final int[] x,y,head,next,edges,near,chain;
    private static final int GRID=1<<18;
    private static final class Holder {
        static final TaxiRoads INSTANCE=load();
        private static TaxiRoads load() {
            try(var stream=TaxiRoads.class.getResourceAsStream("/network/taxi-roads.bin.gz")) {
                if(stream==null)return null;
                try(var in=new DataInputStream(new BufferedInputStream(new GZIPInputStream(stream,65536),65536))) {
                    return new TaxiRoads(in);
                }
            } catch(IOException ex) {
                return null;
            }
        }
    }
    static TaxiRoads local() { return Holder.INSTANCE; }

    TaxiRoads(DataInputStream in) throws IOException {
        if(in.readInt()!=0x4e4a5431)throw new IOException("Invalid road graph");
        int count=in.readInt(),arcs=in.readInt();
        if(count<1 || count>5_000_000 || arcs<1 || arcs>10_000_000)throw new IOException("Invalid road counts");
        x=new int[count]; y=new int[count]; head=new int[count]; chain=new int[count];
        near=new int[GRID]; next=new int[arcs]; edges=new int[arcs];
        Arrays.fill(head,-1);Arrays.fill(near,-1);
        for(int i=0;i<count;i++) {
            x[i]=in.readInt();y[i]=in.readInt();
            if(in.readBoolean()) {
                int slot=tile(x[i]/2500,y[i]/2500);
                chain[i]=near[slot];near[slot]=i;
            }
        }
        for(int i=0;i<arcs;i++) {
            int a=in.readInt(),b=in.readInt(),speed=in.readUnsignedByte();
            if(a<0 || b<0 || a>=count || b>=count || speed<1 || speed>80)throw new IOException("Invalid road segment");
            edges[i]=(b<<7)|speed;
            next[i]=head[a];head[a]=i;
        }
        if(in.read()!=-1)throw new IOException("Unexpected road data");
    }

    private static int tile(int a,int b) { return ((a*73856093)^(b*19349663))&(GRID-1); }
    Point point(int i) { return new Point(x[i]*1e-6,y[i]*1e-6); }
    private double meters(int i,int j) { return Math.hypot((x[i]-x[j])*.0944,(y[i]-y[j])*.111); }

    List<Integer> nearby(Point p,int radius) {
        int px=(int)Math.round(p.lng()*1e6),py=(int)Math.round(p.lat()*1e6);
        int n=(radius+235)/236;
        var result=new ArrayList<Nearby>();
        for(int i=-n;i<=n;i++)for(int j=-n;j<=n;j++) {
            int slot=tile(px/2500+i,py/2500+j);
            for(int v=near[slot];v!=-1;v=chain[v]) {
                if(x[v]/2500!=px/2500+i || y[v]/2500!=py/2500+j)continue;
                double d=Math.hypot((x[v]-px)*.0944,(y[v]-py)*.111);
                if(d<=radius)result.add(new Nearby(v,d));
            }
        }
        result.sort(Comparator.comparingDouble(Nearby::meters).thenComparingInt(Nearby::id));
        // Don't spend every snap on successive points on the same kerb.
        var choices=new ArrayList<Integer>();
        for(var candidate:result) {
            boolean close=false;
            for(int chosen:choices)if(meters(chosen,candidate.id)<18){close=true;break;}
            if(!close)choices.add(candidate.id);
            if(choices.size()>=16)break;
        }
        return choices;
    }

    Link route(List<Curb> from,List<Curb> to,int limit,String city,boolean start,Integer directMeters) {
        if(from.isEmpty() || to.isEmpty())return null;
        End best=null;
        // Keep the walking constraint exact at both ends. Curbs with a different
        // remaining budget must not suppress each other in a multi-source search.
        int maxExit=to.stream().mapToInt(c->c.walk.meters()).max().orElse(0);
        var shared=new ArrayList<Curb>();
        for(var first:from) {
            if(first.walk.meters()+maxExit<=limit)shared.add(first);
            else {
                var allowed=to.stream().filter(c->first.walk.meters()+c.walk.meters()<=limit).toList();
                if(!allowed.isEmpty())best=search(List.of(first),allowed,best);
            }
        }
        if(!shared.isEmpty())best=search(shared,to,best);
        if(best==null || best.last.distance<=0)return null;
        var shape=new ArrayList<Point>();
        for(var step=best.last;step!=null;step=step.prev)shape.add(point(step.id));
        Collections.reverse(shape);
        var first=best.last.start.walk;
        var last=best.curb.walk;
        int seconds=(int)Math.ceil(best.last.elapsed-first.seconds());
        var car=new Leg(Mode.TAXI,start?Taxi.START:Taxi.END,first.to(),last.from(),city,
                seconds,(int)Math.ceil(best.last.distance),Taxi.PICKUP_SECONDS,"","",List.copyOf(shape),false,
                List.of(),-1,null,new Taxi.Walking(directMeters,first.meters()+last.meters()));
        return new Link(first,car,last);
    }

    private End search(List<Curb> from,List<Curb> to,End best) {
        var targets=new HashMap<Integer,Curb>();
        for(var c:to)targets.put(c.id,c);
        var queue=new PriorityQueue<Visit>(Comparator.comparingDouble(Visit::estimate).thenComparingInt(Visit::id));
        var seen=new HashMap<Integer,Visit>();
        int aim=to.get(0).id;
        double radius=0;
        for(var c:to)radius=Math.max(radius,meters(aim,c.id));
        for(var c:from) {
            double seconds=c.walk.seconds();
            var seed=new Visit(c.id,seconds,0,seconds,null,c);
            seen.put(c.id,seed);queue.add(seed);
        }
        int expanded=0;
        while(!queue.isEmpty() && expanded<160_000) {
            var v=queue.poll();
            if(best!=null && v.estimate>=best.total)break;
            if(seen.get(v.id)!=v)continue;
            expanded++;
            var target=targets.get(v.id);
            if(target!=null && (best==null || v.elapsed+target.walk.seconds()<best.total))
                best=new End(v,target,v.elapsed+target.walk.seconds());
            for(int e=head[v.id];e>=0;e=next[e]) {
                int id=edges[e]>>>7;
                double length=meters(v.id,id);
                double elapsed=v.elapsed+length*3.6/(edges[e]&127);
                var old=seen.get(id);
                if(old!=null && old.elapsed<=elapsed)continue;
                double left=Math.max(0,meters(id,aim)-radius);
                if(v.distance+length+left>Taxi.MAX_METERS)continue;
                double estimate=elapsed+left*3.6/80;
                if(best!=null && estimate>=best.total)continue;
                var visit=new Visit(id,elapsed,v.distance+length,estimate,v,v.start);
                seen.put(id,visit);queue.add(visit);
            }
        }
        return best;
    }
}
