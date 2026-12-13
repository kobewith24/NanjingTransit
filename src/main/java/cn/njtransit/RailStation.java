package cn.njtransit;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static cn.njtransit.Model.Point;

/** A 12306 telecode identifies a railway station, never a whole interchange or a city. */
record RailStation(String code,String city,String name,Point point,Set<String> platforms) {
    static final Map<String,String> CITY_CODES=Map.of(
            "南京","NJH","扬州","YLH","镇江","ZJH","常州","CZH",
            "滁州","CXH","马鞍山","OMH","宣城","ECH");
    static final Map<String,RailStation> ALL=read();

    String label() { return name+"站"; }
    String choice() { return label()+"（国铁）"; }

    private static Map<String,RailStation> read() {
        var stations=new LinkedHashMap<String,RailStation>();
        try(var in=RailStation.class.getResourceAsStream("/network/rail-stations.tsv");
            var reader=new BufferedReader(new InputStreamReader(Objects.requireNonNull(in),StandardCharsets.UTF_8))) {
            reader.readLine();
            for(String row;(row=reader.readLine())!=null;) {
                String[] f=row.split("\t",-1);
                if(f.length!=7 || !CITY_CODES.containsKey(f[1]))throw new IOException("Unknown rail station: "+row);
                var p=Point.parse(f[3]+","+f[4]);
                if(!Region.require(p,false).name().equals(f[1]))throw new IOException("Rail station city mismatch: "+f[0]);
                var station=new RailStation(f[0],f[1],f[2],p,f[6].equals("-")?Set.of():Set.of(f[6].split("\\|")));
                if(stations.put(station.code,station)!=null)throw new IOException("Duplicate rail station: "+f[0]);
            }
        } catch(IOException ex) { throw new UncheckedIOException(ex); }
        return Collections.unmodifiableMap(stations);
    }
}
