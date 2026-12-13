package cn.njtransit;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.*;
import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;
import static cn.njtransit.History.Sample;
import static java.nio.file.StandardOpenOption.*;

final class JsonlStore implements ObservationStore {
    private final ObjectMapper json;
    private final Path file;

    JsonlStore(ObjectMapper json, String path) {
        this.json=json;
        this.file=Path.of(path).toAbsolutePath();
    }

    @Override public void restore(Instant oldest, Consumer<Sample> accept) throws IOException {
        if(!Files.exists(file)) return;
        try(var in=Files.newBufferedReader(file)) {
            int row=0;
            for(String line;(line=in.readLine())!=null;) {
                row++;
                if(line.isBlank()) continue;
                Sample sample;
                try { sample=json.readValue(line,Sample.class); }
                catch(IOException ex) { throw new IOException("观测记录格式错误，行号 "+row,ex); }
                if(History.valid(sample) && !sample.at().isBefore(oldest)) accept.accept(sample);
            }
        }
    }

    @Override public List<Sample> append(List<Sample> batch) throws IOException {
        var lines=new StringBuilder();
        for(var sample:batch) lines.append(json.writeValueAsString(sample)).append('\n');
        Files.createDirectories(file.getParent());
        Files.writeString(file,lines,CREATE,APPEND);
        return batch;
    }
}
