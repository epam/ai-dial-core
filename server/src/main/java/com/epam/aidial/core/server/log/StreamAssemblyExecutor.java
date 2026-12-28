package com.epam.aidial.core.server.log;

import com.epam.aidial.core.storage.metrics.LatencyBuckets;
import com.google.common.annotations.VisibleForTesting;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.WorkerExecutor;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.json.JsonObject;

import java.util.concurrent.Callable;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** Isolates CPU-heavy stream assembly from the event loops and the shared virtual-thread scheduler. */
public class StreamAssemblyExecutor {

    private static final AtomicInteger PENDING_TASKS = new AtomicInteger();
    private static final AtomicLong PENDING_BYTES = new AtomicLong();
    private static final Counter REJECTED = Counter.builder("dial_stream_assembly_rejected")
            .description("Stream assemblies skipped because the executor is full or closed")
            .register(Metrics.globalRegistry);
    private static final Timer START_DELAY = Timer.builder("dial_stream_assembly_start_delay")
            .description("Time from submitting an assembly until it starts")
            .serviceLevelObjectives(LatencyBuckets.waitBuckets())
            .register(Metrics.globalRegistry);
    private static final Timer DURATION = Timer.builder("dial_stream_assembly_duration")
            .description("Time spent assembling a streaming response")
            .serviceLevelObjectives(LatencyBuckets.waitBuckets())
            .register(Metrics.globalRegistry);

    static {
        Gauge.builder("dial_stream_assembly_pending_tasks", PENDING_TASKS, AtomicInteger::get)
                .description("Stream assemblies running or waiting to run")
                .register(Metrics.globalRegistry);
        Gauge.builder("dial_stream_assembly_pending_body_bytes", PENDING_BYTES, AtomicLong::get)
                .description("Response body bytes held by stream assemblies running or waiting to run")
                .register(Metrics.globalRegistry);
    }

    private final WorkerExecutor worker;
    private final int maxPendingTasks;
    private final long maxPendingBytes;
    private final AtomicReference<Pending> pending = new AtomicReference<>(new Pending(0, 0, false));
    private final Promise<Void> drained = Promise.promise();

    private record Pending(int tasks, long bytes, boolean closed) {
    }

    public StreamAssemblyExecutor(Vertx vertx, JsonObject settings) {
        this(vertx, settings, Runtime.getRuntime().maxMemory());
    }

    @VisibleForTesting
    StreamAssemblyExecutor(Vertx vertx, JsonObject settings, long maxHeapBytes) {
        int poolSize = settings.getInteger("workerPoolSize", 2);
        maxPendingTasks = settings.getInteger("maxPendingTasks", 32);
        double percent = settings.getDouble("maxPendingBodyHeapPercent", 10.0);
        if (poolSize < 1 || maxPendingTasks < 1 || !Double.isFinite(percent) || percent <= 0 || maxHeapBytes < 1) {
            throw new IllegalArgumentException("Stream assembly limits must be positive and finite");
        }
        maxPendingBytes = Math.max(1, (long) (maxHeapBytes * percent / 100));
        worker = vertx.createSharedWorkerExecutor("dial-stream-assembly", poolSize);
    }

    public Future<String> submit(Buffer body) {
        return submit(body.length(), () -> AnalyticsLogContext.assembleStreamingChatCompletionsResponse(body));
    }

    @VisibleForTesting
    <T> Future<T> submit(long bodyBytes, Callable<T> task) {
        if (!admit(bodyBytes)) {
            REJECTED.increment();
            return Future.failedFuture(new RejectedExecutionException("Stream assembly capacity exceeded or executor closed"));
        }
        PENDING_TASKS.incrementAndGet();
        PENDING_BYTES.addAndGet(bodyBytes);
        AtomicBoolean released = new AtomicBoolean();
        Runnable release = () -> {
            if (released.compareAndSet(false, true)) {
                PENDING_TASKS.decrementAndGet();
                PENDING_BYTES.addAndGet(-bodyBytes);
                release(bodyBytes);
            }
        };
        long submitted = System.nanoTime();
        try {
            Future<T> result = worker.executeBlocking(() -> {
                long start = System.nanoTime();
                START_DELAY.record(start - submitted, TimeUnit.NANOSECONDS);
                try {
                    return task.call();
                } finally {
                    DURATION.record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
                }
            }, false);
            result.onComplete(ignored -> release.run());
            return result;
        } catch (Throwable error) {
            release.run();
            return Future.failedFuture(error);
        }
    }

    private boolean admit(long bytes) {
        if (bytes < 0) {
            throw new IllegalArgumentException("Negative stream body size");
        }
        while (true) {
            Pending current = pending.get();
            // Let one oversized response run when the executor is empty, as the analytics log queue does.
            if (current.closed || current.tasks >= maxPendingTasks
                    || (current.tasks > 0 && (bytes > maxPendingBytes || current.bytes > maxPendingBytes - bytes))) {
                return false;
            }
            if (pending.compareAndSet(current, new Pending(current.tasks + 1, current.bytes + bytes, false))) {
                return true;
            }
        }
    }

    private void release(long bytes) {
        Pending updated = pending.updateAndGet(current -> new Pending(current.tasks - 1, current.bytes - bytes, current.closed));
        if (updated.closed && updated.tasks == 0) {
            drained.tryComplete();
        }
    }

    /** Reject new work and drain accepted assemblies before closing the pool. */
    public Future<Void> close() {
        Pending updated = pending.updateAndGet(current -> new Pending(current.tasks, current.bytes, true));
        if (updated.tasks == 0) {
            drained.tryComplete();
        }
        return drained.future().compose(ignored -> worker.close());
    }
}
