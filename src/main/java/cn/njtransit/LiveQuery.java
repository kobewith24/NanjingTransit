package cn.njtransit;

import java.util.*;
import java.util.concurrent.*;

/** One monotonic deadline for location, routing, arrivals and traffic.
 * Only the caller assembles results, so late tasks cannot modify a returned itinerary. */
final class LiveQuery implements AutoCloseable {
    private final long deadline;
    private final ExecutorService executor;
    private final Set<String> notes;
    private final List<Future<?>> tasks=new ArrayList<>();
    private boolean timedOut;

    LiveQuery(ExecutorService executor, long millis, Set<String> notes) {
        this.executor=executor;
        this.notes=notes;
        deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(millis);
    }

    <T> Future<T> submit(Callable<T> task) {
        if(deadline-System.nanoTime()<=0) {
            timedOut=true;
            return CompletableFuture.failedFuture(new TimeoutException());
        }
        var job=executor.submit(task);
        tasks.add(job);
        return job;
    }

    <T> T await(Future<T> job, String failure) {
        try {
            return job.get(Math.max(0,deadline-System.nanoTime()),TimeUnit.NANOSECONDS);
        } catch(TimeoutException e) {
            timedOut=true;
            job.cancel(true);
        } catch(InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProviderError("查询已中断");
        } catch(ExecutionException e) {
            if(e.getCause() instanceof TimeoutException) timedOut=true;
            else if(e.getCause() instanceof IllegalArgumentException invalid) throw invalid;
            else if(!(e.getCause() instanceof ProviderError)) throw new CompletionException(e.getCause());
        }
        notes.add(failure);
        return null;
    }

    boolean timedOut() { return timedOut; }
    @Override public void close() {
        for(var job:tasks) if(!job.isDone()) job.cancel(true);
    }
}
