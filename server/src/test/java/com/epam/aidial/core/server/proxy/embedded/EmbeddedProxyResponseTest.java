package com.epam.aidial.core.server.proxy.embedded;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import com.epam.aidial.core.plugin.Response;
import com.epam.aidial.core.server.util.TestEncodings;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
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

    // a fatal error out of the plugin's cancel is not lost when ending the attempt fails after it, as on a loop that is
    // shut down: the read under way still ends, and the fatal error goes on up carrying the other
    @Test
    @SuppressWarnings("unchecked")
    void testFatalCancellationPreservedWhenDiscardCallbackFails() {
        ReadStream<Buffer> body = mock(ReadStream.class);
        Response answer = mock(Response.class);
        when(answer.headers()).thenReturn(MultiMap.caseInsensitiveMultiMap());
        when(answer.body()).thenReturn(body);
        OutOfMemoryError fatal = new OutOfMemoryError("cancel failed");
        RejectedExecutionException rejected = new RejectedExecutionException("loop stopped");
        doThrow(fatal).when(answer).cancel();
        EmbeddedProxyResponse response = new EmbeddedProxyResponse(answer, (ContextInternal) vertx.getOrCreateContext(), () -> {
            throw rejected;
        });
        Future<Buffer> content = response.body();

        assertEquals(fatal, assertThrows(OutOfMemoryError.class, response::discard));
        assertArrayEquals(new Throwable[] {rejected}, fatal.getSuppressed());
        assertTrue(content.failed(), "discard left the body read pending");
        assertDoesNotThrow(response::discard);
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

    // the plugin's cancel throwing on that failure is not thrown at the plugin's emit either: it goes with the failure
    @Test
    @SuppressWarnings("unchecked")
    void testRejectedEndDoesNotThrowWhatCancelThrowsAtThePlugin() throws Exception {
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
        IllegalStateException cancelFailure = new IllegalStateException("the plugin failed to cancel");
        doThrow(cancelFailure).when(answer).cancel();
        EmbeddedProxyResponse response = new EmbeddedProxyResponse(answer, request, () -> { });
        Future<Buffer> content = response.body();
        own.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);

        assertDoesNotThrow(() -> end.get().handle(null), "the end threw into the plugin's thread");

        assertInstanceOf(RejectedExecutionException.class, content.cause());
        assertArrayEquals(new Throwable[] {cancelFailure}, content.cause().getSuppressed());
    }

    @ParameterizedTest
    @CsvSource({"false, false", "true, false", "false, true", "true, true"})
    void testSynchronousReadFailureLogsCancellationFailure(boolean compressed, boolean sameFailure) throws Exception {
        ContextInternal request = (ContextInternal) vertx.getOrCreateContext();
        PluginBody plugin = new PluginBody();
        Response answer = compressed ? gzipAnswer(plugin.body) : plainAnswer(plugin.body);
        IllegalStateException bodyFailure = new IllegalStateException("the body failed to resume");
        IllegalStateException cancelFailure = sameFailure ? bodyFailure : new IllegalStateException("the plugin failed to cancel");
        when(plugin.body.resume()).thenThrow(bodyFailure);
        doThrow(cancelFailure).when(answer).cancel();
        AtomicInteger discarded = new AtomicInteger();
        EmbeddedProxyResponse response = new EmbeddedProxyResponse(answer, request, discarded::incrementAndGet);
        Logger logger = (Logger) LoggerFactory.getLogger(EmbeddedProxyResponse.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            Future<Buffer> content = onContext(request, response::body);

            assertTrue(content.failed(), "a synchronous read failure must not leave the read pending");
            assertSame(bodyFailure, content.cause(), "cancellation must not replace the original read failure");
            assertArrayEquals(sameFailure ? new Throwable[0] : new Throwable[] {cancelFailure}, bodyFailure.getSuppressed());
            assertEquals(1, discarded.get(), "cleanup must continue after cancellation throws");
            verify(answer, times(1)).cancel();
            assertCancellationFailureLoggedOnce(onContext(request, () -> List.copyOf(appender.list)), cancelFailure);
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testRejectedEndLogsCancellationFailure(boolean compressed) throws Exception {
        Vertx own = Vertx.vertx();
        ContextInternal request = (ContextInternal) own.getOrCreateContext();
        PluginBody plugin = new PluginBody();
        Response answer = compressed ? gzipAnswer(plugin.body) : plainAnswer(plugin.body);
        IllegalStateException cancelFailure = new IllegalStateException("the plugin failed to cancel");
        doThrow(cancelFailure).when(answer).cancel();
        AtomicInteger discarded = new AtomicInteger();
        EmbeddedProxyResponse response = new EmbeddedProxyResponse(answer, request, discarded::incrementAndGet);
        Logger logger = (Logger) LoggerFactory.getLogger(EmbeddedProxyResponse.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            Future<Buffer> content = onContext(request, response::body);
            own.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);

            assertDoesNotThrow(() -> plugin.end.join().handle(null), "cancellation must not throw into the plugin's emitting thread");

            assertTrue(content.failed(), "a rejected end must not leave the read pending");
            assertInstanceOf(RejectedExecutionException.class, content.cause());
            assertArrayEquals(new Throwable[] {cancelFailure}, content.cause().getSuppressed());
            assertEquals(1, discarded.get(), "cleanup must continue after cancellation throws");
            verify(answer, times(1)).cancel();
            assertCancellationFailureLoggedOnce(List.copyOf(appender.list), cancelFailure);
        } finally {
            logger.detachAppender(appender);
            appender.stop();
            own.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void testBodyAfterDiscardFailsImmediatelyWithoutReadingTheSource(boolean compressed) throws Exception {
        ContextInternal request = (ContextInternal) vertx.getOrCreateContext();
        PluginBody plugin = new PluginBody();
        Response answer = compressed ? gzipAnswer(plugin.body) : plainAnswer(plugin.body);
        EmbeddedProxyResponse response = new EmbeddedProxyResponse(answer, request, () -> { });

        Future<Buffer> content = onContext(request, () -> {
            response.discard();
            return response.body();
        });

        assertTrue(content.failed(), "reading a discarded answer must return a failed future, not a pending read");
        assertInstanceOf(IllegalStateException.class, content.cause());
        verify(answer, times(1)).cancel();
        verify(plugin.body, never()).exceptionHandler(any());
        verify(plugin.body, never()).endHandler(any());
        verify(plugin.body, never()).handler(any());
        verify(plugin.body, never()).resume();
    }

    // a body that fails: Core's code waiting on it learns first, then the plugin is told, then the attempt's calls end.
    // What the plugin's cancel throws then is not lost: it reaches the request's context
    @Test
    void testFailedBodyTellsItsReaderBeforeThePluginAndReportsWhatCancelThrows() throws Exception {
        ContextInternal request = (ContextInternal) vertx.getOrCreateContext();
        List<Throwable> reported = new CopyOnWriteArrayList<>();
        request.exceptionHandler(reported::add);
        List<String> events = new CopyOnWriteArrayList<>();
        PluginBody plugin = new PluginBody();
        Response answer = plainAnswer(plugin.body);
        IllegalStateException bodyFailure = new IllegalStateException("the body failed");
        IllegalStateException cancelFailure = new IllegalStateException("the plugin failed to cancel");
        doAnswer(invocation -> {
            events.add("cancel");
            throw cancelFailure;
        }).when(answer).cancel();
        EmbeddedProxyResponse response = new EmbeddedProxyResponse(answer, request, () -> events.add("discard"), () -> events.add("bodyRead"));

        Future<Buffer> content = onContext(request, () -> {
            Future<Buffer> read = response.body().onFailure(error -> events.add("reader"));
            plugin.error.join().handle(bodyFailure);
            return read;
        });

        assertEquals(bodyFailure, content.cause());
        assertEquals(List.of("bodyRead", "reader", "cancel", "discard"), events);
        assertEquals(List.of(cancelFailure), reported, "what the plugin's cancel threw did not reach the request's context");
    }

    // what Core runs when the read ends may throw: the plugin is still told its failed body is read no more, and what
    // was thrown reaches the request's context
    @Test
    void testFailedBodyCancelsThePluginThoughTheReadsListenerThrows() throws Exception {
        ContextInternal request = (ContextInternal) vertx.getOrCreateContext();
        List<Throwable> reported = new CopyOnWriteArrayList<>();
        request.exceptionHandler(reported::add);
        List<String> events = new CopyOnWriteArrayList<>();
        PluginBody plugin = new PluginBody();
        Response answer = plainAnswer(plugin.body);
        doAnswer(invocation -> events.add("cancel")).when(answer).cancel();
        IllegalStateException listenerFailure = new IllegalStateException("the listener failed");
        EmbeddedProxyResponse response = new EmbeddedProxyResponse(answer, request, () -> events.add("discard"), () -> {
            throw listenerFailure;
        });

        Future<Buffer> content = onContext(request, () -> {
            Future<Buffer> read = response.body();
            plugin.error.join().handle(new IllegalStateException("the body failed"));
            return read;
        });

        assertTrue(content.failed(), "the body did not fail");
        assertEquals(List.of("cancel", "discard"), events);
        assertEquals(List.of(listenerFailure), reported, "what the listener threw did not reach the request's context");
    }

    // a body read whole is the plugin's to fail no more: a failure it reports after the end neither fails the read nor
    // cancels the answer, whose calls the attempt still owns
    @Test
    void testFailureAfterTheWholeBodyDoesNotCancelThePlugin() throws Exception {
        ContextInternal request = (ContextInternal) vertx.getOrCreateContext();
        List<String> events = new CopyOnWriteArrayList<>();
        PluginBody plugin = new PluginBody();
        Response answer = plainAnswer(plugin.body);
        EmbeddedProxyResponse response = new EmbeddedProxyResponse(answer, request, () -> events.add("discard"));

        Future<Buffer> content = onContext(request, () -> {
            Future<Buffer> read = response.body();
            plugin.data.join().handle(Buffer.buffer("whole"));
            plugin.end.join().handle(null);
            plugin.error.join().handle(new IllegalStateException("a late failure"));
            return read;
        });

        assertEquals("whole", content.result().toString());
        verify(answer, never()).cancel();
        assertEquals(List.of(), events);
    }

    // a plugin that fails its body on being cancelled gives the read under way its own failure, not the discard's: the
    // read is failed by the discard only after the plugin was told
    @Test
    void testDiscardEndsTheReadWithTheFailureThePluginReportsOnBeingCancelled() throws Exception {
        ContextInternal request = (ContextInternal) vertx.getOrCreateContext();
        PluginBody plugin = new PluginBody();
        Response answer = plainAnswer(plugin.body);
        IllegalStateException own = new IllegalStateException("cancelled by Core");
        doAnswer(invocation -> {
            plugin.error.join().handle(own);
            return null;
        }).when(answer).cancel();
        EmbeddedProxyResponse response = new EmbeddedProxyResponse(answer, request, () -> { });

        Future<Buffer> content = onContext(request, () -> {
            Future<Buffer> read = response.body();
            response.discard();
            return read;
        });

        assertEquals(own, content.cause());
        verify(answer, times(1)).cancel();
    }

    // a compressed answer: the decoder sits between the plugin's body and Core's handlers, and changes none of the above

    @Test
    @SuppressWarnings("unchecked")
    void testDecodedHandlersRunInlineWhenThePluginEmitsOnTheLoop() throws Exception {
        ContextInternal request = ((ContextInternal) vertx.getOrCreateContext()).duplicate();
        PluginBody plugin = new PluginBody();
        EmbeddedProxyResponse response = new EmbeddedProxyResponse(gzipAnswer(plugin.body), request, () -> { });
        List<String> seen = new CopyOnWriteArrayList<>();
        response.handler(chunk -> seen.add(chunk + (Vertx.currentContext() == request ? "@request" : "@other")));
        response.endHandler(ignored -> seen.add("end" + (Vertx.currentContext() == request ? "@request" : "@other")));
        List<Buffer> gzip = gzip("a", "b");

        CompletableFuture<List<String>> afterChunk = new CompletableFuture<>();
        CompletableFuture<List<String>> afterEnd = new CompletableFuture<>();
        request.runOnContext(ignored -> {
            plugin.data.join().handle(gzip.get(0));
            afterChunk.complete(List.copyOf(seen));
            gzip.subList(1, gzip.size()).forEach(plugin.data.join()::handle);
            plugin.end.join().handle(null);
            afterEnd.complete(List.copyOf(seen));
        });

        assertEquals(List.of("a@request"), afterChunk.get(5, TimeUnit.SECONDS), "the decoded chunk did not reach Core inside the emit");
        assertEquals(List.of("a@request", "b@request", "end@request"), afterEnd.get(5, TimeUnit.SECONDS), "the end did not reach Core inside the emit");
    }

    @Test
    @SneakyThrows
    @SuppressWarnings("unchecked")
    void testDecodedCoreHandlersRunOnTheRequestContextWhicheverContextThePluginEmitsOn() {
        ContextInternal request = ((ContextInternal) vertx.getOrCreateContext()).duplicate();
        ContextInternal pluginContext = ((VertxInternal) vertx).createEventLoopContext(request.nettyEventLoop(), null,
                new ClassLoader(getClass().getClassLoader()) { });
        PluginBody plugin = new PluginBody();
        List<Object> seen = new CopyOnWriteArrayList<>();
        List<String> chunks = new CopyOnWriteArrayList<>();
        EmbeddedProxyResponse response = new EmbeddedProxyResponse(gzipAnswer(plugin.body), request, () -> { });
        response.handler(chunk -> {
            chunks.add(chunk.toString());
            seen.add(contextAndLoader());
        });
        response.endHandler(ignored -> seen.add(contextAndLoader()));
        List<Buffer> gzip = gzip("chunk");

        CompletableFuture<Void> emitted = new CompletableFuture<>();
        pluginContext.runOnContext(ignored -> {
            gzip.forEach(plugin.data.join()::handle);
            plugin.end.join().handle(null);
            emitted.complete(null);
        });
        emitted.get(5, TimeUnit.SECONDS);

        List<Object> expected = List.of(request, request.classLoader());
        awaitSize(seen, 2);
        assertEquals(List.of(expected, expected), seen);
        assertEquals(List.of("chunk"), chunks);
    }

    @Test
    @SneakyThrows
    @SuppressWarnings("unchecked")
    void testDecodedBodyReadFromAnotherThreadCompletesOnTheRequestContext() {
        ContextInternal request = ((ContextInternal) vertx.getOrCreateContext()).duplicate();
        PluginBody plugin = new PluginBody();
        EmbeddedProxyResponse response = new EmbeddedProxyResponse(gzipAnswer(plugin.body), request, () -> { });
        CompletableFuture<Object[]> read = new CompletableFuture<>();
        request.runOnContext(ignored -> response.body()
                .onComplete(result -> read.complete(new Object[] {result.succeeded() ? result.result().toString() : result.cause(),
                    Vertx.currentContext(), Thread.currentThread().getContextClassLoader()})));
        String[] events = new String[2_000];
        Arrays.fill(events, "event;");
        List<Buffer> gzip = gzip(events);

        // a plugin breaking the contract: its compressed body comes from a thread of its own, not an event loop
        Thread emitter = Thread.ofPlatform().start(() -> {
            gzip.forEach(plugin.data.join()::handle);
            plugin.end.join().handle(null);
        });
        emitter.join(10_000);

        Object[] result = read.get(10, TimeUnit.SECONDS);
        assertEquals("event;".repeat(events.length), result[0]);
        assertEquals(request, result[1]);
        assertEquals(request.classLoader(), result[2]);
    }

    @Test
    @SuppressWarnings("unchecked")
    void testEmptyDecodedBodyCompletesWhenSourceEndsDuringHandlerRegistration() throws Exception {
        ContextInternal request = ((ContextInternal) vertx.getOrCreateContext()).duplicate();
        ReadStream<Buffer> body = mock(ReadStream.class);
        when(body.endHandler(any())).thenAnswer(invocation -> {
            Handler<Void> end = invocation.getArgument(0);
            end.handle(null);
            return body;
        });
        EmbeddedProxyResponse response = new EmbeddedProxyResponse(gzipAnswer(body), request, () -> { });
        CompletableFuture<Future<Buffer>> read = new CompletableFuture<>();

        // Read on the request loop so the source's synchronous end is delivered during registration, not queued.
        request.runOnContext(ignored -> {
            try {
                read.complete(response.body());
            } catch (Throwable error) {
                read.completeExceptionally(error);
            }
        });

        Future<Buffer> content = read.get(5, TimeUnit.SECONDS);
        Buffer result = assertDoesNotThrow(() -> content.toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS),
                "the decoder lost the source's end before its end handler was registered");
        assertEquals(0, result.length());
    }

    @Test
    @SuppressWarnings("unchecked")
    void testDecodedBodyFailsWhenItsEndCannotReachTheShutDownLoop() throws Exception {
        Vertx own = Vertx.vertx();
        ContextInternal request = (ContextInternal) own.getOrCreateContext();
        PluginBody plugin = new PluginBody();
        EmbeddedProxyResponse response = new EmbeddedProxyResponse(gzipAnswer(plugin.body), request, () -> { });
        Future<Buffer> content = response.body();
        own.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);

        assertDoesNotThrow(() -> plugin.end.join().handle(null), "the end threw into the plugin's thread");

        assertTrue(content.failed(), "the body did not fail");
        assertInstanceOf(RejectedExecutionException.class, content.cause());
    }

    // the plugin's body is taken once: a scoped answer wraps it anew on each call
    @Test
    @SuppressWarnings("unchecked")
    void testPluginBodyTakenOnce() {
        ContextInternal request = (ContextInternal) vertx.getOrCreateContext();
        Response answer = gzipAnswer(new PluginBody().body);

        new EmbeddedProxyResponse(answer, request, () -> { });

        verify(answer, times(1)).body();
    }

    private static void assertCancellationFailureLoggedOnce(List<ILoggingEvent> events, Throwable cancelFailure) {
        List<ILoggingEvent> warnings = events.stream().filter(event -> event.getLevel() == Level.WARN).toList();
        assertEquals(1, warnings.size(), "a cancellation failure must be logged once at warn");
        ThrowableProxy cause = assertInstanceOf(ThrowableProxy.class, warnings.getFirst().getThrowableProxy());
        assertSame(cancelFailure, cause.getThrowable(), "the warning must expose the cancellation failure, not repeat the read failure");
        assertTrue(cause.getStackTraceElementProxyArray().length > 0, "the warning must include the cancellation stack trace");
    }

    private static Response plainAnswer(ReadStream<Buffer> body) {
        Response answer = mock(Response.class);
        when(answer.headers()).thenReturn(MultiMap.caseInsensitiveMultiMap());
        when(answer.body()).thenReturn(body);
        return answer;
    }

    private static <T> T onContext(Context context, Supplier<T> action) throws Exception {
        CompletableFuture<T> result = new CompletableFuture<>();
        context.runOnContext(ignored -> {
            try {
                result.complete(action.get());
            } catch (Throwable e) {
                result.completeExceptionally(e);
            }
        });
        return result.get(5, TimeUnit.SECONDS);
    }

    private static Response gzipAnswer(ReadStream<Buffer> body) {
        Response answer = mock(Response.class);
        when(answer.headers()).thenReturn(MultiMap.caseInsensitiveMultiMap().add("Content-Encoding", "gzip"));
        when(answer.body()).thenReturn(body);
        return answer;
    }

    private static List<Buffer> gzip(String... chunks) {
        return TestEncodings.encode("gzip", Arrays.stream(chunks).map(Buffer::buffer).toList()).chunks();
    }

    private static void awaitSize(List<?> list, int size) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (list.size() < size && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
    }

    /**
     * A plugin's body as a mock: the handlers Core registers on it, for the test to call as the plugin would.
     */
    @SuppressWarnings("unchecked")
    private static final class PluginBody {

        private final ReadStream<Buffer> body = mock(ReadStream.class);
        private final CompletableFuture<Handler<Buffer>> data = new CompletableFuture<>();
        private final CompletableFuture<Handler<Void>> end = new CompletableFuture<>();
        private final CompletableFuture<Handler<Throwable>> error = new CompletableFuture<>();

        PluginBody() {
            when(body.exceptionHandler(any())).thenAnswer(invocation -> {
                error.complete(invocation.getArgument(0));
                return body;
            });
            when(body.handler(any())).thenAnswer(invocation -> {
                data.complete(invocation.getArgument(0));
                return body;
            });
            when(body.endHandler(any())).thenAnswer(invocation -> {
                end.complete(invocation.getArgument(0));
                return body;
            });
        }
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
