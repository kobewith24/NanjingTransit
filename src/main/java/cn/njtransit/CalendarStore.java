package cn.njtransit;

import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Readers pin a single calendar from candidate discovery through response assembly. */
@Component
final class CalendarStore {
    private final AtomicReference<CoachCalendar> current=new AtomicReference<>(Coaches.calendar);
    private final Path file;
    private byte[] previous;
    private volatile boolean failed;
    private volatile boolean collectorFailed;

    CalendarStore(@Value("${transit.coachCalendar:data/coach-calendar.tsv}") String path) {
        file=path.isBlank()?null:Path.of(path);
        reload();
    }

    CoachCalendar snapshot() { return current.get(); }
    boolean failed() { return failed || collectorFailed; }

    // Disabled by default. The collector validates all sources and uses os.replace.
    @Scheduled(cron="${transit.refresh-cron:-}",zone="Asia/Shanghai")
    void collect() {
        if(file==null || !file.toAbsolutePath().normalize().equals(Path.of("data/coach-calendar.tsv").toAbsolutePath().normalize()))
            return;
        Process process=null;
        try {
            process=new ProcessBuilder("python","-B","tools/refresh_coach_calendar.py","--local")
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            if(!process.waitFor(240,java.util.concurrent.TimeUnit.SECONDS) || process.exitValue()!=0)
                throw new IOException("采集失败或超时");
            collectorFailed=false;
            reload();
        } catch(InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch(IOException ex) {
            collectorFailed=true;
            org.slf4j.LoggerFactory.getLogger(CalendarStore.class).warn("售票班表采集失败，保留当前数据。{}",ex.getMessage());
        } finally {
            if(process!=null && process.isAlive()) process.destroyForcibly();
        }
    }

    @Scheduled(fixedDelayString="${transit.calendar-poll-ms:60000}")
    synchronized void reload() {
        if(file==null)return;
        try {
            if(!Files.exists(file) && previous==null)return;
            byte[] bytes=Files.readAllBytes(file);
            if(!Arrays.equals(previous,bytes)) {
                try (var reader=new BufferedReader(new InputStreamReader(new ByteArrayInputStream(bytes),StandardCharsets.UTF_8))) {
                    current.set(current.get().withOverlay(reader));
                }
                previous=bytes;
            }
            failed=false;
        } catch(IOException|RuntimeException invalid) {
            if(!failed) org.slf4j.LoggerFactory.getLogger(CalendarStore.class)
                    .warn("本地班表更新失败，继续使用上一份完整班表。{}",invalid.getMessage());
            failed=true;
        }
    }
}
