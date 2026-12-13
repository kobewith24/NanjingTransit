package cn.njtransit;

import static cn.njtransit.Model.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.GZIPOutputStream;

/** Desktop build tool. Runs the existing network loader and transfer A* once, outside the phone. */
public final class Pack {
    private final Path output;
    private DataOutputStream geometry;

    private Pack(Path output) { this.output = output; }

    private DataOutputStream file(String name) throws IOException {
        return new DataOutputStream(new BufferedOutputStream(
                new GZIPOutputStream(Files.newOutputStream(output.resolve(name+".gz")), 65536), 262144));
    }

    private static void point(DataOutputStream out, Point p) throws IOException {
        out.writeInt((int)Math.round(p.lng()*1e6));
        out.writeInt((int)Math.round(p.lat()*1e6));
    }

    private void path(DataOutputStream out, List<Point> ps) throws IOException {
        out.writeInt(geometry.size());
        out.writeInt(ps.size());
        for (Point p : ps) point(geometry,p);
    }

    private static void ints(DataOutputStream out, int[] values) throws IOException {
        out.writeInt(values.length);
        for (int value:values) out.writeInt(value);
    }

    private void foot(FootGraph graph, DataOutputStream main) throws IOException {
        try (var out=file("foot")) {
            out.writeInt(0x4e4a4601);
            out.writeInt(graph.nodes.length);
            out.writeInt(graph.arcs);
            out.writeInt(graph.tiles.size());
            for(int i=0;i<graph.nodes.length;i++) {
                point(out,graph.nodes[i]);
                out.writeInt(graph.head[i]);
            }
            for(int i=0;i<graph.arcs;i++) {
                out.writeInt(graph.neighbor[i]);
                out.writeInt(graph.next[i]);
            }
            long[] keys=graph.tiles.keySet().stream().mapToLong(Long::longValue).sorted().toArray();
            int offset=0;
            for(long key:keys) {
                int size=graph.tiles.get(key).size();
                out.writeLong(key);
                out.writeInt(offset);
                out.writeInt(size);
                offset+=size;
            }
            for(long key:keys) for(var edge:graph.tiles.get(key)) {
                out.writeInt((edge.a()<<2) | edge.direction());
                out.writeInt(edge.b());
            }
        }
        byte[] isolated=graph.isolated.toByteArray();
        main.writeInt(isolated.length);
        main.write(isolated);
        main.writeInt(graph.exits.size());
        for(var id:new TreeSet<>(graph.exits.keySet())) {
            main.writeInt(id);
            main.writeInt(graph.exits.get(id).size());
            for(var exit:graph.exits.get(id)) {
                point(main,exit.point());
                main.writeUTF(exit.name());
                main.writeInt(exit.mode());
            }
        }
    }

    private void run() throws IOException {
        Files.createDirectories(output);
        var net=new LocalNetwork(new ObjectMapper());
        System.out.println("Stops "+net.stops.size()+", lines "+net.lines.size()+", pedestrian vertices "+net.foot.nodes.length);
        try(var main=file("network");var shapes=file("shapes")) {
            geometry=shapes;
            main.writeInt(0x4e4a5401);
            main.writeInt(net.stops.size());
            for(int i=0;i<net.stops.size();i++) {
                var stop=net.stops.get(i);
                main.writeUTF(stop.name());
                point(main,stop.point());
                main.writeBoolean(net.metro.getOrDefault(stop.point(),-1)==i);
                main.writeBoolean(net.coachStops.contains(i));
                var station=net.stations.get(i);
                main.writeUTF(station==null?"":station.code());
                if(station!=null) {
                    main.writeInt(net.changes.get(i).size());
                    for(var connection:net.changes.get(i)) {
                        main.writeInt(connection.node());
                        main.writeInt(connection.metres());
                    }
                }
            }
            main.writeInt(net.lines.size());
            for(var line:net.lines) {
                for(var name:List.of(line.name(),line.terminal(),line.mode().name(),line.first(),line.last()))
                    main.writeUTF(name);
                ints(main,line.ids());
                ints(main,line.distances());
                ints(main,line.times());
                path(main,line.trace().points());
                ints(main,line.trace().offset());
                ints(main,line.trace().gaps());
            }
            int links=0;
            for(int i=0;i<net.stops.size();i++) {
                var paths=net.transfers(i);
                main.writeInt(paths.size());
                links+=paths.size();
                for(var p:paths) {
                    var leg=p.leg();
                    main.writeInt(p.node());
                    main.writeInt(leg.seconds());
                    main.writeInt(leg.meters());
                    main.writeBoolean(leg.schematic());
                    path(main,leg.shape());
                    main.writeInt(leg.portals().size());
                    for(var portal:leg.portals()) {
                        point(main,portal.point());
                        main.writeUTF(portal.name());
                        main.writeUTF(portal.action());
                        main.writeInt(portal.estimatedMeters());
                    }
                }
                net.transfers.remove(i);
            }
            System.out.println("Precomputed directed transfers "+links);
            foot(net.foot,main);
        }
    }

    public static void main(String[] args) throws IOException {
        new Pack(Path.of(args[0])).run();
    }
}
