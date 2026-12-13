package cn.njtransit;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;
import static cn.njtransit.History.Sample;

interface ObservationStore extends AutoCloseable {
    void restore(Instant oldest, Consumer<Sample> accept) throws IOException;
    List<Sample> append(List<Sample> batch) throws IOException;
    @Override default void close() {}
}
