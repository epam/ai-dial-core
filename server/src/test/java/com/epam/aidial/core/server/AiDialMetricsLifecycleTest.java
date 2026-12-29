package com.epam.aidial.core.server;

import com.epam.aidial.core.server.log.StreamAssemblyExecutor;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.VertxOptions;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Verifies that the Micrometer registries which {@link AiDial} registers into the static global
 * registry during {@code setupMetrics} are removed again on {@code stop}, so repeated
 * start/stop cycles in the same JVM (as the integration-test suite does) do not leak registries.
 */
class AiDialMetricsLifecycleTest {

    private final Set<MeterRegistry> baseline = Set.copyOf(Metrics.globalRegistry.getRegistries());

    @AfterEach
    void cleanup() {
        // Defensive: remove anything a failing test may have left behind so other suites are unaffected.
        for (MeterRegistry registry : Metrics.globalRegistry.getRegistries()) {
            if (!baseline.contains(registry)) {
                Metrics.removeRegistry(registry);
            }
        }
    }

    @Test
    void stopRemovesGlobalRegistriesAddedByStart() throws Exception {
        VertxOptions options = new VertxOptions(metricsSettings());

        AiDial aiDial = new AiDial();

        Method setupMetrics = AiDial.class.getDeclaredMethod("setupMetrics", VertxOptions.class);
        setupMetrics.setAccessible(true);
        setupMetrics.invoke(aiDial, options);

        Set<MeterRegistry> afterSetup = Set.copyOf(Metrics.globalRegistry.getRegistries());
        Set<MeterRegistry> added = new HashSet<>(afterSetup);
        added.removeAll(baseline);
        assertFalse(added.isEmpty(), "setupMetrics should have added at least one registry to the global registry");

        aiDial.stop();

        Set<MeterRegistry> afterStop = Set.copyOf(Metrics.globalRegistry.getRegistries());
        for (MeterRegistry registry : added) {
            assertFalse(afterStop.contains(registry),
                    "stop should remove the registry added by setupMetrics from the global registry");
        }
        assertTrue(afterStop.containsAll(baseline), "stop must not remove pre-existing registries");
    }

    @Test
    void stopClosesStreamAssemblyExecutor() throws Exception {
        Vertx vertx = Vertx.vertx();
        StreamAssemblyExecutor executor = new StreamAssemblyExecutor(vertx, new JsonObject());
        AiDial aiDial = new AiDial();
        aiDial.setVertx(vertx);
        aiDial.setStreamAssemblyExecutor(executor);

        aiDial.stop();

        var rejected = executor.submit(Buffer.buffer());
        assertTrue(rejected.failed());
        assertEquals("Stream assembly capacity exceeded or executor closed", rejected.cause().getMessage());
    }

    @Test
    void stopWaitsForStreamAssemblyDrain() throws Exception {
        StreamAssemblyExecutor executor = mock(StreamAssemblyExecutor.class);
        Promise<Void> draining = Promise.promise();
        when(executor.close()).thenReturn(draining.future());
        AiDial aiDial = new AiDial();
        aiDial.setStreamAssemblyExecutor(executor);
        CompletableFuture<Void> stopped = CompletableFuture.runAsync(() -> {
            try {
                aiDial.stop();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });

        try {
            verify(executor, timeout(10000)).close();
            assertFalse(stopped.isDone());
        } finally {
            draining.tryComplete();
            stopped.get(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void stopAbortsStreamAssembliesAfterDrainTimeoutBeforeClosingVertx() throws Exception {
        StreamAssemblyExecutor executor = mock(StreamAssemblyExecutor.class);
        Promise<Void> draining = Promise.promise();
        Promise<Void> aborting = Promise.promise();
        when(executor.close()).thenReturn(draining.future());
        when(executor.abort()).thenReturn(aborting.future());
        Vertx vertx = mock(Vertx.class);
        when(vertx.close()).thenReturn(Future.succeededFuture());
        AiDial aiDial = new AiDial();
        aiDial.setVertx(vertx);
        aiDial.setStreamAssemblyExecutor(executor);
        CompletableFuture<Void> stopped = CompletableFuture.runAsync(() -> {
            try {
                aiDial.stop(10);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });

        try {
            verify(executor, timeout(10000)).abort();
            assertFalse(stopped.isDone());
            verify(vertx, never()).close();
            aborting.complete();
            stopped.get(10, TimeUnit.SECONDS);
            InOrder shutdownOrder = inOrder(executor, vertx);
            shutdownOrder.verify(executor).close();
            shutdownOrder.verify(executor).abort();
            shutdownOrder.verify(vertx).close();
        } finally {
            draining.tryComplete();
            aborting.tryComplete();
            stopped.get(10, TimeUnit.SECONDS);
        }
    }

    private JsonObject metricsSettings() {
        return new JsonObject()
                .put("metricsOptions", new JsonObject()
                        .put("enabled", true)
                        .put("prometheusOptions", new JsonObject().put("enabled", true)));
    }
}
