package com.epam.aidial.core.server.proxy.embedded;

import com.epam.aidial.core.plugin.Response;
import io.vertx.core.Context;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.MultiMap;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.impl.ContextInternal;
import io.vertx.core.impl.VertxInternal;
import io.vertx.core.streams.ReadStream;
import lombok.SneakyThrows;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class EmbeddedProxyResponseTest {

    private static Vertx vertx;

    @BeforeAll
    static void startVertx() {
        vertx = Vertx.vertx();
    }

    @AfterAll
    static void stopVertx() throws Exception {
        vertx.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    @Test
    @SuppressWarnings("unchecked")
    void testBodyKeepsChunksEmittedOffTheLoopBeforeAnInlineEnd() throws Exception {
        ContextInternal request = ((ContextInternal) vertx.getOrCreateContext()).duplicate();
        ReadStream<Buffer> body = mock(ReadStream.class);
        // the handlers Core registers on the stream: the test calls them as the plugin would
        AtomicReference<Handler<Buffer>> data = new AtomicReference<>();
        AtomicReference<Handler<Void>> end = new AtomicReference<>();
        when(body.handler(any())).thenAnswer(invocation -> {
            data.set(invocation.getArgument(0));
            return body;
        });
        when(body.endHandler(any())).thenAnswer(invocation -> {
            end.set(invocation.getArgument(0));
            return body;
        });
        Response answer = mock(Response.class);
        when(answer.headers()).thenReturn(MultiMap.caseInsensitiveMultiMap());
        when(answer.body()).thenReturn(body);
        EmbeddedProxyResponse response = new EmbeddedProxyResponse(answer, request, () -> { });
        Future<Buffer> content = response.body();
        // the buffer the body completes with keeps growing: read it at the moment of completion
        CompletableFuture<String> atCompletion = new CompletableFuture<>();
        content.onSuccess(buffer -> atCompletion.complete(buffer.toString()));

        CompletableFuture<Void> done = new CompletableFuture<>();
        request.runOnContext(ignored -> {
            try {
                // the plugin emits a chunk from another thread while the loop is busy: it is queued behind this task
                Thread emitter = new Thread(() -> data.get().handle(Buffer.buffer("chunk")));
                emitter.start();
                emitter.join();
                // then ends the body on the loop: inline
                end.get().handle(null);
                done.complete(null);
            } catch (Throwable e) {
                done.completeExceptionally(e);
            }
        });
        done.get(5, TimeUnit.SECONDS);

        content.toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals("chunk", atCompletion.get(5, TimeUnit.SECONDS), "the body was completed without the chunk that came before the end");
    }

    // the fast path: a plugin that keeps the contract emits on the request's event loop, and Core's handlers run inline,
    // inside the plugin's call, with no task hop
    @Test
    @SuppressWarnings("unchecked")
    void testHandlersRunInlineWhenThePluginEmitsOnTheLoop() throws Exception {
        ContextInternal request = ((ContextInternal) vertx.getOrCreateContext()).duplicate();
        ReadStream<Buffer> body = mock(ReadStream.class);
        AtomicReference<Handler<Buffer>> data = new AtomicReference<>();
        AtomicReference<Handler<Void>> end = new AtomicReference<>();
        when(body.handler(any())).thenAnswer(invocation -> {
            data.set(invocation.getArgument(0));
            return body;
        });
        when(body.endHandler(any())).thenAnswer(invocation -> {
            end.set(invocation.getArgument(0));
            return body;
        });
        Response answer = mock(Response.class);
        when(answer.headers()).thenReturn(MultiMap.caseInsensitiveMultiMap());
        when(answer.body()).thenReturn(body);
        EmbeddedProxyResponse response = new EmbeddedProxyResponse(answer, request, () -> { });
        List<String> seen = new CopyOnWriteArrayList<>();
        response.handler(chunk -> seen.add(chunk + (Vertx.currentContext() == request ? "@request" : "@other")));
        response.endHandler(ignored -> seen.add("end" + (Vertx.currentContext() == request ? "@request" : "@other")));

        CompletableFuture<List<String>> afterChunk = new CompletableFuture<>();
        CompletableFuture<List<String>> afterEnd = new CompletableFuture<>();
        request.runOnContext(ignored -> {
            data.get().handle(Buffer.buffer("a"));
            afterChunk.complete(List.copyOf(seen));
            end.get().handle(null);
            afterEnd.complete(List.copyOf(seen));
        });

        assertEquals(List.of("a@request"), afterChunk.get(5, TimeUnit.SECONDS), "the chunk handler did not run inside the emit");
        assertEquals(List.of("a@request", "end@request"), afterEnd.get(5, TimeUnit.SECONDS), "the end handler did not run inside the emit");
    }

    @Test
    @SuppressWarnings("unchecked")
    void testBodyCompletesInlineWhenThePluginEmitsOnTheLoop() throws Exception {
        ContextInternal request = ((ContextInternal) vertx.getOrCreateContext()).duplicate();
        ReadStream<Buffer> body = mock(ReadStream.class);
        AtomicReference<Handler<Buffer>> data = new AtomicReference<>();
        AtomicReference<Handler<Void>> end = new AtomicReference<>();
        when(body.handler(any())).thenAnswer(invocation -> {
            data.set(invocation.getArgument(0));
            return body;
        });
        when(body.endHandler(any())).thenAnswer(invocation -> {
            end.set(invocation.getArgument(0));
            return body;
        });
        Response answer = mock(Response.class);
        when(answer.headers()).thenReturn(MultiMap.caseInsensitiveMultiMap());
        when(answer.body()).thenReturn(body);
        EmbeddedProxyResponse response = new EmbeddedProxyResponse(answer, request, () -> { });

        CompletableFuture<String> atEnd = new CompletableFuture<>();
        request.runOnContext(ignored -> {
            Future<Buffer> content = response.body();
            data.get().handle(Buffer.buffer("a"));
            data.get().handle(Buffer.buffer("b"));
            end.get().handle(null);
            // read before this task returns: complete only if every event ran inline
            atEnd.complete(content.isComplete() ? content.result().toString() : "not complete");
        });

        assertEquals("ab", atEnd.get(5, TimeUnit.SECONDS), "the body did not complete inside the end's emit");
    }

    @Test
    @SneakyThrows
    @SuppressWarnings("unchecked")
    void testCoreHandlersRunOnTheRequestContextWhicheverContextThePluginEmitsOn() {
        ContextInternal request = ((ContextInternal) vertx.getOrCreateContext()).duplicate();
        // the plugin's context: the same event loop, another class loader
        ContextInternal plugin = ((VertxInternal) vertx).createEventLoopContext(request.nettyEventLoop(), null,
                new ClassLoader(getClass().getClassLoader()) { });
        ReadStream<Buffer> body = mock(ReadStream.class);
        CompletableFuture<Handler<Buffer>> data = new CompletableFuture<>();
        CompletableFuture<Handler<Void>> end = new CompletableFuture<>();
        when(body.handler(any())).thenAnswer(invocation -> {
            data.complete(invocation.getArgument(0));
            return body;
        });
        when(body.endHandler(any())).thenAnswer(invocation -> {
            end.complete(invocation.getArgument(0));
            return body;
        });
        Response answer = mock(Response.class);
        when(answer.headers()).thenReturn(MultiMap.caseInsensitiveMultiMap());
        when(answer.body()).thenReturn(body);
        List<Object> seen = new CopyOnWriteArrayList<>();
        EmbeddedProxyResponse response = new EmbeddedProxyResponse(answer, request, () -> { });
        response.handler(chunk -> seen.add(contextAndLoader()));
        response.endHandler(ignored -> seen.add(contextAndLoader()));

        CompletableFuture<Void> emitted = new CompletableFuture<>();
        plugin.runOnContext(ignored -> {
            data.join().handle(Buffer.buffer("chunk"));
            end.join().handle(null);
            emitted.complete(null);
        });
        emitted.get(5, TimeUnit.SECONDS);

        List<Object> expected = List.of(request, request.classLoader());
        assertEquals(List.of(expected, expected), seen);
    }

    @Test
    @SneakyThrows
    @SuppressWarnings("unchecked")
    void testBodyReadFromAnotherThreadKeepsChunksAndCompletesOnTheRequestContext() {
        ContextInternal request = ((ContextInternal) vertx.getOrCreateContext()).duplicate();
        ReadStream<Buffer> body = mock(ReadStream.class);
        CompletableFuture<Handler<Buffer>> data = new CompletableFuture<>();
        CompletableFuture<Handler<Void>> end = new CompletableFuture<>();
        when(body.handler(any())).thenAnswer(invocation -> {
            data.complete(invocation.getArgument(0));
            return body;
        });
        when(body.endHandler(any())).thenAnswer(invocation -> {
            end.complete(invocation.getArgument(0));
            return body;
        });
        Response answer = mock(Response.class);
        when(answer.headers()).thenReturn(MultiMap.caseInsensitiveMultiMap());
        when(answer.body()).thenReturn(body);
        EmbeddedProxyResponse response = new EmbeddedProxyResponse(answer, request, () -> { });
        CompletableFuture<Object[]> read = new CompletableFuture<>();
        request.runOnContext(ignored -> response.body()
                .onComplete(result -> read.complete(new Object[] {result.result().toString(), Vertx.currentContext()})));

        // a plugin breaking the contract: its body comes from threads of its own, two at once, not an event loop
        int chunks = 20_000;
        Thread first = Thread.ofPlatform().start(() -> emit(data.join(), "a", chunks));
        Thread second = Thread.ofPlatform().start(() -> emit(data.join(), "b", chunks));
        first.join(10_000);
        second.join(10_000);
        end.join().handle(null);

        Object[] result = read.get(10, TimeUnit.SECONDS);
        String content = (String) result[0];
        assertEquals(2 * chunks, content.length());
        assertEquals(chunks, content.chars().filter(c -> c == 'a').count());
        assertEquals(request, result[1]);
    }

    @Test
    @SuppressWarnings("unchecked")
    void testEmitAfterTheLoopIsShutDownDoesNotThrowIntoThePlugin() throws Exception {
        // a Vert.x of its own: closed below, as only when Core stops
        Vertx own = Vertx.vertx();
        ContextInternal request = (ContextInternal) own.getOrCreateContext();
        ReadStream<Buffer> body = mock(ReadStream.class);
        AtomicReference<Handler<Buffer>> data = new AtomicReference<>();
        when(body.handler(any())).thenAnswer(invocation -> {
            data.set(invocation.getArgument(0));
            return body;
        });
        Response answer = mock(Response.class);
        when(answer.headers()).thenReturn(MultiMap.caseInsensitiveMultiMap());
        when(answer.body()).thenReturn(body);
        EmbeddedProxyResponse response = new EmbeddedProxyResponse(answer, request, () -> { });
        response.handler(chunk -> { });
        own.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);

        assertDoesNotThrow(() -> data.get().handle(Buffer.buffer("late")), "the emit threw into the plugin's thread");
    }

    @Test
    @SuppressWarnings("unchecked")
    void testBodyFailsWhenItsEndCannotReachTheShutDownLoop() throws Exception {
        Vertx own = Vertx.vertx();
        ContextInternal request = (ContextInternal) own.getOrCreateContext();
        ReadStream<Buffer> body = mock(ReadStream.class);
        AtomicReference<Handler<Void>> end = new AtomicReference<>();
        when(body.endHandler(any())).thenAnswer(invocation -> {
            end.set(invocation.getArgument(0));
            return body;
        });
        Response answer = mock(Response.class);
        when(answer.headers()).thenReturn(MultiMap.caseInsensitiveMultiMap());
        when(answer.body()).thenReturn(body);
        EmbeddedProxyResponse response = new EmbeddedProxyResponse(answer, request, () -> { });
        Future<Buffer> content = response.body();
        own.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);

        // the plugin ends its body from this thread, not the dead loop: the end is rejected
        assertDoesNotThrow(() -> end.get().handle(null), "the end threw into the plugin's thread");

        // failed at once, on the emitting thread: nothing waits on a body that can no longer complete
        assertTrue(content.failed(), "the body did not fail");
        assertInstanceOf(RejectedExecutionException.class, content.cause());
    }

    private static void emit(Handler<Buffer> handler, String chunk, int times) {
        for (int i = 0; i < times; i++) {
            handler.handle(Buffer.buffer(chunk));
        }
    }

    private static List<Object> contextAndLoader() {
        Context current = Vertx.currentContext();
        return List.of(current, Thread.currentThread().getContextClassLoader());
    }
}
