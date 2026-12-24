package com.epam.aidial.core.server.proxy.embedded;

import com.epam.aidial.core.plugin.Response;
import com.epam.aidial.core.server.util.TestEncodings;
import io.netty.handler.codec.compression.DecompressionException;
import io.vertx.core.Handler;
import io.vertx.core.MultiMap;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.impl.ContextInternal;
import io.vertx.core.streams.ReadStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verifyNoInteractions;

class DecodingStreamLateEventsTest {

    private static Vertx vertx;

    private ContextInternal context;

    @BeforeAll
    static void startVertx() {
        vertx = Vertx.vertx();
    }

    @AfterAll
    static void stopVertx() throws Exception {
        vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @BeforeEach
    void setUp() {
        context = (ContextInternal) vertx.getOrCreateContext();
    }

    @Test
    void testDecodingFailureIgnoresLateChunksEndsAndFailures() throws Exception {
        ControlledSource source = new ControlledSource();
        DecodingStream stream = DecodingStream.of(gzipHeaders(), source, context);
        List<String> read = new ArrayList<>();
        List<Throwable> failures = new ArrayList<>();
        AtomicInteger ends = new AtomicInteger();
        Buffer invalid = TestEncodings.encode("gzip-invalid", List.of(Buffer.buffer("invalid"))).chunks().getFirst();
        Buffer late = spy(TestEncodings.encode("gzip", List.of(Buffer.buffer("late data"))).chunks().getFirst());
        try {
            onContext(() -> {
                stream.exceptionHandler(failures::add).endHandler(ignored -> ends.incrementAndGet())
                        .handler(chunk -> read.add(chunk.toString())).resume();
                source.emit(invalid);
            });
            assertEquals(1, failures.size(), "the invalid chunk must fail decoding once");
            Throwable original = assertInstanceOf(DecompressionException.class, failures.getFirst());
            assertEquals(List.of(), read);
            assertEquals(0, ends.get());

            onContext(() -> emitLateEvents(source, late));

            assertAll(
                    () -> assertEquals(List.of(), read, "a failed stream must not deliver late data"),
                    () -> assertEquals(0, ends.get(), "a failed stream must not successfully end"),
                    () -> assertEquals(List.of(original), failures, "late events must not report duplicate failures"),
                    // A closed Netty decoder can hide a missing chunk guard from output-only assertions.
                    () -> verifyNoInteractions(late)
            );
        } finally {
            onContext(stream::close);
        }
    }

    @Test
    void testDiscardIgnoresLateChunksEndsAndFailures() throws Exception {
        ControlledSource source = new ControlledSource();
        AtomicInteger cancellations = new AtomicInteger();
        EmbeddedProxyResponse response = new EmbeddedProxyResponse(new Answer(source, cancellations), context, () -> {});
        List<String> read = new ArrayList<>();
        List<Throwable> failures = new ArrayList<>();
        AtomicInteger ends = new AtomicInteger();
        List<Buffer> encoded = TestEncodings.encode("gzip", List.of(Buffer.buffer("before discard"), Buffer.buffer("late data"))).chunks();
        Buffer late = spy(encoded.get(1));
        try {
            onContext(() -> {
                response.exceptionHandler(failures::add).endHandler(ignored -> ends.incrementAndGet())
                        .handler(chunk -> read.add(chunk.toString())).resume();
                source.emit(encoded.getFirst());
            });
            assertEquals(List.of("before discard"), read, "the response must be actively decoding before discard");
            assertEquals(List.of(), failures);
            assertEquals(0, ends.get());

            onContext(response::discard);
            assertEquals(1, cancellations.get(), "discard must cancel the plugin answer");
            onContext(() -> emitLateEvents(source, late));

            assertAll(
                    () -> assertEquals(List.of("before discard"), read, "discard must prevent late data delivery"),
                    () -> assertEquals(0, ends.get(), "a discarded response must not successfully end"),
                    () -> assertEquals(List.of(), failures, "late events after discard must not notify a failure"),
                    () -> verifyNoInteractions(late)
            );
        } finally {
            onContext(response::discard);
        }
    }

    private static void emitLateEvents(ControlledSource source, Buffer chunk) {
        source.emit(chunk);
        source.end();
        source.fail(new IllegalStateException("first late failure"));
        source.emit(chunk);
        source.end();
        source.fail(new IllegalStateException("second late failure"));
    }

    private void onContext(Runnable action) throws Exception {
        CompletableFuture<Void> result = new CompletableFuture<>();
        context.runOnContext(ignored -> {
            try {
                action.run();
                result.complete(null);
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
        });
        result.get(5, TimeUnit.SECONDS);
    }

    private static MultiMap gzipHeaders() {
        return MultiMap.caseInsensitiveMultiMap().add(HttpHeaders.CONTENT_ENCODING, "gzip");
    }

    private record Answer(ControlledSource body, AtomicInteger cancellations) implements Response {

        @Override
        public int statusCode() {
            return 200;
        }

        @Override
        public MultiMap headers() {
            return gzipHeaders();
        }

        @Override
        public void cancel() {
            cancellations.incrementAndGet();
        }
    }

    // Captured callbacks can emit even after pause or cancellation, as a plugin with in-flight events may do.
    private static final class ControlledSource implements ReadStream<Buffer> {

        private Handler<Buffer> chunkHandler;
        private Handler<Void> endHandler;
        private Handler<Throwable> exceptionHandler;

        void emit(Buffer chunk) {
            chunkHandler.handle(chunk);
        }

        void end() {
            endHandler.handle(null);
        }

        void fail(Throwable failure) {
            exceptionHandler.handle(failure);
        }

        @Override
        public ControlledSource exceptionHandler(Handler<Throwable> handler) {
            exceptionHandler = handler;
            return this;
        }

        @Override
        public ControlledSource handler(Handler<Buffer> handler) {
            chunkHandler = handler;
            return this;
        }

        @Override
        public ControlledSource pause() {
            return this;
        }

        @Override
        public ControlledSource resume() {
            return this;
        }

        @Override
        public ControlledSource fetch(long amount) {
            return this;
        }

        @Override
        public ControlledSource endHandler(Handler<Void> handler) {
            endHandler = handler;
            return this;
        }
    }
}
