package cn.njtransit;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.function.Consumer;
import static cn.njtransit.History.Sample;

/** Private JSONL snapshots under the app data directory. A truncated tail is ignored. */
final class PhoneObservations implements ObservationStore {
    private final ObjectMapper json;
    private final File file;
    PhoneObservations(ObjectMapper json,File file){this.json=json; this.file=file;}

    @Override public void restore(Instant oldest,Consumer<Sample> consumer) throws IOException {
        if(file==null || !file.isFile())return;
        try(var reader=new BufferedReader(new InputStreamReader(new FileInputStream(file),StandardCharsets.UTF_8))) {
            for(String line;(line=reader.readLine())!=null;) {
                if(line.trim().isEmpty())continue;
                try {
                    var row=json.readTree(line);
                    var at=Instant.parse(row.path("at").asText());
                    var sample=new Sample(at,row.path("kind").asText(),row.path("line").asText(),
                            row.path("from").asText(),row.path("to").asText(),row.path("direction").asText(),
                            row.path("seconds").asInt(-1));
                    if(History.valid(sample) && !at.isBefore(oldest))consumer.accept(sample);
                } catch(IOException|DateTimeException invalid) { /* Best-effort observations. */ }
            }
        }
    }
    @Override public List<Sample> append(List<Sample> batch) throws IOException {
        if(file==null)return Collections.emptyList();
        try(var out=new BufferedOutputStream(new FileOutputStream(file,true))){
            out.write(10);
            for(var row:batch){out.write(json.writeValueAsBytes(row));out.write(10);}
        }
        return batch;
    }
}
