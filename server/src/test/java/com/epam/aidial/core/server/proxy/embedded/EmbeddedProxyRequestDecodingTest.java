package com.epam.aidial.core.server.proxy.embedded;

import com.epam.aidial.core.plugin.Plugin;
import com.epam.aidial.core.plugin.Response;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.proxy.ProxyResponse;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.TestEncodings;
import io.vertx.core.Context;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.MultiMap;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.impl.ContextInternal;
import io.vertx.core.streams.ReadStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The {@link ProxyResponse} of a plugin whose answer has a {@code Content-Encoding} reads as an HTTP origin's does:
 * whatever Core's code reads through it, its headers, its whole body or its stream, sees the decoded body for an
 * encoding Core's Vert.x client decodes for an HTTP origin ({@link TestEncodings#DECODED}), and the answer as the plugin
 * gave it for any other encoding.
 */
class EmbeddedProxyRequestDecodingTest {

    private static final List<Buffer> PLAIN = IntStream.range(0, 3)
            .mapToObj(i -> Buffer.buffer("data: {\"index\":" + i + ",\"content\":\"chunk " + i + "\"}\n\n"))
            .toList();
    private static final String PLAIN_TEXT = String.join("", PLAIN.stream().map(Buffer::toString).toList());

    private static Vertx vertx;

    private final ProxyContext pass = mock(ProxyContext.class);
    private ContextInternal context;

    static List<String> decoded() {
        return TestEncodings.DECODED;
    }

    static List<String> undecodable() {
        return List.of("gzip-invalid", "gzip-truncated", "deflate-truncated", "gzip-concatenated", "gzip-concatenated-joined",
                "deflate-trailing");
    }

    @BeforeAll
    static void startVertx() {
        vertx = Vertx.vertx();
    }

    @AfterAll
    static void stopVertx() {
        vertx.close();
    }

    @BeforeEach
    void setUp() {
        when(pass.getRequestTree()).thenReturn(ProxyUtil.MAPPER.createObjectNode());
        when(pass.getResponse()).thenReturn(mock(HttpServerResponse.class));
        context = (ContextInternal) vertx.getOrCreateContext();
    }

    @ParameterizedTest
    @MethodSource("decoded")
    void testHeadersDescribeTheDecodedBody(String encoding) throws Exception {
        TestEncodings.Encoded encoded = TestEncodings.encode(encoding, PLAIN);

        ProxyResponse response = send(new Answer(encoded, context));

        assertEquals(200, response.statusCode());
        assertNull(response.getHeader(HttpHeaders.CONTENT_ENCODING));
        assertNull(response.getHeader(HttpHeaders.CONTENT_LENGTH));
        assertFalse(response.headers().contains(HttpHeaders.CONTENT_ENCODING), response.headers().toString());
        assertFalse(response.headers().contains(HttpHeaders.CONTENT_LENGTH), response.headers().toString());
        assertEquals("text/event-stream", response.getHeader(HttpHeaders.CONTENT_TYPE));
        assertEquals("kept", response.getHeader("X-Plugin-Header"));
    }

    @ParameterizedTest
    @MethodSource("decoded")
    void testWholeBodyDecoded(String encoding) throws Exception {
        ProxyResponse response = send(new Answer(TestEncodings.encode(encoding, PLAIN), context));

        assertEquals(PLAIN_TEXT, await(onContext(response::body)).toString());
    }

    // decoded as it arrives, not once the plugin's body has ended: an SSE event reaches Core when the plugin sends it
    @ParameterizedTest
    @MethodSource("decoded")
    void testStreamDecodedAsItArrives(String encoding) throws Exception {
        Answer answer = new Answer(TestEncodings.encode(encoding, PLAIN), context);
        answer.body.holdAfter(1);
        ProxyResponse response = send(answer);
        Buffer read = Buffer.buffer();

        onContext(() -> response.handler(read::appendBuffer).resume());

        awaitCondition(() -> onContextValue(read::toString).equals(PLAIN.getFirst().toString()));
        Promise<Void> ended = Promise.promise();
        onContext(() -> {
            response.endHandler(ended::complete);
            answer.body.release();
            return null;
        });
        await(ended.future());
        assertEquals(PLAIN_TEXT, onContextValue(read::toString));
    }

    // the reader's pause reaches the plugin: Core does not drain a body nobody reads into memory
    @ParameterizedTest
    @MethodSource("decoded")
    void testPauseHoldsThePluginBack(String encoding) throws Exception {
        List<Buffer> many = IntStream.range(0, 1000)
                .mapToObj(i -> Buffer.buffer("data: {\"index\":" + i + ",\"content\":\"" + "x".repeat(64) + "\"}\n\n"))
                .toList();
        TestEncodings.Encoded encoded = TestEncodings.encode(encoding, many);
        Answer answer = new Answer(encoded, context);
        ProxyResponse response = send(answer);
        AtomicInteger chunks = new AtomicInteger();
        Buffer read = Buffer.buffer();

        onContext(() -> response.pause().handler(chunk -> {
            chunks.incrementAndGet();
            read.appendBuffer(chunk);
        }));
        Thread.sleep(200);

        assertEquals(0, chunks.get(), "a paused answer emitted");
        int emitted = onContextValue(() -> answer.body.emitted);
        assertTrue(emitted < encoded.chunks().size() / 2, "the plugin emitted " + emitted + " of " + encoded.chunks().size() + " chunks to a paused reader");

        Promise<Void> ended = Promise.promise();
        onContext(() -> response.endHandler(ended::complete).resume());
        await(ended.future());
        assertEquals(String.join("", many.stream().map(Buffer::toString).toList()), onContextValue(read::toString));
    }

    // fetch(n) on a paused answer hands the reader n decoded chunks, an event each here, and no more until it asks again
    @ParameterizedTest
    @MethodSource("decoded")
    void testFetchHandsOverAsManyChunksAsAsked(String encoding) throws Exception {
        ProxyResponse response = send(new Answer(TestEncodings.encode(encoding, PLAIN), context));
        List<String> read = new ArrayList<>();
        onContext(() -> response.pause().handler(chunk -> read.add(chunk.toString())));

        onContext(() -> response.fetch(1));
        awaitCondition(() -> onContextValue(read::size) >= 1);
        Thread.sleep(200);
        assertEquals(List.of(PLAIN.get(0).toString()), onContextValue(() -> List.copyOf(read)));

        onContext(() -> response.fetch(1));
        awaitCondition(() -> onContextValue(read::size) >= 2);
        Thread.sleep(200);
        assertEquals(List.of(PLAIN.get(0).toString(), PLAIN.get(1).toString()), onContextValue(() -> List.copyOf(read)));

        Promise<Void> ended = Promise.promise();
        onContext(() -> response.endHandler(ended::complete).fetch(Long.MAX_VALUE));
        await(ended.future());
        assertEquals(PLAIN.stream().map(Buffer::toString).toList(), onContextValue(() -> List.copyOf(read)));
    }

    @ParameterizedTest
    @MethodSource("undecodable")
    void testUndecodableBodyFailsTheRead(String encoding) throws Exception {
        ProxyResponse whole = send(new Answer(TestEncodings.encode(encoding, PLAIN), context));

        assertThrows(ExecutionException.class, () -> await(onContext(whole::body)));
    }

    @ParameterizedTest
    @MethodSource("undecodable")
    void testUndecodableStreamFailsWithoutEnding(String encoding) throws Exception {
        ProxyResponse streamed = send(new Answer(TestEncodings.encode(encoding, PLAIN), context));
        Promise<Void> outcome = Promise.promise();

        onContext(() -> streamed.exceptionHandler(outcome::tryFail).endHandler(ignored -> outcome.tryComplete()).handler(chunk -> {
        }).resume());

        assertThrows(ExecutionException.class, () -> await(outcome.future()), "the stream ended as if it were whole");
    }

    // as on any stream Core reads, a reader's handler that throws is reported on the request's context, not dropped
    @ParameterizedTest
    @MethodSource("decoded")
    void testReaderFailureReportedToTheContext(String encoding) throws Exception {
        ProxyResponse response = send(new Answer(TestEncodings.encode(encoding, PLAIN), context));
        IllegalStateException thrown = new IllegalStateException("the reader failed");
        Promise<Throwable> reported = Promise.promise();
        context.exceptionHandler(reported::tryComplete);

        onContext(() -> response.handler(chunk -> {
            throw thrown;
        }).resume());

        assertEquals(thrown, await(reported.future()));
    }

    // a failure before the reader listens still reaches the exception handler it sets later
    @Test
    void testFailureReportedToLateExceptionHandler() throws Exception {
        ProxyResponse response = send(new Answer(TestEncodings.encode("gzip-invalid", PLAIN), context));
        onContext(() -> response.handler(chunk -> {
        }).resume());
        Thread.sleep(200);
        Promise<Void> failed = Promise.promise();

        onContext(() -> response.exceptionHandler(failed::fail));

        assertThrows(ExecutionException.class, () -> await(failed.future()));
    }

    // an answer with an encoding and no bytes at all has no compressed stream to end: it is an empty body
    @ParameterizedTest
    @MethodSource("decoded")
    void testEmptyBodyEnds(String encoding) throws Exception {
        String header = TestEncodings.encode(encoding, PLAIN).header();

        ProxyResponse response = send(new Answer(new TestEncodings.Encoded(header, List.of()), context));

        assertEquals(0, await(onContext(response::body)).length());
    }

    @ParameterizedTest
    @MethodSource("decoded")
    void testDiscardCancelsThePluginsAnswerOnce(String encoding) throws Exception {
        Answer answer = new Answer(TestEncodings.encode(encoding, PLAIN), context);
        ProxyResponse response = send(answer);

        onContext(() -> {
            response.discard();
            response.discard();
            return null;
        });

        assertEquals(1, answer.cancelled.get());
    }

    // as for an HTTP origin, an encoding Core does not decode reaches Core's code as the plugin gave it
    @ParameterizedTest
    @ValueSource(strings = {"br", "zstd", "compress", "identity-ish"})
    void testOtherEncodingReadAsGiven(String encoding) throws Exception {
        List<Buffer> opaque = List.of(Buffer.buffer(new byte[] {(byte) 0x8b, 0x00, 0x7f}), Buffer.buffer("rest"));
        TestEncodings.Encoded encoded = TestEncodings.encode(encoding, opaque);

        ProxyResponse response = send(new Answer(encoded, context));

        assertEquals(encoding, response.getHeader(HttpHeaders.CONTENT_ENCODING));
        assertEquals(Integer.toString(encoded.length()), response.getHeader(HttpHeaders.CONTENT_LENGTH));
        Buffer expected = Buffer.buffer();
        opaque.forEach(expected::appendBuffer);
        assertEquals(expected, await(onContext(response::body)));
    }

    private ProxyResponse send(Response answer) throws Exception {
        Plugin plugin = (call, host) -> Future.succeededFuture(answer);
        EmbeddedProxyRequest request = new EmbeddedProxyRequest(context, pass, () -> plugin, HttpMethod.POST,
                "dial-plugin://p1", "dial-plugin://p1/openai/deployments/m/chat/completions");
        return await(onContext(() -> request.send(Buffer.buffer("{}"))));
    }

    private <T> T onContext(Supplier<T> action) throws Exception {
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

    private <T> T onContextValue(Supplier<T> read) {
        try {
            return onContext(read);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void awaitCondition(Supplier<Boolean> condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (!condition.get()) {
            assertTrue(System.currentTimeMillis() < deadline, "condition not met in 5 s");
            Thread.sleep(10);
        }
    }

    private static <T> T await(Future<T> future) throws Exception {
        return future.toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    /**
     * A plugin's answer: {@code 200} with the encoded body, its {@code Content-Encoding} and {@code Content-Length}, and
     * headers Core must keep.
     */
    private static final class Answer implements Response {

        private final MultiMap headers = MultiMap.caseInsensitiveMultiMap();
        private final ChunkStream body;
        private final AtomicInteger cancelled = new AtomicInteger();

        Answer(TestEncodings.Encoded encoded, Context context) {
            headers.add(HttpHeaders.CONTENT_TYPE, "text/event-stream")
                    .add(HttpHeaders.CONTENT_ENCODING, encoded.header())
                    .add(HttpHeaders.CONTENT_LENGTH, Integer.toString(encoded.length()))
                    .add("X-Plugin-Header", "kept");
            body = new ChunkStream(encoded.chunks(), context);
        }

        @Override
        public int statusCode() {
            return 200;
        }

        @Override
        public MultiMap headers() {
            return headers;
        }

        @Override
        public ReadStream<Buffer> body() {
            return body;
        }

        @Override
        public void cancel() {
            cancelled.incrementAndGet();
        }
    }

    /**
     * A plugin's body as the {@code Plugin} contract has it: emitted on the request's context, one chunk per task, while
     * there is demand, then ended. {@link #holdAfter} stops it after that many chunks until {@link #release}. Starts
     * paused, as a plugin's body may be handed over.
     */
    private static final class ChunkStream implements ReadStream<Buffer> {

        private final Deque<Buffer> chunks;
        private final Context context;
        private Handler<Buffer> handler;
        private Handler<Void> endHandler;
        private long demand;
        private int holdAfter = Integer.MAX_VALUE;
        private int emitted;
        private boolean ended;
        private boolean scheduled;

        ChunkStream(List<Buffer> chunks, Context context) {
            this.chunks = new ArrayDeque<>(new ArrayList<>(chunks));
            this.context = context;
        }

        void holdAfter(int count) {
            holdAfter = count;
        }

        void release() {
            holdAfter = Integer.MAX_VALUE;
            schedule();
        }

        @Override
        public ReadStream<Buffer> exceptionHandler(Handler<Throwable> handler) {
            return this;
        }

        @Override
        public ReadStream<Buffer> handler(Handler<Buffer> handler) {
            this.handler = handler;
            schedule();
            return this;
        }

        @Override
        public ReadStream<Buffer> pause() {
            demand = 0;
            return this;
        }

        @Override
        public ReadStream<Buffer> resume() {
            return fetch(Long.MAX_VALUE);
        }

        @Override
        public ReadStream<Buffer> fetch(long amount) {
            demand = demand + amount < 0 ? Long.MAX_VALUE : demand + amount;
            schedule();
            return this;
        }

        @Override
        public ReadStream<Buffer> endHandler(Handler<Void> endHandler) {
            this.endHandler = endHandler;
            schedule();
            return this;
        }

        private void schedule() {
            if (!scheduled) {
                scheduled = true;
                context.runOnContext(ignored -> step());
            }
        }

        // one chunk per task, so a reader's pause lands between chunks as it does between an upstream's reads
        private void step() {
            scheduled = false;
            if (ended || handler == null || demand == 0 || emitted >= holdAfter) {
                return;
            }
            if (chunks.isEmpty()) {
                if (endHandler != null) {
                    ended = true;
                    endHandler.handle(null);
                }
                return;
            }
            if (demand != Long.MAX_VALUE) {
                demand--;
            }
            emitted++;
            handler.handle(chunks.poll());
            schedule();
        }
    }
}
