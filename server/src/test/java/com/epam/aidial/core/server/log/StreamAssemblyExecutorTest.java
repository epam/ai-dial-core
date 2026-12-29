package com.epam.aidial.core.server.log;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.vertx.core.Context;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.WorkerExecutor;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StreamAssemblyExecutorTest {

    private Vertx vertx;
    private SimpleMeterRegistry metrics;

    @BeforeEach
    void setUp() {
        vertx = Vertx.vertx();
        metrics = new SimpleMeterRegistry();
        Metrics.addRegistry(metrics);
    }

    @AfterEach
    void tearDown() throws Exception {
        await(vertx.close());
        Metrics.removeRegistry(metrics);
        metrics.close();
    }

    @Test
    void boundsQueuedTasksAndBodyBytesAndDrainsBeforeClose() throws Exception {
        JsonObject settings = new JsonObject().put("workerPoolSize", 1).put("maxPendingTasks", 2)
                .put("maxPendingBodyHeapPercent", 10.0);
        StreamAssemblyExecutor executor = new StreamAssemblyExecutor(vertx, settings, 1000);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        double tasksBefore = metrics.find("dial_stream_assembly_pending_tasks").gauge().value();
        double bytesBefore = metrics.find("dial_stream_assembly_pending_body_bytes").gauge().value();
        double rejectedBefore = metrics.find("dial_stream_assembly_rejected").counter().count();
        long startedBefore = metrics.find("dial_stream_assembly_start_delay").timer().count();
        long durationBefore = metrics.find("dial_stream_assembly_duration").timer().count();
        try {
            Future<String> running = executor.submit(60, () -> {
                started.countDown();
                if (!release.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("worker was not released");
                }
                return "running";
            });
            assertTrue(started.await(10, TimeUnit.SECONDS));
            assertTrue(executor.submit(41, () -> "too many bytes").failed());
            Future<String> queued = executor.submit(40, () -> "queued");
            assertTrue(executor.submit(0, () -> "too many tasks").failed());
            assertEquals(tasksBefore + 2, metrics.find("dial_stream_assembly_pending_tasks").gauge().value());
            assertEquals(bytesBefore + 100, metrics.find("dial_stream_assembly_pending_body_bytes").gauge().value());
            assertEquals(rejectedBefore + 2, metrics.find("dial_stream_assembly_rejected").counter().count());

            Future<Void> closing = executor.close();
            assertFalse(closing.isComplete());
            assertTrue(executor.submit(0, () -> "closed").failed());
            release.countDown();
            assertEquals("running", await(running));
            assertEquals("queued", await(queued));
            await(closing);
            assertEquals(tasksBefore, metrics.find("dial_stream_assembly_pending_tasks").gauge().value());
            assertEquals(bytesBefore, metrics.find("dial_stream_assembly_pending_body_bytes").gauge().value());
            assertEquals(startedBefore + 2, metrics.find("dial_stream_assembly_start_delay").timer().count());
            assertEquals(durationBefore + 2, metrics.find("dial_stream_assembly_duration").timer().count());
        } finally {
            release.countDown();
            await(executor.close());
        }
    }

    @Test
    void permitsOneOversizedResponseWhenIdleAndReleasesCapacityOnFailure() throws Exception {
        StreamAssemblyExecutor executor = new StreamAssemblyExecutor(vertx,
                new JsonObject().put("workerPoolSize", 1).put("maxPendingBodyHeapPercent", 10.0), 1000);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            Future<String> oversized = executor.submit(101, () -> {
                started.countDown();
                if (!release.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("worker was not released");
                }
                throw new IllegalStateException("assembly failed");
            });
            assertTrue(started.await(10, TimeUnit.SECONDS));
            assertTrue(executor.submit(1, () -> "full").failed());
            release.countDown();
            assertThrows(Exception.class, () -> await(oversized));
            assertEquals("next", await(executor.submit(100, () -> "next")));
        } finally {
            release.countDown();
            await(executor.close());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void releasesCapacityBeforeResultCallbacks(boolean fail) throws Exception {
        StreamAssemblyExecutor executor = new StreamAssemblyExecutor(vertx,
                new JsonObject().put("workerPoolSize", 1).put("maxPendingTasks", 1), 1000);
        CountDownLatch release = new CountDownLatch(1);
        double tasksBefore = metrics.find("dial_stream_assembly_pending_tasks").gauge().value();
        double bytesBefore = metrics.find("dial_stream_assembly_pending_body_bytes").gauge().value();
        try {
            Future<String> first = executor.submit(100, () -> {
                if (!release.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("worker was not released");
                }
                if (fail) {
                    throw new IllegalStateException("assembly failed");
                }
                return "first";
            });
            Supplier<Future<String>> submitNext = () -> {
                assertEquals(tasksBefore, metrics.find("dial_stream_assembly_pending_tasks").gauge().value());
                assertEquals(bytesBefore, metrics.find("dial_stream_assembly_pending_body_bytes").gauge().value());
                return executor.submit(100, () -> "next");
            };
            Future<String> chained = first.compose(ignored -> submitNext.get(), ignored -> submitNext.get());
            release.countDown();
            assertEquals("next", await(chained));
            assertEquals(fail, first.failed());
        } finally {
            release.countDown();
            await(executor.close());
        }
    }

    @Test
    void defaultSettingsAdmitFortyCompletedStreams() throws Exception {
        // The smallest automatic pool has two workers. Hold both so all 40 tasks stay pending.
        JsonObject defaults = new JsonObject().put("workerPoolSize", 2).put("maxPendingTasks", null)
                .put("maxPendingBodyHeapPercent", 10);
        StreamAssemblyExecutor executor = new StreamAssemblyExecutor(vertx, defaults, 1L << 40);
        CountDownLatch release = new CountDownLatch(1);
        List<Future<String>> assemblies = new ArrayList<>();
        try {
            for (int i = 0; i < 40; i++) {
                boolean slow = i < 2;
                Future<String> assembly = executor.submit(1000, () -> {
                    if (slow && !release.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("worker was not released");
                    }
                    return "assembled";
                });
                assertFalse(assembly.failed(), "default admission must accept the burst");
                assemblies.add(assembly);
            }
            release.countDown();
            for (Future<String> assembly : assemblies) {
                assertEquals("assembled", await(assembly));
            }
        } finally {
            release.countDown();
            await(executor.close());
        }
    }

    @Test
    void automaticWorkerPoolSizeScalesWithAvailableProcessors() {
        Vertx mockVertx = mock(Vertx.class);
        new StreamAssemblyExecutor(mockVertx, new JsonObject().put("workerPoolSize", null), 1000);
        verify(mockVertx).createSharedWorkerExecutor("dial-stream-assembly", Math.max(2, Runtime.getRuntime().availableProcessors() / 2));
    }

    @Test
    void realBuffersCountResponseAndRequestBytes() throws Exception {
        StreamAssemblyExecutor executor = new StreamAssemblyExecutor(vertx,
                new JsonObject().put("workerPoolSize", 1).put("maxPendingBodyHeapPercent", 10.0), 1000);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            Future<String> running = executor.submit(60, () -> {
                started.countDown();
                if (!release.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("worker was not released");
                }
                return "running";
            });
            assertTrue(started.await(10, TimeUnit.SECONDS));
            assertTrue(executor.submit(Buffer.buffer(new byte[41])).failed());
            assertTrue(executor.submit(Buffer.buffer(new byte[20]), Buffer.buffer(new byte[21])).failed());
            Future<String> accepted = executor.submit(Buffer.buffer(new byte[20]), Buffer.buffer(new byte[20]));
            assertFalse(accepted.failed());
            release.countDown();
            assertEquals("running", await(running));
            await(accepted);
        } finally {
            release.countDown();
            await(executor.close());
        }
    }

    @Test
    void abortCompletesRunningAndQueuedRowsBeforeVertxCloses() throws Exception {
        StreamAssemblyExecutor executor = new StreamAssemblyExecutor(vertx, new JsonObject().put("workerPoolSize", 1), 1000);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger rowsSaved = new AtomicInteger();
        AtomicBoolean callbacksOnEventLoop = new AtomicBoolean(true);
        try {
            Future<String> running = executor.submit(1, () -> {
                started.countDown();
                if (!release.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("worker was not released");
                }
                return "running";
            });
            assertTrue(started.await(10, TimeUnit.SECONDS));
            Future<String> queued = executor.submit(1, () -> "queued");
            for (Future<String> assembly : List.of(running, queued)) {
                assembly.onComplete(result -> {
                    callbacksOnEventLoop.compareAndSet(true, Context.isOnEventLoopThread());
                    rowsSaved.incrementAndGet();
                });
            }
            Future<Void> draining = executor.close();
            assertFalse(draining.isComplete());
            await(executor.abort());
            assertTrue(running.cause() instanceof RejectedExecutionException);
            assertTrue(queued.cause() instanceof RejectedExecutionException);
            assertEquals(2, rowsSaved.get(), "rows must be saved before shutdown continues");
            assertTrue(callbacksOnEventLoop.get());
            release.countDown();
            await(vertx.close());
            assertTrue(draining.isComplete());
        } finally {
            release.countDown();
        }
    }

    @Test
    void abortedQueuedTaskSkipsAssemblyEvenIfPoolRemainsOpen() throws Exception {
        WorkerExecutor realWorker = vertx.createSharedWorkerExecutor("test-stream-assembly", 1);
        WorkerExecutor worker = spy(realWorker);
        doReturn(Future.succeededFuture()).when(worker).close();
        Vertx executorVertx = mock(Vertx.class);
        when(executorVertx.createSharedWorkerExecutor("dial-stream-assembly", 1)).thenReturn(worker);
        when(executorVertx.getOrCreateContext()).thenAnswer(ignored -> vertx.getOrCreateContext());
        StreamAssemblyExecutor executor = new StreamAssemblyExecutor(executorVertx,
                new JsonObject().put("workerPoolSize", 1), 1000);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean queuedRan = new AtomicBoolean();
        try {
            executor.submit(1, () -> {
                started.countDown();
                if (!release.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("worker was not released");
                }
                return "running";
            });
            assertTrue(started.await(10, TimeUnit.SECONDS));
            Future<String> queued = executor.submit(1, () -> {
                queuedRan.set(true);
                return "queued";
            });
            await(executor.abort());
            verify(worker).close();
            assertTrue(queued.cause() instanceof RejectedExecutionException);
            release.countDown();
            // The pool remains open: this barrier runs after the aborted queued callable.
            assertEquals("barrier", await(realWorker.executeBlocking(() -> "barrier", false)));
            assertFalse(queuedRan.get());
        } finally {
            release.countDown();
            await(executor.close());
            await(realWorker.close());
        }
    }

    @Test
    void logsOncePerOverloadEpisodeAndCountsEveryRejection() throws Exception {
        StreamAssemblyExecutor executor = new StreamAssemblyExecutor(vertx,
                new JsonObject().put("workerPoolSize", 1).put("maxPendingTasks", 1));
        Logger logger = (Logger) LoggerFactory.getLogger(StreamAssemblyExecutor.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        double rejectedBefore = metrics.find("dial_stream_assembly_rejected").counter().count();
        try {
            Future<String> running = executor.submit(1, () -> {
                started.countDown();
                if (!release.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("worker was not released");
                }
                return "running";
            });
            assertTrue(started.await(10, TimeUnit.SECONDS));
            for (int i = 0; i < 3; i++) {
                assertTrue(executor.submit(1, () -> "full").failed());
            }
            assertEquals(rejectedBefore + 3, metrics.find("dial_stream_assembly_rejected").counter().count());
            release.countDown();
            await(running);
            assertEquals("next", await(executor.submit(1, () -> "next")));
            assertEquals(1, appender.list.stream().filter(event -> event.getLevel() == Level.WARN).count());
            assertEquals(1, appender.list.stream().filter(event -> event.getLevel() == Level.INFO).count());
        } finally {
            release.countDown();
            await(executor.close());
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void keepsOverloadEpisodeUntilTaskCountDropsBelowHalf() throws Exception {
        assertSustainedOverload(new JsonObject().put("maxPendingTasks", 2), 1, 1);
    }

    @Test
    void keepsOverloadEpisodeUntilBodyBytesDropBelowHalf() throws Exception {
        assertSustainedOverload(new JsonObject().put("maxPendingTasks", 64), 60, 40);
    }

    private void assertSustainedOverload(JsonObject settings, long baselineBytes, long rotatingBytes) throws Exception {
        StreamAssemblyExecutor executor = new StreamAssemblyExecutor(vertx,
                settings.put("workerPoolSize", 2).put("maxPendingBodyHeapPercent", 10.0), 1000);
        Logger logger = (Logger) LoggerFactory.getLogger(StreamAssemblyExecutor.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch releaseBaseline = new CountDownLatch(1);
        double rejectedBefore = metrics.find("dial_stream_assembly_rejected").counter().count();
        try {
            Future<String> baseline = executor.submit(baselineBytes, () -> {
                started.countDown();
                if (!releaseBaseline.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("worker was not released");
                }
                return "baseline";
            });
            assertTrue(started.await(10, TimeUnit.SECONDS));
            for (int i = 0; i < 20; i++) {
                CountDownLatch releaseRotating = new CountDownLatch(1);
                try {
                    Future<String> rotating = executor.submit(rotatingBytes, () -> {
                        if (!releaseRotating.await(10, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("worker was not released");
                        }
                        return "rotating";
                    });
                    assertTrue(executor.submit(1, () -> "full").failed());
                    releaseRotating.countDown();
                    assertEquals("rotating", await(rotating));
                } finally {
                    releaseRotating.countDown();
                }
            }
            assertEquals(1, appender.list.stream().filter(event -> event.getLevel() == Level.WARN).count());
            assertEquals(0, appender.list.stream().filter(event -> event.getLevel() == Level.INFO).count());
            assertEquals(rejectedBefore + 20, metrics.find("dial_stream_assembly_rejected").counter().count());
            releaseBaseline.countDown();
            assertEquals("baseline", await(baseline));
            assertEquals(1, appender.list.stream().filter(event -> event.getLevel() == Level.INFO).count());
        } finally {
            releaseBaseline.countDown();
            await(executor.close());
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void rejectsInvalidLimits() {
        assertThrows(IllegalArgumentException.class, () -> new StreamAssemblyExecutor(vertx,
                new JsonObject().put("workerPoolSize", 0)));
        assertThrows(IllegalArgumentException.class, () -> new StreamAssemblyExecutor(vertx,
                new JsonObject().put("maxPendingTasks", 0)));
        assertThrows(IllegalArgumentException.class, () -> new StreamAssemblyExecutor(vertx,
                new JsonObject().put("maxPendingBodyHeapPercent", 0.0)));
    }

    private static <T> T await(Future<T> future) throws Exception {
        return future.toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
    }
}
