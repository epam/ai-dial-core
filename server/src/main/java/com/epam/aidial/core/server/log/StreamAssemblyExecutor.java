package com.epam.aidial.core.server.log;

import com.epam.aidial.core.storage.metrics.LatencyBuckets;
import com.google.common.annotations.VisibleForTesting;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import io.vertx.core.AsyncResult;
import io.vertx.core.Context;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.WorkerExecutor;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.json.JsonObject;
import lombok.extern.slf4j.Slf4j;

import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import javax.annotation.Nullable;

/** Isolates CPU-heavy stream assembly from the event loops and the shared virtual-thread scheduler. */
@Slf4j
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
                .description("Request and response body bytes held by stream assemblies running or waiting to run")
                .register(Metrics.globalRegistry);
    }

    private final Vertx vertx;
    private final WorkerExecutor worker;
    private final int maxPendingTasks;
    private final long maxPendingBytes;
    private final AtomicReference<Pending> pending = new AtomicReference<>(new Pending(0, 0, false));
    private final Promise<Void> drained = Promise.promise();
    private final Promise<Void> closed = Promise.promise();
    private final AtomicBoolean closeStarted = new AtomicBoolean();
    private final Set<Assembly<?>> assemblies = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean aborting = new AtomicBoolean();
    private final AtomicBoolean overloaded = new AtomicBoolean();

    private record Pending(int tasks, long bytes, boolean closed) {
    }

    public StreamAssemblyExecutor(Vertx vertx, JsonObject settings) {
        this(vertx, settings, Runtime.getRuntime().maxMemory());
    }

    @VisibleForTesting
    StreamAssemblyExecutor(Vertx vertx, JsonObject settings, long maxHeapBytes) {
        this.vertx = vertx;
        Integer configuredPoolSize = settings.getInteger("workerPoolSize");
        int poolSize = configuredPoolSize == null ? Math.max(2, Runtime.getRuntime().availableProcessors() / 2) : configuredPoolSize;
        Integer configuredMaxTasks = settings.getInteger("maxPendingTasks");
        maxPendingTasks = configuredMaxTasks == null ? (int) Math.min(Integer.MAX_VALUE, Math.max(64L, 16L * poolSize)) : configuredMaxTasks;
        double percent = settings.getDouble("maxPendingBodyHeapPercent", 10.0);
        if (poolSize < 1 || maxPendingTasks < 1 || !Double.isFinite(percent) || percent <= 0 || maxHeapBytes < 1) {
            throw new IllegalArgumentException("Stream assembly limits must be positive and finite");
        }
        maxPendingBytes = Math.max(1, (long) (maxHeapBytes * percent / 100));
        worker = vertx.createSharedWorkerExecutor("dial-stream-assembly", poolSize);
    }

    public Future<String> submit(Buffer body) {
        return submit(body, null);
    }

    public Future<String> submit(Buffer body, @Nullable Buffer requestBody) {
        long bytes = (long) body.length() + (requestBody == null ? 0 : requestBody.length());
        return submit(bytes, () -> AnalyticsLogContext.assembleStreamingChatCompletionsResponse(body));
    }

    @VisibleForTesting
    <T> Future<T> submit(long bodyBytes, Callable<T> task) {
        Admission admission = admit(bodyBytes);
        if (admission != Admission.ACCEPTED) {
            REJECTED.increment();
            if (admission == Admission.FULL && overloaded.compareAndSet(false, true)) {
                Pending current = pending.get();
                log.warn("Stream assembly is overloaded: {} tasks and {} body bytes pending. "
                                + "Analytics rows are written without assembled responses until capacity is available",
                        current.tasks, current.bytes);
            }
            return Future.failedFuture(new RejectedExecutionException("Stream assembly capacity exceeded or executor closed"));
        }
        PENDING_TASKS.incrementAndGet();
        PENDING_BYTES.addAndGet(bodyBytes);
        Context currentContext;
        try {
            currentContext = vertx.getOrCreateContext();
        } catch (Throwable error) {
            PENDING_TASKS.decrementAndGet();
            PENDING_BYTES.addAndGet(-bodyBytes);
            release(bodyBytes);
            return Future.failedFuture(error);
        }
        Assembly<T> assembly = new Assembly<>(bodyBytes, currentContext);
        assemblies.add(assembly);
        if (aborting.get()) {
            assembly.abort();
            return assembly.result.future();
        }
        long submitted = System.nanoTime();
        try {
            worker.executeBlocking(() -> {
                if (assembly.abortRequested.get()) {
                    return null;
                }
                long start = System.nanoTime();
                START_DELAY.record(start - submitted, TimeUnit.NANOSECONDS);
                try {
                    return task.call();
                } finally {
                    DURATION.record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
                }
            }, false).onComplete(assembly::complete);
        } catch (Throwable error) {
            assembly.finish(null, error, false);
        }
        return assembly.result.future();
    }

    private enum Admission {
        ACCEPTED, FULL, CLOSED
    }

    private Admission admit(long bytes) {
        if (bytes < 0) {
            throw new IllegalArgumentException("Negative stream body size");
        }
        while (true) {
            Pending current = pending.get();
            if (current.closed) {
                return Admission.CLOSED;
            }
            // Let one oversized row run when the executor is empty, as the analytics log queue does.
            if (current.tasks >= maxPendingTasks
                    || (current.tasks > 0 && (bytes > maxPendingBytes || current.bytes > maxPendingBytes - bytes))) {
                return Admission.FULL;
            }
            if (pending.compareAndSet(current, new Pending(current.tasks + 1, current.bytes + bytes, false))) {
                return Admission.ACCEPTED;
            }
        }
    }

    private final class Assembly<T> {
        private final long bodyBytes;
        private final Context context;
        private final Promise<T> result = Promise.promise();
        private final AtomicBoolean abortRequested = new AtomicBoolean();
        private final AtomicBoolean settled = new AtomicBoolean();

        private Assembly(long bodyBytes, Context context) {
            this.bodyBytes = bodyBytes;
            this.context = context;
        }

        private void complete(AsyncResult<T> completed) {
            if (abortRequested.get()) {
                finish(null, new RejectedExecutionException("Stream assembly stopped during shutdown"), true);
            } else {
                finish(completed.result(), completed.cause(), false);
            }
        }

        private void abort() {
            if (!settled.get() && abortRequested.compareAndSet(false, true)) {
                context.runOnContext(ignored -> finish(null,
                        new RejectedExecutionException("Stream assembly stopped during shutdown"), true));
            }
        }

        private void finish(T value, Throwable error, boolean rejected) {
            if (!settled.compareAndSet(false, true)) {
                return;
            }
            if (rejected) {
                REJECTED.increment();
            }
            PENDING_TASKS.decrementAndGet();
            PENDING_BYTES.addAndGet(-bodyBytes);
            release(bodyBytes);
            try {
                if (error == null) {
                    result.tryComplete(value);
                } else {
                    result.tryFail(error);
                }
            } finally {
                assemblies.remove(this);
                completeDrain();
            }
        }
    }

    private void release(long bytes) {
        Pending updated = pending.updateAndGet(current -> new Pending(current.tasks - 1, current.bytes - bytes, current.closed));
        if (!updated.closed && 2L * updated.tasks < maxPendingTasks && updated.bytes <= (maxPendingBytes - 1) / 2
                && overloaded.compareAndSet(true, false)) {
            log.info("Stream assembly has capacity again; analytics rows can carry assembled responses");
        }
        completeDrain();
    }

    private void completeDrain() {
        Pending current = pending.get();
        // Capacity is released before result callbacks, but shutdown must wait until those callbacks save their rows.
        if (current.closed && current.tasks == 0 && assemblies.isEmpty()) {
            drained.tryComplete();
        }
    }

    /** Reject new work and drain accepted assemblies before closing the pool. */
    public Future<Void> close() {
        pending.updateAndGet(current -> new Pending(current.tasks, current.bytes, true));
        completeDrain();
        if (closeStarted.compareAndSet(false, true)) {
            drained.future().compose(ignored -> worker.close()).onComplete(result -> {
                if (result.succeeded()) {
                    closed.tryComplete();
                } else {
                    closed.tryFail(result.cause());
                }
            });
        }
        return closed.future();
    }

    /** Complete outstanding assemblies without a body when graceful shutdown cannot drain them. */
    public Future<Void> abort() {
        aborting.set(true);
        Future<Void> closing = close();
        assemblies.forEach(Assembly::abort);
        return closing;
    }
}
