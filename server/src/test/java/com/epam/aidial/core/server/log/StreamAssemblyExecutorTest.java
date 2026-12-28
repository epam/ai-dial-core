package com.epam.aidial.core.server.log;

import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
