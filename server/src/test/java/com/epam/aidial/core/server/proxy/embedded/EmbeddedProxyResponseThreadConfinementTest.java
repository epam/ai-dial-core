package com.epam.aidial.core.server.proxy.embedded;

import com.epam.aidial.core.plugin.Response;
import com.epam.aidial.core.server.util.TestEncodings;
import io.netty.handler.codec.compression.DecompressionException;
import io.vertx.core.Context;
import io.vertx.core.Handler;
import io.vertx.core.MultiMap;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.impl.ContextInternal;
import io.vertx.core.streams.ReadStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

class EmbeddedProxyResponseThreadConfinementTest {

    private static Vertx vertx;

    @BeforeAll
    static void startVertx() {
        vertx = Vertx.vertx();
    }

    @AfterAll
    static void stopVertx() throws Exception {
        vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @ParameterizedTest
    @ValueSource(strings = {"gzip", "gzip-truncated"})
    void testDecodingAndFlowControlStayOnRequestLoopWhenPluginEmitsOffLoop(String encoding) throws Exception {
        String plain = "data: {\"content\":\"thread confined\"}\n\n";
        TestEncodings.Encoded encoded = TestEncodings.encode(encoding, List.of(Buffer.buffer(plain)));
        Buffer compressed = Buffer.buffer();
        encoded.chunks().forEach(compressed::appendBuffer);
        List<Thread> decodingThreads = new CopyOnWriteArrayList<>();
        // Five bytes are only part of the gzip header: the real decoder must ask the source for another chunk.
        Buffer header = recordDecoding(compressed.getBuffer(0, 5), decodingThreads);
        Buffer remainder = recordDecoding(compressed.getBuffer(5, compressed.length()), decodingThreads);
        Source source = new Source();
        Response answer = mock(Response.class);
        when(answer.headers()).thenReturn(MultiMap.caseInsensitiveMultiMap().add(HttpHeaders.CONTENT_ENCODING, encoded.header()));
        when(answer.body()).thenReturn(source.stream);
        ContextInternal request = ((ContextInternal) vertx.getOrCreateContext()).duplicate();
        AtomicReference<Thread> requestThread = new AtomicReference<>();
        List<Thread> downstreamThreads = new CopyOnWriteArrayList<>();
        List<Context> downstreamContexts = new CopyOnWriteArrayList<>();
        Buffer content = Buffer.buffer();
        CompletableFuture<Void> ready = new CompletableFuture<>();
        CompletableFuture<Throwable> finished = new CompletableFuture<>();
        boolean truncated = encoding.equals("gzip-truncated");
        request.runOnContext(ignored -> {
            try {
                requestThread.set(Thread.currentThread());
                EmbeddedProxyResponse response = new EmbeddedProxyResponse(answer, request, () -> { });
                response.exceptionHandler(error -> {
                    downstreamThreads.add(Thread.currentThread());
                    downstreamContexts.add(Vertx.currentContext());
                    finished.complete(error);
                }).endHandler(end -> {
                    downstreamThreads.add(Thread.currentThread());
                    downstreamContexts.add(Vertx.currentContext());
                    finished.complete(null);
                }).handler(chunk -> {
                    downstreamThreads.add(Thread.currentThread());
                    downstreamContexts.add(Vertx.currentContext());
                    content.appendBuffer(chunk);
                    if (!truncated) {
                        response.pause();
                    }
                }).resume();
                ready.complete(null);
            } catch (Throwable error) {
                ready.completeExceptionally(error);
            }
        });
        ready.get(5, TimeUnit.SECONDS);

        CompletableFuture<Void> emitted = new CompletableFuture<>();
        Thread emitter = new Thread(() -> {
            try {
                source.data.get().handle(header);
                source.replenished.get(5, TimeUnit.SECONDS);
                source.data.get().handle(remainder);
                source.end.get().handle(null);
                emitted.complete(null);
            } catch (Throwable error) {
                emitted.completeExceptionally(error);
            }
        }, "plugin-body-emitter");
        emitter.setDaemon(true);
        emitter.start();
        emitted.get(5, TimeUnit.SECONDS);
        Throwable failure = finished.get(5, TimeUnit.SECONDS);

        assertEquals(plain, content.toString(), "decoded content was lost while crossing threads");
        if (truncated) {
            assertInstanceOf(DecompressionException.class, failure);
        } else {
            assertNull(failure);
        }
        assertOnRequestLoop("downstream callbacks", downstreamThreads, requestThread.get(), emitter);
        downstreamContexts.forEach(context -> assertSame(request, context, "downstream callback lost request context"));
        // Downstream context alone misses a decoder placed before RequestContextStream. Check the input and controls too.
        // In the truncated case pause comes from decoder failure, not from a reader explicitly pausing the stream.
        assertAll(
                () -> assertOnRequestLoop("Buffer.getBytes", decodingThreads, requestThread.get(), emitter),
                () -> assertOnRequestLoop("source.pause", source.pauseThreads, requestThread.get(), emitter),
                () -> assertOnRequestLoop("source.fetch", source.fetchThreads, requestThread.get(), emitter)
        );
    }

    private static Buffer recordDecoding(Buffer compressed, List<Thread> threads) {
        Buffer recorded = spy(compressed);
        doAnswer(invocation -> {
            threads.add(Thread.currentThread());
            return invocation.callRealMethod();
        }).when(recorded).getBytes();
        return recorded;
    }

    private static void assertOnRequestLoop(String boundary, List<Thread> threads, Thread requestThread, Thread emitter) {
        assertFalse(threads.isEmpty(), boundary + " was not reached");
        threads.forEach(thread -> {
            assertSame(requestThread, thread, boundary + " ran off the request event-loop thread");
            assertNotSame(emitter, thread, boundary + " ran on the plugin emitter");
        });
    }

    private static final class Source {

        private final ReadStream<Buffer> stream;
        private final AtomicReference<Handler<Buffer>> data = new AtomicReference<>();
        private final AtomicReference<Handler<Void>> end = new AtomicReference<>();
        private final CompletableFuture<Void> replenished = new CompletableFuture<>();
        private final List<Thread> pauseThreads = new CopyOnWriteArrayList<>();
        private final List<Thread> fetchThreads = new CopyOnWriteArrayList<>();

        @SuppressWarnings("unchecked")
        private Source() {
            stream = mock(ReadStream.class);
            when(stream.handler(any())).thenAnswer(invocation -> {
                data.set(invocation.getArgument(0));
                return stream;
            });
            when(stream.endHandler(any())).thenAnswer(invocation -> {
                end.set(invocation.getArgument(0));
                return stream;
            });
            when(stream.pause()).thenAnswer(invocation -> {
                pauseThreads.add(Thread.currentThread());
                return stream;
            });
            when(stream.fetch(anyLong())).thenAnswer(invocation -> {
                fetchThreads.add(Thread.currentThread());
                replenished.complete(null);
                return stream;
            });
        }
    }
}
