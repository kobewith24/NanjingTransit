package cn.njtransit;

import cn.njtransit.LocalNetwork.Stop;
import cn.njtransit.Model.Point;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.IntFunction;

/** Built once, before requests are served. A display hint is not a stop identifier. */
final class PlaceIndex {
    record Suggestion(String label,String id) {}
    private record Entry(String label,String normalized) {}
    private final Map<String,Point> places=new HashMap<>();
    private final Map<String,List<String>> aliases=new HashMap<>();
    private final Map<String,String> refs=new HashMap<>();
    private final Map<String,Stop> stations=new HashMap<>();
    private final Map<String,List<String>> choices=new HashMap<>();
    private final List<Entry> search=new ArrayList<>();

    PlaceIndex(List<Stop> stops,Set<Point> metro,IntFunction<String> lineHint) {
        Map<String,List<Integer>> groups=new HashMap<>();
        for(int i=0;i<stops.size();i++)
            groups.computeIfAbsent(stops.get(i).name(),k->new ArrayList<>()).add(i);
        groups.forEach((name,ids)->{
            if(ids.size()==1) {
                places.put(name,stops.get(ids.getFirst()).point());
                return;
            }
            // Keep the existing 林场 metro shortcut and allow choosing the two other stops.
            var rail=ids.stream().filter(i->metro.contains(stops.get(i).point())).toList();
            int primary=rail.isEmpty()?ids.getFirst():rail.getFirst();
            Point point=stops.get(primary).point();
            if(ids.stream().allMatch(i->FootGraph.distance(point,stops.get(i).point())<=400)
                    || (name.equals("林场") && rail.size()==1)) places.put(name,point);

            var labels=new TreeMap<String,List<Integer>>();
            for(int id:ids)
                labels.computeIfAbsent(name+"（"+lineHint.apply(id)+"）",k->new ArrayList<>()).add(id);
            labels.forEach((label,matches)->{
                for(int i:matches) {
                    var stop=stops.get(i);
                    String key=label;
                    if(matches.size()>1 || groups.containsKey(label))key+=" ["+stop.point().coord()+"]";
                    var ref="stop:"+UUID.nameUUIDFromBytes((name+"|"+stop.point().coord()).getBytes(StandardCharsets.UTF_8));
                    refs.put(key,ref);
                    stations.put(ref,stop);
                    choices.computeIfAbsent(normalize(name),k->new ArrayList<>()).add(key);
                    places.put(key,stop.point());
                }
            });
        });
        places.put("扬州市图书馆",new Point(119.36677,32.39417));
        places.put("扬州·宝能睿城（63路）",new Point(119.362207,32.455943));
        places.put("扬州·宝能睿城",new Point(119.20328,32.28347));
        places.put("南京城墙景区售票处（玄武门）",new Point(118.78219,32.07291));
        places.put("南京城墙景区售票处（台城）",new Point(118.79145,32.06445));
        places.put("总统府",new Point(118.7907,32.0452));
        for(var station:RailStation.ALL.values()) {
            places.put(station.choice(),station.point());
            places.putIfAbsent(station.label(),station.point());
            places.putIfAbsent(station.city()+"·"+station.label(),station.point());
        }
        places.forEach((label,point)->{
            String normalized=normalize(label);
            search.add(new Entry(label,normalized));
            aliases.computeIfAbsent(normalized,k->new ArrayList<>()).add(label);
            var bare=Region.bare(label);
            if(!bare.equals(label))aliases.computeIfAbsent(normalize(bare),k->new ArrayList<>()).add(label);
        });
        search.sort(Comparator.comparingInt((Entry e)->e.label.length()).thenComparing(Entry::label));
    }

    private static String normalize(String text) {
        return text.replace("·","").replace(" ","");
    }

    List<String> suggest(String input) {
        if(input.isBlank() || input.length()>80)return List.of();
        String q=normalize(input);
        if(q.startsWith("南京") && q.length()>2 && choices.containsKey(q.substring(2)))q=q.substring(2);
        if(q.isBlank())return List.of();
        var result=new LinkedHashSet<String>();
        if(places.containsKey(input))result.add(input);
        result.addAll(choices.getOrDefault(q,List.of()));
        for(var entry:search) {
            if(result.size()>=15)break;
            if(entry.normalized.contains(q))result.add(entry.label);
        }
        return result.stream().limit(15).toList();
    }

    List<Suggestion> suggestions(String input) {
        return suggest(input).stream().map(label->new Suggestion(label,refs.getOrDefault(label,label))).toList();
    }

    boolean requiresLocal(String input) {
        String label=input.startsWith("南京·")?input.substring(3):input;
        return label.endsWith("（国铁）") || input.startsWith("wgs:") || input.startsWith("stop:") || refs.containsKey(label)
                || (!places.containsKey(label) && choices.containsKey(normalize(label)));
    }

    Stop resolve(String name) {
        if(name.startsWith("stop:")) {
            Stop stop=stations.get(name);
            if(stop==null)throw new IllegalArgumentException("站点已变更，请重新选择");
            return stop;
        }
        if(name.startsWith("wgs:")) {
            var p=Point.parse(name.substring(4));
            Region.require(p,false);
            return new Stop("地图选点",p);
        }
        if(name.endsWith("附近") && !places.containsKey(name))name=name.substring(0,name.length()-2);
        if(name.equals("南京城墙景区售票处"))name+="（玄武门）";
        if(name.startsWith("南京·"))name=name.substring(3);
        if(!places.containsKey(name)) {
            String q=normalize(name);
            var matches=new LinkedHashSet<>(aliases.getOrDefault(q,List.of()));
            if(q.endsWith("站"))matches.addAll(aliases.getOrDefault(q.substring(0,q.length()-1),List.of()));
            if(matches.size()>1 || matches.isEmpty() && choices.containsKey(q))
                throw new IllegalArgumentException("「"+name+"」有同名站点，请从输入建议中选择标有线路的站点，或在地图选点");
            if(matches.size()==1)name=matches.getFirst();
        }
        if(refs.containsKey(name))return stations.get(refs.get(name));
        if(places.containsKey(name))return new Stop(name,places.get(name));
        throw new IllegalArgumentException("本地线网找不到「"+name+"」，请在地图上点选其位置。");
    }
}
