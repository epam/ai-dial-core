package com.epam.aidial.core.server.plugin;

import com.epam.aidial.core.plugin.HostDelegate;
import com.epam.aidial.core.plugin.Plugin;
import com.epam.aidial.core.plugin.PluginProvider;
import com.epam.aidial.core.plugin.PluginTarget;
import com.epam.aidial.core.plugin.Request;
import com.epam.aidial.core.plugin.Response;
import com.epam.aidial.core.server.vertx.ContextUtil;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.Future;
import io.vertx.core.MultiMap;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.impl.ContextInternal;
import io.vertx.core.streams.ReadStream;
import lombok.SneakyThrows;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ScopedPluginsTest {

    private static Vertx vertx;

    private final ClassLoader previous = Thread.currentThread().getContextClassLoader();
    private final ClassLoader origin = new ClassLoader(previous) { };

    @BeforeAll
    static void startVertx() {
        vertx = Vertx.vertx();
    }

    @AfterAll
    static void stopVertx() throws Exception {
        vertx.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    @Test
    void testProviderCallsRunUnderPluginLoaderAndRestore() {
        PluginProvider delegate = mock(PluginProvider.class);
        Plugin plugin = mock(Plugin.class);
        ObjectNode schema = JsonNodeFactory.instance.objectNode();
        when(delegate.id()).thenAnswer(ignored -> expectOrigin("t"));
        when(delegate.description()).thenAnswer(ignored -> expectOrigin("d"));
        when(delegate.targets()).thenAnswer(ignored -> expectOrigin(EnumSet.of(PluginTarget.MODEL)));
        when(delegate.settingsSchema()).thenAnswer(ignored -> expectOrigin(schema));
        when(delegate.validate(any())).thenAnswer(ignored -> expectOrigin(List.of()));
        when(delegate.create(any(), any())).thenAnswer(ignored -> expectOrigin(plugin));
        doAnswer(ignored -> expectOrigin(null)).when(plugin).close();
        PluginProvider provider = new ScopedPlugins.ScopedProvider(delegate, runtime());

        // what the provider declares reaches Core through the wrapper, not the interface's defaults
        assertEquals("t", provider.id());
        assertEquals("d", provider.description());
        assertEquals(EnumSet.of(PluginTarget.MODEL), provider.targets());
        assertSame(schema, provider.settingsSchema());
        provider.validate(JsonNodeFactory.instance.objectNode());
        Plugin created = provider.create(JsonNodeFactory.instance.objectNode(), null);
        assertSame(previous, Thread.currentThread().getContextClassLoader());
        assertSame(plugin, assertInstanceOf(ScopedPlugins.ScopedPlugin.class, created).delegate());

        created.close();
        verify(plugin).close();
        assertSame(previous, Thread.currentThread().getContextClassLoader());
    }

    @Test
    void testNullsStayNull() throws Throwable {
        PluginProvider delegate = mock(PluginProvider.class);
        assertNull(new ScopedPlugins.ScopedProvider(delegate, runtime()).create(JsonNodeFactory.instance.objectNode(), null));
        Plugin plugin = mock(Plugin.class);
        Plugin scoped = new ScopedPlugins.ScopedPlugin(plugin, runtime());
        assertNull(onCallContext(scoped, () -> scoped.handle(null, null)));
        when(plugin.handle(any(), any())).thenReturn(Future.succeededFuture());
        assertNull(onCallContext(scoped, () -> scoped.handle(null, null)).result());
    }

    @Test
    void testExceptionRestoresLoader() {
        Plugin plugin = mock(Plugin.class);
        when(plugin.handle(any(), any())).thenThrow(new NoClassDefFoundError("private dependency"));
        Plugin scoped = new ScopedPlugins.ScopedPlugin(plugin, runtime());
        // onCallContext fails with an AssertionError instead when the loader is not restored
        assertThrows(NoClassDefFoundError.class, () -> onCallContext(scoped, () -> scoped.handle(null, null)));
    }

    @Test
    @SneakyThrows
    void testHandleOffTheCallContextFails() {
        Plugin delegate = mock(Plugin.class);
        Plugin scoped = new ScopedPlugins.ScopedPlugin(delegate, runtime());

        // no Vert.x context at all
        assertThrows(IllegalStateException.class, () -> scoped.handle(null, null));
        // Core's own context: a caller that skipped ScopedPlugins.callContext
        ContextInternal request = ((ContextInternal) vertx.getOrCreateContext()).duplicate();
        CompletableFuture<Throwable> onRequest = new CompletableFuture<>();
        request.runOnContext(ignored -> {
            try {
                scoped.handle(null, null);
                onRequest.complete(null);
            } catch (Throwable e) {
                onRequest.complete(e);
            }
        });

        assertInstanceOf(IllegalStateException.class, onRequest.get(5, TimeUnit.SECONDS));
        verify(delegate, never()).handle(any(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void testLoaderRestoredBeforeFutureCompletesAndResponseStaysScoped() throws Throwable {
        Promise<Response> pending = Promise.promise();
        Plugin plugin = mock(Plugin.class);
        when(plugin.handle(any(Request.class), any(HostDelegate.class))).thenAnswer(ignored -> expectOrigin(pending.future()));
        Plugin scopedPlugin = new ScopedPlugins.ScopedPlugin(plugin, runtime());
        Future<Response> answer = onCallContext(scopedPlugin, () -> scopedPlugin.handle(mock(Request.class), mock(HostDelegate.class)));
        assertFalse(answer.isComplete());

        Response response = mock(Response.class);
        ReadStream<Buffer> body = mock(ReadStream.class);
        when(response.statusCode()).thenAnswer(ignored -> expectOrigin(200));
        when(response.headers()).thenAnswer(ignored -> expectOrigin(MultiMap.caseInsensitiveMultiMap()));
        when(response.body()).thenAnswer(ignored -> expectOrigin(body));
        doAnswer(ignored -> expectOrigin(null)).when(response).cancel();
        when(body.handler(any())).thenAnswer(ignored -> expectOrigin(body));
        when(body.exceptionHandler(any())).thenAnswer(ignored -> expectOrigin(body));
        when(body.endHandler(any())).thenAnswer(ignored -> expectOrigin(body));
        when(body.pause()).thenAnswer(ignored -> expectOrigin(body));
        when(body.resume()).thenAnswer(ignored -> expectOrigin(body));
        when(body.fetch(anyLong())).thenAnswer(ignored -> expectOrigin(body));
        pending.complete(response);

        Response scoped = answer.result();
        scoped.statusCode();
        scoped.headers();
        scoped.cancel();
        ReadStream<Buffer> stream = scoped.body();
        assertSame(stream, stream.handler(buffer -> { }).exceptionHandler(error -> { }).endHandler(ignored -> { })
                .pause().resume().fetch(1));
        verify(body).fetch(1);
        verify(response).cancel();
        assertSame(previous, Thread.currentThread().getContextClassLoader());
    }

    @Test
    @SneakyThrows
    void testCreateRunsOnPluginBaseContextAndItsTimersKeepTheLoader() {
        Vertx vertx = Vertx.vertx();
        try {
            PluginProvider delegate = mock(PluginProvider.class);
            CompletableFuture<ClassLoader> tick = new CompletableFuture<>();
            List<Object> seen = new CopyOnWriteArrayList<>();
            when(delegate.create(any(), any())).thenAnswer(invocation -> {
                seen.add(Thread.currentThread().getContextClassLoader());
                seen.add(Vertx.currentContext().getLocal("request") == null);
                vertx.setTimer(1, id -> tick.complete(Thread.currentThread().getContextClassLoader()));
                return mock(Plugin.class);
            });
            PluginProvider provider = new ScopedPlugins.ScopedProvider(delegate, runtime());
            ContextInternal request = ((ContextInternal) vertx.getOrCreateContext()).duplicate();
            request.putLocal("request", "r1");
            CompletableFuture<Object[]> after = new CompletableFuture<>();
            request.runOnContext(ignored -> {
                provider.create(JsonNodeFactory.instance.objectNode(), vertx);
                after.complete(new Object[] {Vertx.currentContext(), Thread.currentThread().getContextClassLoader()});
            });

            // the timer set up in create ticks on the plugin's base context, under its loader, holding no request
            assertSame(origin, tick.get(5, TimeUnit.SECONDS));
            assertEquals(List.of(origin, true), seen);
            Object[] restored = after.get(5, TimeUnit.SECONDS);
            assertSame(request, restored[0]);
            assertSame(request.classLoader(), restored[1]);
        } finally {
            vertx.close();
        }
    }

    @Test
    void testCallContextIsOnTheRequestLoopWithCopiedLocals() {
        Vertx vertx = Vertx.vertx();
        try {
            Plugin plugin = new ScopedPlugins.ScopedPlugin(mock(Plugin.class), runtime());
            ContextInternal request = ((ContextInternal) vertx.getOrCreateContext()).duplicate();
            Object otelKey = new Object();
            request.putLocal(otelKey, "otel");
            request.putLocal("proxyContext", "pc");

            ContextInternal call = ScopedPlugins.callContext(plugin, request);
            assertSame(origin, call.classLoader());
            assertSame(request.nettyEventLoop(), call.nettyEventLoop());
            assertEquals("otel", call.getLocal(otelKey));
            assertEquals("pc", call.getLocal("proxyContext"));
            // a copy: what the plugin keeps stays out of the request
            call.putLocal("plugin", "own");
            assertNull(request.getLocal("plugin"));
            // one base context per event loop, a fresh duplicate per call
            ContextInternal again = ScopedPlugins.callContext(plugin, request);
            assertNotSame(call, again);
            assertSame(call.unwrap(), again.unwrap());
            // a plugin not loaded from a directory runs on the request's context
            assertSame(request, ScopedPlugins.callContext(mock(Plugin.class), request));
        } finally {
            vertx.close();
        }
    }

    @Test
    @SneakyThrows
    void testCoreCallsIntoTheAnswerRunOnTheCallContext() {
        Vertx vertx = Vertx.vertx();
        try {
            Response response = mock(Response.class);
            List<Object> seen = new CopyOnWriteArrayList<>();
            Plugin delegate = mock(Plugin.class);
            when(delegate.handle(any(), any())).thenAnswer(invocation -> {
                seen.add(Vertx.currentContext());
                return Future.succeededFuture(response);
            });
            when(response.statusCode()).thenAnswer(invocation -> {
                seen.add(Vertx.currentContext());
                return 200;
            });
            Plugin plugin = new ScopedPlugins.ScopedPlugin(delegate, runtime());
            ContextInternal request = ((ContextInternal) vertx.getOrCreateContext()).duplicate();
            CompletableFuture<Object[]> done = new CompletableFuture<>();
            request.runOnContext(ignored -> {
                ContextInternal call = ScopedPlugins.callContext(plugin, request);
                Response answer = ContextUtil.dispatch(call, () -> plugin.handle(null, null)).result();
                // Core reads the answer from the request's context
                answer.statusCode();
                done.complete(new Object[] {call, Vertx.currentContext()});
            });

            Object[] contexts = done.get(5, TimeUnit.SECONDS);
            assertEquals(List.of(contexts[0], contexts[0]), seen);
            assertSame(request, contexts[1]);
        } finally {
            vertx.close();
        }
    }

    private PluginDirectoryRuntime runtime() {
        return new PluginDirectoryRuntime(origin, TestPlugins.WORKER_POOL);
    }

    /**
     * Runs {@code action} as Core calls a plugin: on the request's event loop, dispatched on the plugin's call context.
     * Fails with an {@link AssertionError} when the request's loader is not back on the thread afterwards.
     */
    private static <T> T onCallContext(Plugin plugin, Supplier<T> action) throws Throwable {
        ContextInternal request = ((ContextInternal) vertx.getOrCreateContext()).duplicate();
        CompletableFuture<T> result = new CompletableFuture<>();
        request.runOnContext(ignored -> {
            T value = null;
            Throwable error = null;
            try {
                value = ContextUtil.dispatch(ScopedPlugins.callContext(plugin, request), action);
            } catch (Throwable e) {
                error = e;
            }
            if (Thread.currentThread().getContextClassLoader() != request.classLoader()) {
                error = new AssertionError("the call left the plugin's loader on the request's thread");
            }
            if (error == null) {
                result.complete(value);
            } else {
                result.completeExceptionally(error);
            }
        });
        try {
            return result.get(5, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            throw e.getCause();
        }
    }

    private <T> T expectOrigin(T result) {
        assertSame(origin, Thread.currentThread().getContextClassLoader());
        return result;
    }
}
