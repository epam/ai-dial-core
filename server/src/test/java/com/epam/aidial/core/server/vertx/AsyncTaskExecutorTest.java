package com.epam.aidial.core.server.vertx;

import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.VertxOptions;
import io.vertx.core.impl.ContextInternal;
import io.vertx.core.impl.VertxInternal;
import io.vertx.core.impl.WorkerPool;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The meters are JVM-wide and other test classes leave tasks behind, so every assertion is a delta from a value read first.
 */
class AsyncTaskExecutorTest {

    private final Vertx vertx = Vertx.vertx();
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();

    @BeforeEach
    void setUp() {
        Metrics.addRegistry(meterRegistry);
    }

    @AfterEach
    void tearDown() throws Exception {
        Metrics.removeRegistry(meterRegistry);
        vertx.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void recordsStartDelayAndDuration(boolean useVirtualThreads) throws Exception {
        AsyncTaskExecutor executor = new AsyncTaskExecutor(vertx, new JsonObject().put("useVirtualThreads", useVirtualThreads));
        CompletableFuture<Double> queuedDuringTask = new CompletableFuture<>();
        double queuedBefore = queuedTasks();
        long startDelaysBefore = startDelays();
        long durationsBefore = durations().count();

        CompletableFuture<String> result = executor.submit(() -> {
            queuedDuringTask.complete(queuedTasks());
            Thread.sleep(300);
            return "done";
        }).toCompletionStage().toCompletableFuture();

        assertEquals("done", result.get(5, TimeUnit.SECONDS));
        assertEquals(queuedBefore, queuedDuringTask.get(5, TimeUnit.SECONDS), "a running task is no longer queued");
        assertEquals(queuedBefore, queuedTasks());
        assertEquals(startDelaysBefore + 1, startDelays());
        assertEquals(durationsBefore + 1, durations().count());
        assertTrue(durations().max(TimeUnit.MILLISECONDS) >= 250);
    }

    @Test
    void taskWaitingForWorkerIsQueued() throws Exception {
        Vertx oneWorker = Vertx.vertx(new VertxOptions().setWorkerPoolSize(1));
        try {
            AsyncTaskExecutor executor = new AsyncTaskExecutor(oneWorker, new JsonObject().put("useVirtualThreads", false));
            CompletableFuture<Void> started = new CompletableFuture<>();
            CompletableFuture<Void> release = new CompletableFuture<>();
            double queuedBefore = queuedTasks();

            Future<Object> first = executor.submit(() -> {
                started.complete(null);
                return release.get(5, TimeUnit.SECONDS);
            });
            started.get(5, TimeUnit.SECONDS);
            Future<String> second = executor.submit(() -> "second");
            assertEquals(queuedBefore + 1, queuedTasks());

            release.complete(null);
            assertEquals("second", second.toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS));
            first.toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(queuedBefore, queuedTasks());
        } finally {
            oneWorker.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void failedTaskRecordsDuration(boolean useVirtualThreads) {
        AsyncTaskExecutor executor = new AsyncTaskExecutor(vertx, new JsonObject().put("useVirtualThreads", useVirtualThreads));
        double queuedBefore = queuedTasks();
        long durationsBefore = durations().count();

        CompletableFuture<Object> result = executor.submit(() -> {
            throw new IllegalStateException("boom");
        }).toCompletionStage().toCompletableFuture();

        ExecutionException error = assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS));
        assertInstanceOf(IllegalStateException.class, error.getCause());
        assertEquals(queuedBefore, queuedTasks());
        assertEquals(durationsBefore + 1, durations().count());
    }

    @Test
    void rejectedTaskIsNoLongerQueued() throws Exception {
        Vertx closed = Vertx.vertx();
        AsyncTaskExecutor executor = new AsyncTaskExecutor(closed, new JsonObject().put("useVirtualThreads", false));
        closed.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
        double queuedBefore = queuedTasks();
        long startDelaysBefore = startDelays();

        Future<String> result = executor.submit(() -> "never runs");

        assertTrue(result.failed());
        assertInstanceOf(RejectedExecutionException.class, result.cause());
        assertEquals(queuedBefore, queuedTasks());
        assertEquals(startDelaysBefore, startDelays());
    }

    @Test
    @SuppressWarnings("unchecked")
    void taskThatFailsToSubmitIsNoLongerQueued() {
        VertxInternal failing = mock(VertxInternal.class);
        when(failing.getWorkerPool()).thenReturn(new WorkerPool(mock(ExecutorService.class), null));
        when(failing.executeBlocking(any(Callable.class), anyBoolean())).thenThrow(new IllegalStateException("closed"));
        AsyncTaskExecutor executor = new AsyncTaskExecutor(failing, new JsonObject().put("useVirtualThreads", false));
        double queuedBefore = queuedTasks();

        assertThrows(IllegalStateException.class, () -> executor.submit(() -> "never runs"));
        assertEquals(queuedBefore, queuedTasks());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void workerPoolRunsContextBlockingTasksAsMeasuredTasks(boolean useVirtualThreads) throws Exception {
        AsyncTaskExecutor executor = new AsyncTaskExecutor(vertx, new JsonObject().put("useVirtualThreads", useVirtualThreads));
        assertSame(executor.workerPool(), executor.workerPool());
        VertxInternal internal = (VertxInternal) vertx;
        ContextInternal context = internal.createEventLoopContext(internal.nettyEventLoopGroup().next(), executor.workerPool(),
                getClass().getClassLoader());
        double queuedBefore = queuedTasks();
        long startDelaysBefore = startDelays();
        long durationsBefore = durations().count();

        for (boolean ordered : new boolean[] {false, true}) {
            Boolean virtual = context.executeBlocking(() -> Thread.currentThread().isVirtual(), ordered)
                    .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(useVirtualThreads, virtual, "ordered " + ordered);
        }

        assertEquals(startDelaysBefore + 2, startDelays());
        // the task completes its promise before its duration is recorded
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (durations().count() < durationsBefore + 2 && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        assertEquals(durationsBefore + 2, durations().count());
        assertEquals(queuedBefore, queuedTasks());
    }

    @Test
    void workerPoolFailedTaskFailsItsFuture() {
        AsyncTaskExecutor executor = new AsyncTaskExecutor(vertx, new JsonObject());
        VertxInternal internal = (VertxInternal) vertx;
        ContextInternal context = internal.createEventLoopContext(internal.nettyEventLoopGroup().next(), executor.workerPool(),
                getClass().getClassLoader());

        CompletableFuture<Object> result = context.executeBlocking(() -> {
            throw new IllegalStateException("boom");
        }, false).toCompletionStage().toCompletableFuture();

        ExecutionException error = assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS));
        assertInstanceOf(IllegalStateException.class, error.getCause());
    }

    private double queuedTasks() {
        return meterRegistry.get("dial_async_tasks_queued").gauge().value();
    }

    private long startDelays() {
        return meterRegistry.get("dial_async_task_start_delay").timer().count();
    }

    private Timer durations() {
        return meterRegistry.get("dial_async_task_duration").timer();
    }
}
