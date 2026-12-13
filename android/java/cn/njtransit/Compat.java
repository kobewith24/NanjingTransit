package cn.njtransit;

import com.fasterxml.jackson.annotation.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import java.io.*;
import java.time.*;
import java.util.*;

/** The Android 8 platform supplies java.time but not the Java 9 collection factories. */
final class Compat {
    @SafeVarargs static <T> List<T> list(T... values) {
        return Collections.unmodifiableList(Arrays.asList(values));
    }
    static <T> List<T> copy(Collection<? extends T> values) {
        return Collections.unmodifiableList(new ArrayList<>(values));
    }
    static <K,V> Map<K,V> copyMap(Map<K,V> values) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }
    @SafeVarargs static <T> Set<T> set(T... values) {
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(values)));
    }
    @SuppressWarnings("unchecked")
    static <K,V> Map<K,V> map(Object... values) {
        var dest=new LinkedHashMap<K,V>();
        for(int i=0;i<values.length;i+=2)dest.put((K)values[i],(V)values[i+1]);
        return Collections.unmodifiableMap(dest);
    }
    static <T> List<T> reversed(List<T> original) {
        var dest=new ArrayList<>(original);
        Collections.reverse(dest);
        return dest;
    }
    static <T> T last(List<T> list) { return list.get(list.size()-1); }
    static double clamp(double v,double min,double max) {return Math.max(min,Math.min(v,max));}
    static <T> java.util.concurrent.Future<T> timeout() {
        var f=new java.util.concurrent.CompletableFuture<T>();
        f.completeExceptionally(new java.util.concurrent.TimeoutException());
        return f;
    }

    static ObjectMapper mapper() {
        var dates=new SimpleModule();
        dates.addSerializer(Instant.class,ToStringSerializer.instance);
        dates.addSerializer(LocalDate.class,ToStringSerializer.instance);
        dates.addSerializer(LocalDateTime.class,ToStringSerializer.instance);
        return new ObjectMapper().setVisibility(PropertyAccessor.FIELD,JsonAutoDetect.Visibility.ANY)
                .registerModule(dates);
    }

    // D8 may desugar record constructors. Read the two persisted record types explicitly.
    static Coaches.Service[] coaches(InputStream in) throws IOException {
        var mapper=mapper();
        var records=new ArrayList<Coaches.Service>();
        for(var r:mapper.readTree(in)) {
            var coords=new ArrayList<double[]>();
            for(var p:r.path("path"))coords.add(new double[]{p.get(0).asDouble(),p.get(1).asDouble()});
            records.add(new Coaches.Service(r.path("line").asText(),r.path("start").asText(),r.path("end").asText(),
                    r.path("minutes").asInt(),r.path("meters").asInt(),
                    Arrays.asList(mapper.treeToValue(r.get("times"),String[].class)),
                    Arrays.asList(mapper.treeToValue(r.get("fares"),String[].class)),
                    r.path("day").asText(),coords,r.path("source").asText()));
        }
        return records.toArray(new Coaches.Service[0]);
    }
}
