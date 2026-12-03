package cn.njtransit;

import static cn.njtransit.Model.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** One independent sample per line/stop/direction and ten-minute collection window. */
@Component
class History {
    record Sample(Instant at,String kind,String line,String from,String to,String direction,int seconds) {}
    record Estimate(int seconds,int days,int snapshots) {}
    private final List<Sample> rows=new ArrayList<>();
    private final ObjectMapper json;
    private final Path file;
    History(ObjectMapper json,@Value("${transit.history-file:data/observations.jsonl}") String path) {
        this.json=json; file=Path.of(path);
        if (Files.isRegularFile(file)) {
            try (var lines=Files.lines(file)) {
                lines.filter(s->!s.isBlank()).forEach(s->{
                    try { Sample row=json.readValue(s,Sample.class); if(valid(row)) rows.add(row); }
                    catch(IOException e){ throw new IllegalArgumentException("历史观测文件格式错误",e); }
                });
            } catch(IOException e) {throw new IllegalStateException("无法读取历史观测",e);}
        }
    }
    private static boolean valid(Sample r) {
        return r.at()!=null && Set.of("wait","ride","headway").contains(r.kind()) && r.seconds()>=0 && r.seconds()<=10800
                && r.line()!=null && r.from()!=null && r.to()!=null && r.direction()!=null;
    }
    synchronized void record(Sample sample) {
        if (!valid(sample)) return;
        long bucket=sample.at().getEpochSecond()/600;
        if (rows.stream().anyMatch(r -> r.at().getEpochSecond()/600==bucket && r.kind().equals(sample.kind())
                && r.line().equals(sample.line()) && r.from().equals(sample.from()) && r.to().equals(sample.to())
                && r.direction().equals(sample.direction()))) return;
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Files.writeString(file,json.writeValueAsString(sample)+System.lineSeparator(),StandardOpenOption.CREATE,StandardOpenOption.APPEND);
            rows.add(sample);
        } catch(IOException e){LoggerFactory.getLogger(History.class).warn("无法保存此条交通观测",e);}
    }
    synchronized Optional<Estimate> estimate(String kind,Leg leg,Instant time,Instant cutoff) {
        var at=time.atZone(Planner.ZONE);
        var group=TravelDay.of(at.toLocalDate());
        var oldest=cutoff.minus(Duration.ofDays(group.holiday()?730:180));
        Map<LocalDate,List<Integer>> days=new HashMap<>();
        for (var r : rows) {
            if (!r.at().isBefore(cutoff) || r.at().isBefore(oldest)) continue;
            var stamp=r.at().atZone(Planner.ZONE);
            if (!r.kind().equals(kind) || !r.line().equals(leg.line()) || !r.from().equals(leg.from())
                    || !r.direction().equals(leg.direction()) || (kind.equals("ride") && !r.to().equals(leg.to()))) continue;
            if (stamp.getHour()==at.getHour() && TravelDay.of(stamp.toLocalDate()).sampleGroup().equals(group.sampleGroup()))
                days.computeIfAbsent(stamp.toLocalDate(),d->new ArrayList<>()).add(r.seconds());
        }
        if (days.size()<3) return Optional.empty();
        var perDay=days.values().stream().map(History::median).toList();
        return Optional.of(new Estimate(median(perDay),days.size(),days.values().stream().mapToInt(List::size).sum()));
    }
    private static int median(List<Integer> input) {
        var sorted=input.stream().sorted().toList();
        return (sorted.get((sorted.size()-1)/2)+sorted.get(sorted.size()/2))/2;
    }
}