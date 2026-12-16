package com.epam.aidial.core.server.proxy.embedded;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import com.epam.aidial.core.plugin.Plugin;
import com.epam.aidial.core.plugin.Response;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.proxy.ProxyResponse;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.TestEncodings;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.compression.DecompressionException;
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
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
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
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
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

    static List<String> chunkedDecoded() {
        List<String> encodings = new ArrayList<>(decoded());
        encodings.add("gzip-concatenated");
        return encodings;
    }

    static List<String> undecodable() {
        return List.of("gzip-invalid", "gzip-truncated", "deflate-truncated", "gzip-trailing",
                "gzip-concatenated-truncated", "gzip-concatenated-truncated-joined",
                "gzip-concatenated-cut-in-header", "gzip-concatenated-cut-in-data", "gzip-concatenated-invalid-trailer",
                "deflate-trailing", "deflate-trailing-separate", "deflate-raw-trailing", "deflate-raw-trailing-separate",
                "gzip-cut-in-header", "gzip-cut-in-data", "gzip-cut-in-trailer", "deflate-raw-truncated",
                "snappy-invalid");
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

    @ParameterizedTest
    @ValueSource(strings = {"gzip-concatenated", "gzip-concatenated-joined"})
    void testConcatenatedGzipBodyDecoded(String encoding) throws Exception {
        Answer answer = new Answer(TestEncodings.encode(encoding, PLAIN), context);
        ProxyResponse response = send(answer);

        assertEquals(PLAIN_TEXT, await(onContext(response::body)).toString());
        assertNull(response.getHeader(HttpHeaders.CONTENT_ENCODING));
        assertNull(response.getHeader(HttpHeaders.CONTENT_LENGTH));
        assertEquals(0, onContextValue(answer.cancelled::get));
    }

    @ParameterizedTest
    @ValueSource(strings = {"gzip-concatenated", "gzip-concatenated-joined"})
    void testConcatenatedGzipStreamDecoded(String encoding) throws Exception {
        Answer answer = new Answer(TestEncodings.encode(encoding, PLAIN), context);
        ProxyResponse response = send(answer);
        Buffer read = Buffer.buffer();
        Promise<Void> ended = Promise.promise();

        onContext(() -> response.exceptionHandler(ended::tryFail).endHandler(ended::tryComplete)
                .handler(read::appendBuffer).resume());

        await(ended.future());
        assertEquals(PLAIN_TEXT, onContextValue(read::toString));
        assertEquals(0, onContextValue(answer.cancelled::get));
    }

    // as for an HTTP origin, a final incomplete snappy frame is discarded, not a failure of the decoded body
    @Test
    void testTruncatedSnappyBodyKeepsCompleteFrames() throws Exception {
        Answer answer = new Answer(TestEncodings.encode("snappy-truncated", PLAIN), context);
        ProxyResponse response = send(answer);

        assertEquals(PLAIN.get(0).toString() + PLAIN.get(1).toString(), await(onContext(response::body)).toString());
        assertEquals(0, onContextValue(answer.cancelled::get));
    }

    @Test
    void testTruncatedSnappyStreamEndsAfterCompleteFrames() throws Exception {
        Answer answer = new Answer(TestEncodings.encode("snappy-truncated", PLAIN), context);
        ProxyResponse response = send(answer);
        List<String> read = new ArrayList<>();
        Promise<Void> ended = Promise.promise();
        AtomicInteger ends = new AtomicInteger();

        onContext(() -> response.exceptionHandler(ended::tryFail).endHandler(ignored -> {
            ends.incrementAndGet();
            ended.tryComplete();
        }).handler(chunk -> read.add(chunk.toString())).resume());

        await(ended.future());
        assertEquals(List.of(PLAIN.get(0).toString(), PLAIN.get(1).toString()), onContextValue(() -> List.copyOf(read)));
        assertEquals(1, ends.get());
        assertEquals(0, onContextValue(answer.cancelled::get));
    }

    // decoded as it arrives, not once the plugin's body has ended: an SSE event reaches Core when the plugin sends it
    @ParameterizedTest
    @MethodSource("chunkedDecoded")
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
    @MethodSource("chunkedDecoded")
    void testPauseHoldsThePluginBack(String encoding) throws Exception {
        List<Buffer> many = IntStream.range(0, 1000)
                .mapToObj(i -> Buffer.buffer("data: {\"index\":" + i + ",\"content\":\"" + "x".repeat(64) + "\"}\n\n"))
                .toList();
        TestEncodings.Encoded encoded = TestEncodings.encode(encoding, many);
        Answer answer = new Answer(encoded, context);
        ProxyResponse response = send(answer);
        AtomicInteger chunks = new AtomicInteger();
        Buffer read = Buffer.buffer();
        Promise<Integer> paused = Promise.promise();
        Promise<Void> fetched = Promise.promise();

        onContext(() -> response.handler(chunk -> {
            read.appendBuffer(chunk);
            if (chunks.incrementAndGet() == 1) {
                response.pause();
                paused.complete(answer.body.emitted);
            } else if (chunks.get() == 2) {
                fetched.complete();
            }
        }).resume());
        int emittedAtPause = await(paused.future());
        assertTrue(emittedAtPause > 0, "the plugin must be emitting before the reader pauses");
        await(onContext(this::afterTwoContextTurns));

        assertEquals(emittedAtPause, onContextValue(() -> answer.body.emitted), "the plugin kept emitting after its reader paused");
        assertEquals(1, chunks.get(), "a paused answer emitted another decoded chunk");
        assertEquals(many.getFirst().toString(), onContextValue(read::toString));

        onContext(() -> response.fetch(1));
        await(fetched.future());
        await(onContext(this::afterTwoContextTurns));
        assertEquals(2, chunks.get(), "fetch(1) after pausing must deliver only one more decoded chunk");
        assertEquals(emittedAtPause + 1, onContextValue(() -> answer.body.emitted), "fetch(1) restarted unrestricted source emissions");
        assertEquals(many.get(0).toString() + many.get(1).toString(), onContextValue(read::toString));

        Promise<Void> ended = Promise.promise();
        onContext(() -> response.endHandler(ended::complete).resume());
        await(ended.future());
        assertEquals(String.join("", many.stream().map(Buffer::toString).toList()), onContextValue(read::toString));
    }

    // fetch(n) on a paused answer hands the reader n decoded chunks, an event each here, and no more until it asks again
    @ParameterizedTest
    @MethodSource("chunkedDecoded")
    void testFetchHandsOverAsManyChunksAsAsked(String encoding) throws Exception {
        ProxyResponse response = send(new Answer(TestEncodings.encode(encoding, PLAIN), context));
        List<String> read = new ArrayList<>();
        Promise<Void> first = Promise.promise();
        Promise<Void> second = Promise.promise();
        onContext(() -> response.pause().handler(chunk -> {
            read.add(chunk.toString());
            if (read.size() == 1) {
                first.complete();
            } else if (read.size() == 2) {
                second.complete();
            }
        }));

        onContext(() -> response.fetch(1));
        await(first.future());
        await(onContext(this::afterTwoContextTurns));
        assertEquals(List.of(PLAIN.get(0).toString()), onContextValue(() -> List.copyOf(read)));

        onContext(() -> response.fetch(1));
        await(second.future());
        await(onContext(this::afterTwoContextTurns));
        assertEquals(List.of(PLAIN.get(0).toString(), PLAIN.get(1).toString()), onContextValue(() -> List.copyOf(read)));

        Promise<Void> ended = Promise.promise();
        onContext(() -> response.endHandler(ended::complete).fetch(Long.MAX_VALUE));
        await(ended.future());
        assertEquals(PLAIN.stream().map(Buffer::toString).toList(), onContextValue(() -> List.copyOf(read)));
    }

    @ParameterizedTest
    @MethodSource("undecodable")
    void testUndecodableBodyFailsTheRead(String encoding) throws Exception {
        Answer answer = new Answer(TestEncodings.encode(encoding, PLAIN), context);
        ProxyResponse whole = send(answer);

        assertThrows(ExecutionException.class, () -> await(onContext(whole::body)));
        // the plugin is told its body is read no more
        assertEquals(1, onContextValue(answer.cancelled::get));
    }

    @ParameterizedTest
    @ValueSource(strings = {"gzip-invalid", "gzip-truncated"})
    void testUndecodableBodyLogsTheDecodingFailure(String encoding) throws Exception {
        ProxyResponse response = send(new Answer(TestEncodings.encode(encoding, PLAIN), context));
        Logger logger = (Logger) LoggerFactory.getLogger(DecodingStream.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            ExecutionException failure = assertThrows(ExecutionException.class, () -> await(onContext(response::body)));
            assertInstanceOf(DecompressionException.class, failure.getCause());
            // Read the captured events on the request loop, after failure handling has finished.
            List<ILoggingEvent> warnings = onContext(() -> appender.list.stream()
                    .filter(event -> event.getLevel() == Level.WARN).toList());

            assertEquals(1, warnings.size(), "a failed whole-body decode must log its cause once at warn");
            ILoggingEvent warning = warnings.getFirst();
            ThrowableProxy cause = assertInstanceOf(ThrowableProxy.class, warning.getThrowableProxy());
            assertSame(failure.getCause(), cause.getThrowable(), "the warning must retain the decoding failure and its stack trace");
            assertTrue(cause.getStackTraceElementProxyArray().length > 0, "the warning must include the decoding stack trace");
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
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

    // a failure the plugin's body reports after its end is not the body's: the reader, told of the end, is told no more
    @Test
    @SuppressWarnings("unchecked")
    void testSourceFailureAfterTheEndNotReported() {
        ReadStream<Buffer> source = mock(ReadStream.class);
        DecodingStream stream = DecodingStream.of(gzipHeaders(), source, context);
        List<Throwable> failures = new ArrayList<>();
        AtomicInteger ends = new AtomicInteger();
        Buffer read = Buffer.buffer();
        stream.exceptionHandler(failures::add).endHandler(ignored -> ends.incrementAndGet()).handler(read::appendBuffer);
        ArgumentCaptor<Handler<Buffer>> emit = ArgumentCaptor.forClass(Handler.class);
        ArgumentCaptor<Handler<Void>> end = ArgumentCaptor.forClass(Handler.class);
        ArgumentCaptor<Handler<Throwable>> fail = ArgumentCaptor.forClass(Handler.class);
        verify(source).handler(emit.capture());
        verify(source).endHandler(end.capture());
        verify(source).exceptionHandler(fail.capture());
        TestEncodings.encode("gzip", PLAIN).chunks().forEach(emit.getValue()::handle);
        end.getValue().handle(null);

        fail.getValue().handle(new IllegalStateException("a late failure"));

        assertEquals(PLAIN_TEXT, read.toString());
        assertEquals(1, ends.get());
        assertEquals(List.of(), failures);
    }

    // an Error out of decoding, as of a body inflating beyond the memory there is, fails the body as any other failure
    @Test
    @SuppressWarnings("unchecked")
    void testErrorWhileDecodingFailsTheBody() {
        ReadStream<Buffer> source = mock(ReadStream.class);
        DecodingStream stream = DecodingStream.of(gzipHeaders(), source, context);
        ArgumentCaptor<Handler<Buffer>> emit = ArgumentCaptor.forClass(Handler.class);
        List<Throwable> failures = new ArrayList<>();
        stream.exceptionHandler(failures::add).handler(chunk -> {
        });
        verify(source).handler(emit.capture());
        Error error = new LinkageError("no decoder");
        Buffer chunk = mock(Buffer.class);
        when(chunk.getBytes()).thenThrow(error);

        emit.getValue().handle(chunk);

        assertEquals(List.of(error), failures);
        verify(source).pause();
    }

    // an error the JVM does not go on from fails the body too, and is then thrown on to the context
    @Test
    @SuppressWarnings("unchecked")
    void testFatalErrorWhileDecodingFailsTheBodyAndIsThrownOn() {
        ReadStream<Buffer> source = mock(ReadStream.class);
        DecodingStream stream = DecodingStream.of(gzipHeaders(), source, context);
        ArgumentCaptor<Handler<Buffer>> emit = ArgumentCaptor.forClass(Handler.class);
        List<Throwable> failures = new ArrayList<>();
        stream.exceptionHandler(failures::add).handler(chunk -> {
        });
        verify(source).handler(emit.capture());
        Error error = new OutOfMemoryError("no memory to inflate into");
        Buffer chunk = mock(Buffer.class);
        when(chunk.getBytes()).thenThrow(error);

        assertEquals(error, assertThrows(OutOfMemoryError.class, () -> emit.getValue().handle(chunk)));

        assertEquals(List.of(error), failures);
        verify(source).pause();
    }

    // the reader learns of a body that does not decode though the plugin's body throws on being paused
    @Test
    @SuppressWarnings("unchecked")
    void testFailureReportedThoughTheSourceThrowsOnPause() {
        ReadStream<Buffer> source = mock(ReadStream.class);
        IllegalStateException thrown = new IllegalStateException("the plugin's body failed to pause");
        when(source.pause()).thenThrow(thrown);
        DecodingStream stream = DecodingStream.of(gzipHeaders(), source, context);
        ArgumentCaptor<Handler<Buffer>> emit = ArgumentCaptor.forClass(Handler.class);
        List<Throwable> failures = new ArrayList<>();
        stream.exceptionHandler(failures::add).handler(chunk -> {
        });
        verify(source).handler(emit.capture());

        assertEquals(thrown, assertThrows(IllegalStateException.class, () -> emit.getValue().handle(Buffer.buffer("this is not a gzip stream"))));

        assertEquals(1, failures.size());
    }

    // a fatal error out of stopping the plugin's body is not lost when the reader's exception handler throws after it:
    // the reader is still told, and the fatal error goes on up carrying the handler's
    @Test
    @SuppressWarnings("unchecked")
    void testFatalPauseFailurePreservedWhenFailureHandlerThrows() {
        ReadStream<Buffer> source = mock(ReadStream.class);
        OutOfMemoryError fatal = new OutOfMemoryError("pause failed");
        IllegalStateException notification = new IllegalStateException("notification failed");
        IllegalStateException original = new IllegalStateException("source failed");
        when(source.pause()).thenThrow(fatal);
        DecodingStream stream = DecodingStream.of(gzipHeaders(), source, context);
        List<Throwable> failures = new ArrayList<>();
        stream.exceptionHandler(error -> {
            failures.add(error);
            throw notification;
        });
        ArgumentCaptor<Handler<Throwable>> fail = ArgumentCaptor.forClass(Handler.class);
        verify(source).exceptionHandler(fail.capture());

        assertEquals(fatal, assertThrows(OutOfMemoryError.class, () -> fail.getValue().handle(original)));
        assertArrayEquals(new Throwable[] {notification}, fatal.getSuppressed());
        assertEquals(List.of(original), failures);
    }

    // a chunk that decodes to nothing is asked for again by the stream itself: when the plugin's body throws on that, no
    // reader's call is there to see it, so the body fails
    @Test
    @SuppressWarnings("unchecked")
    void testFailureToAskForOneMoreFailsTheBody() {
        ReadStream<Buffer> source = mock(ReadStream.class);
        IllegalStateException thrown = new IllegalStateException("the plugin's body failed to fetch");
        when(source.fetch(1)).thenThrow(thrown);
        DecodingStream stream = DecodingStream.of(gzipHeaders(), source, context);
        ArgumentCaptor<Handler<Buffer>> emit = ArgumentCaptor.forClass(Handler.class);
        List<Throwable> failures = new ArrayList<>();
        stream.exceptionHandler(failures::add).handler(chunk -> {
        });
        verify(source).handler(emit.capture());

        emit.getValue().handle(Buffer.buffer());
        emit.getValue().handle(Buffer.buffer());

        assertEquals(List.of(thrown), failures);
        verify(source).fetch(1);
        verify(source).pause();
    }

    // a chunk that decodes to nothing asks the plugin for one more in the reader's name, but not once the reader has
    // paused: a chunk still on its way then, as from a plugin emitting off the loop, does not restart the plugin
    @Test
    @SuppressWarnings("unchecked")
    void testChunkDecodingToNothingAsksForOneMoreUnlessPaused() {
        ReadStream<Buffer> source = mock(ReadStream.class);
        MultiMap headers = MultiMap.caseInsensitiveMultiMap().add(HttpHeaders.CONTENT_ENCODING, "gzip");
        DecodingStream stream = DecodingStream.of(headers, source, context);
        ArgumentCaptor<Handler<Buffer>> emit = ArgumentCaptor.forClass(Handler.class);
        stream.handler(chunk -> {
        });
        verify(source).handler(emit.capture());

        stream.fetch(1);
        emit.getValue().handle(Buffer.buffer());
        verify(source, times(2)).fetch(1);

        stream.pause();
        emit.getValue().handle(Buffer.buffer());
        verify(source, times(2)).fetch(1);

        // asking for no chunks does not end the pause
        stream.fetch(0);
        emit.getValue().handle(Buffer.buffer());
        verify(source, times(2)).fetch(1);

        stream.fetch(1);
        emit.getValue().handle(Buffer.buffer());
        verify(source, times(4)).fetch(1);
        stream.close();
    }

    // a source that emits from within fetch, handing over a long gzip header a byte at a time: each byte decodes to
    // nothing and asks for one more, which must not nest a call per byte
    @Test
    void testManyChunksDecodingToNothingDoNotGrowTheStack() throws Exception {
        Buffer body = Buffer.buffer();
        gzipWithFileName("n".repeat(20_000), List.of(PLAIN_TEXT)).forEach(body::appendBuffer);
        InlineStream source = new InlineStream(byteByByte(body));
        DecodingStream stream = DecodingStream.of(gzipHeaders(), source, context);
        Buffer read = Buffer.buffer();
        AtomicInteger ends = new AtomicInteger();

        stream.exceptionHandler(error -> {
            throw new AssertionError(error);
        }).endHandler(ignored -> ends.incrementAndGet()).handler(read::appendBuffer);
        while (ends.get() == 0) {
            stream.fetch(1);
        }

        assertEquals(PLAIN_TEXT, read.toString());
        assertEquals(1, ends.get());
    }

    // fetch(n) hands over n decoded chunks though the source spends its demand on chunks that decode to nothing: each
    // of those is asked for again, also when several come within one call to the source
    @Test
    void testFetchCountsDecodedChunksWhenTheSourceEmitsWithinFetch() throws Exception {
        List<Buffer> encoded = gzipWithFileName("n".repeat(64), List.of("A", "B", "C"));
        List<Buffer> chunks = new ArrayList<>(byteByByte(encoded.getFirst()));
        chunks.addAll(encoded.subList(1, encoded.size()));
        InlineStream source = new InlineStream(chunks);
        DecodingStream stream = DecodingStream.of(gzipHeaders(), source, context);
        List<String> read = new ArrayList<>();
        AtomicInteger ends = new AtomicInteger();
        stream.exceptionHandler(error -> {
            throw new AssertionError(error);
        }).endHandler(ignored -> ends.incrementAndGet()).handler(chunk -> read.add(chunk.toString()));

        stream.fetch(3);

        assertEquals(List.of("A", "B", "C"), read);
        assertEquals(0, source.demand, "the source was asked for more than the reader asked");
        assertEquals(0, ends.get());

        stream.fetch(1);

        assertEquals(1, ends.get());
        assertEquals(List.of("A", "B", "C"), read);
    }

    // an answer with an encoding and no bytes at all has no compressed stream to end: it is an empty body
    @ParameterizedTest
    @MethodSource("decoded")
    void testEmptyBodyEnds(String encoding) throws Exception {
        String header = TestEncodings.encode(encoding, PLAIN).header();

        ProxyResponse response = send(new Answer(new TestEncodings.Encoded(header, List.of()), context));

        assertEquals(0, await(onContext(response::body)).length());
    }

    @Test
    @SuppressWarnings("unchecked")
    void testCloseReleasesDecoderResourcesOnlyOnce() throws Exception {
        DecodingStream stream = DecodingStream.of(gzipHeaders(), mock(ReadStream.class), context);
        Field decoderField = DecodingStream.class.getDeclaredField("decoder");
        decoderField.setAccessible(true);
        EmbeddedChannel decoder = (EmbeddedChannel) decoderField.get(stream);
        ByteBuf pending = Unpooled.buffer(1).writeByte(1);
        ByteBuf marker = Unpooled.buffer(1).writeByte(2);
        try {
            assertTrue(decoder.isOpen());
            decoder.inboundMessages().add(pending);

            stream.close();

            assertFalse(decoder.isOpen(), "the first close must close the decoder channel");
            assertEquals(0, pending.refCnt(), "the first close must release pending decoded buffers");
            assertTrue(decoder.inboundMessages().isEmpty());

            // Netty's channel close is idempotent; a queued marker exposes repeated buffer cleanup.
            decoder.inboundMessages().add(marker);
            stream.close();
            stream.close();

            assertEquals(1, marker.refCnt(), "subsequent closes must not repeat decoder cleanup");
            assertSame(marker, decoder.inboundMessages().peek());
        } finally {
            decoder.finishAndReleaseAll();
            if (pending.refCnt() > 0) {
                pending.release();
            }
            if (marker.refCnt() > 0) {
                marker.release();
            }
        }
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

    // a discard ends a read of the whole body under way, though the plugin does not fail its body on being cancelled
    @ParameterizedTest
    @MethodSource("decoded")
    void testDiscardFailsTheReadUnderWay(String encoding) throws Exception {
        Answer answer = new Answer(TestEncodings.encode(encoding, PLAIN), context);
        answer.body.holdAfter(1);
        ProxyResponse response = send(answer);
        Future<Buffer> read = onContext(response::body);

        onContext(() -> {
            response.discard();
            return null;
        });

        assertThrows(ExecutionException.class, () -> await(read));
        assertEquals(1, onContextValue(answer.cancelled::get));
    }

    // discarding within a snappy frame fails the read under way, even though the decoder drops the incomplete frame
    @Test
    void testDiscardWithinSnappyFrameThrowsNothing() throws Exception {
        TestEncodings.Encoded cut = TestEncodings.encode("snappy-truncated", PLAIN);
        Answer answer = new Answer(cut, context);
        answer.body.holdAfter(cut.chunks().size());
        ProxyResponse response = send(answer);
        Future<Buffer> read = onContext(response::body);
        awaitCondition(() -> onContextValue(() -> answer.body.emitted) == cut.chunks().size());

        onContext(() -> {
            response.discard();
            return null;
        });

        assertThrows(ExecutionException.class, () -> await(read));
        assertEquals(1, onContextValue(answer.cancelled::get));
    }

    // a plugin whose cancel throws still has the read under way ended
    @Test
    void testDiscardFailsTheReadUnderWayThoughCancelThrows() throws Exception {
        Answer answer = new Answer(TestEncodings.encode("gzip", PLAIN), context);
        answer.body.holdAfter(1);
        answer.onCancel = () -> {
            throw new IllegalStateException("the plugin failed to cancel");
        };
        ProxyResponse response = send(answer);
        Future<Buffer> read = onContext(response::body);

        assertThrows(ExecutionException.class, () -> onContext(() -> {
            response.discard();
            return null;
        }));

        assertThrows(ExecutionException.class, () -> await(read));
    }

    // what else ends with the answer may throw too, as its calls' end when Core stops: the read under way still ends
    @Test
    void testDiscardFailsTheReadUnderWayThoughEndingTheAttemptThrows() throws Exception {
        Answer answer = new Answer(TestEncodings.encode("gzip", PLAIN), context);
        answer.body.holdAfter(1);
        EmbeddedProxyResponse response = new EmbeddedProxyResponse(answer, context, () -> {
            throw new IllegalStateException("the attempt failed to end");
        });
        Future<Buffer> read = onContext(response::body);

        assertThrows(ExecutionException.class, () -> onContext(() -> {
            response.discard();
            return null;
        }));

        assertThrows(ExecutionException.class, () -> await(read));
    }

    // a body that fails reaches Core's code waiting on it though the plugin's cancel throws: the listeners set on the
    // read after Core's own are still told
    @Test
    void testFailedBodyReachesItsReaderThoughCancelThrows() throws Exception {
        Answer answer = new Answer(TestEncodings.encode("gzip-invalid", PLAIN), context);
        answer.onCancel = () -> {
            throw new IllegalStateException("the plugin failed to cancel");
        };
        ProxyResponse response = send(answer);
        Promise<Void> failed = Promise.promise();

        onContext(() -> response.body().onFailure(error -> failed.complete()));

        await(failed.future());
        assertEquals(1, onContextValue(answer.cancelled::get));
    }

    // nor does a cancel that fails with an error the JVM does not go on from keep the body's failure from its reader
    @Test
    void testFailedBodyReachesItsReaderThoughCancelFailsFatally() throws Exception {
        Answer answer = new Answer(TestEncodings.encode("gzip-invalid", PLAIN), context);
        answer.onCancel = () -> {
            throw new OutOfMemoryError("no memory to cancel with");
        };
        ProxyResponse response = send(answer);
        Promise<Void> failed = Promise.promise();

        onContext(() -> response.body().onFailure(error -> failed.complete()));

        await(failed.future());
        assertEquals(1, onContextValue(answer.cancelled::get));
    }

    // a plugin's body that throws on being read fails the read, and the plugin is told its body is read no more
    @Test
    void testBodyThatThrowsOnBeingReadFailsTheRead() throws Exception {
        Answer answer = new Answer(TestEncodings.encode("gzip", PLAIN), context);
        answer.body.resumeFailure = new IllegalStateException("the plugin's body failed to resume");
        ProxyResponse response = send(answer);

        Future<Buffer> read = onContext(response::body);

        assertThrows(ExecutionException.class, () -> await(read));
        assertEquals(1, onContextValue(answer.cancelled::get));
    }

    // the caller gets the failed read though the plugin's cancel throws too: what cancel threw goes with the failure
    @Test
    void testBodyThatThrowsOnBeingReadFailsTheReadThoughCancelThrows() throws Exception {
        Answer answer = new Answer(TestEncodings.encode("gzip", PLAIN), context);
        IllegalStateException resumeFailure = new IllegalStateException("the plugin's body failed to resume");
        IllegalStateException cancelFailure = new IllegalStateException("the plugin failed to cancel");
        answer.body.resumeFailure = resumeFailure;
        answer.onCancel = () -> {
            throw cancelFailure;
        };
        ProxyResponse response = send(answer);

        Future<Buffer> read = onContext(response::body);

        ExecutionException failure = assertThrows(ExecutionException.class, () -> await(read));
        assertSame(resumeFailure, failure.getCause());
        assertArrayEquals(new Throwable[] {cancelFailure}, resumeFailure.getSuppressed());
        assertEquals(1, onContextValue(answer.cancelled::get));
    }

    // a plugin's cancel that throws the very failure of its body changes nothing: the caller gets the failed read
    @Test
    void testBodyThatThrowsOnBeingReadFailsTheReadThoughCancelThrowsTheSameFailure() throws Exception {
        Answer answer = new Answer(TestEncodings.encode("gzip", PLAIN), context);
        IllegalStateException failure = new IllegalStateException("the plugin's body failed to resume");
        answer.body.resumeFailure = failure;
        answer.onCancel = () -> {
            throw failure;
        };
        ProxyResponse response = send(answer);

        Future<Buffer> read = onContext(response::body);

        assertSame(failure, assertThrows(ExecutionException.class, () -> await(read)).getCause());
        assertEquals(0, failure.getSuppressed().length);
    }

    // as for an HTTP origin, an encoding Core does not decode reaches Core's code as the plugin gave it
    @ParameterizedTest
    @ValueSource(strings = {"br", "zstd", "compress", "identity", "identity-ish", "gzip, gzip", "gzip, br", "br, gzip"})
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

    // as for an HTTP origin, only the first Content-Encoding header selects the decoder
    @ParameterizedTest
    @MethodSource("decoded")
    void testSeveralEncodingHeadersDecodeUsingFirstValue(String encoding) throws Exception {
        TestEncodings.Encoded encoded = TestEncodings.encode(encoding, PLAIN);
        Answer answer = new Answer(encoded, context);
        answer.headers.add(HttpHeaders.CONTENT_ENCODING, encoded.header());
        answer.headers.add(HttpHeaders.CONTENT_ENCODING, "br");
        answer.headers.add(HttpHeaders.CONTENT_ENCODING, "deflate");

        ProxyResponse response = send(answer);

        assertFalse(response.headers().contains(HttpHeaders.CONTENT_ENCODING));
        assertFalse(response.headers().contains(HttpHeaders.CONTENT_LENGTH));
        assertEquals(PLAIN_TEXT, await(onContext(response::body)).toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"br", "identity", "unknown", "", "gzip, br"})
    void testUnsupportedFirstEncodingDoesNotDecodeLaterValue(String encoding) throws Exception {
        TestEncodings.Encoded encoded = TestEncodings.encode("gzip", PLAIN);
        Answer answer = new Answer(new TestEncodings.Encoded(encoding, encoded.chunks()), context);
        answer.headers.add(HttpHeaders.CONTENT_ENCODING, "gzip");

        ProxyResponse response = send(answer);

        assertEquals(List.of(encoding, "gzip"), response.headers().getAll(HttpHeaders.CONTENT_ENCODING));
        assertEquals(Integer.toString(encoded.length()), response.getHeader(HttpHeaders.CONTENT_LENGTH));
        Buffer expected = Buffer.buffer();
        encoded.chunks().forEach(expected::appendBuffer);
        assertEquals(expected, await(onContext(response::body)));
    }

    @Test
    void testFirstEncodingValueTrimmedAndCaseInsensitive() throws Exception {
        TestEncodings.Encoded encoded = TestEncodings.encode("gzip", PLAIN);
        Answer answer = new Answer(new TestEncodings.Encoded(" \tGZiP\t ", encoded.chunks()), context);
        answer.headers.add(HttpHeaders.CONTENT_ENCODING, "br");

        ProxyResponse response = send(answer);

        assertFalse(response.headers().contains(HttpHeaders.CONTENT_ENCODING));
        assertFalse(response.headers().contains(HttpHeaders.CONTENT_LENGTH));
        assertEquals(PLAIN_TEXT, await(onContext(response::body)).toString());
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

    // ChunkStream queues its next step after the chunk handler returns: give that step a turn to expose extra emissions.
    private Future<Void> afterTwoContextTurns() {
        Promise<Void> passed = Promise.promise();
        context.runOnContext(ignored -> context.runOnContext(next -> passed.complete()));
        return passed.future();
    }

    private static MultiMap gzipHeaders() {
        return MultiMap.caseInsensitiveMultiMap().add(HttpHeaders.CONTENT_ENCODING, "gzip");
    }

    private static List<Buffer> byteByByte(Buffer buffer) {
        return IntStream.range(0, buffer.length()).mapToObj(i -> buffer.getBuffer(i, i + 1)).toList();
    }

    /**
     * A gzip body whose header carries a file name, so the header is as long as the name.
     *
     * @return the header, then a chunk for each part, flushed so that it decodes to that part, then the trailer
     */
    private static List<Buffer> gzipWithFileName(String name, List<String> parts) throws Exception {
        List<Buffer> chunks = new ArrayList<>();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // magic, deflate, FNAME flag, no time, no extra flags, unknown OS
        out.write(new byte[] {0x1f, (byte) 0x8b, 8, 8, 0, 0, 0, 0, 0, (byte) 0xff});
        out.write(name.getBytes(StandardCharsets.ISO_8859_1));
        out.write(0);
        chunks.add(Buffer.buffer(out.toByteArray()));
        out.reset();

        CRC32 crc = new CRC32();
        int length = 0;
        Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
        try (DeflaterOutputStream deflated = new DeflaterOutputStream(out, deflater, true)) {
            for (String part : parts) {
                byte[] plain = part.getBytes(StandardCharsets.UTF_8);
                crc.update(plain);
                length += plain.length;
                deflated.write(plain);
                deflated.flush();
                chunks.add(Buffer.buffer(out.toByteArray()));
                out.reset();
            }
        }
        deflater.end();
        writeIntLittleEndian(out, (int) crc.getValue());
        writeIntLittleEndian(out, length);
        chunks.add(Buffer.buffer(out.toByteArray()));
        return chunks;
    }

    private static void writeIntLittleEndian(ByteArrayOutputStream out, int value) {
        for (int shift = 0; shift < 32; shift += 8) {
            out.write(value >>> shift);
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
        private Runnable onCancel = () -> {
        };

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
            onCancel.run();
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
        private RuntimeException resumeFailure;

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
            if (resumeFailure != null) {
                throw resumeFailure;
            }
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

    /**
     * A body that emits from within {@code fetch}, while it has demand, then ends: a source that calls back before
     * {@code fetch} returns, also from a {@code fetch} made within its own callback, as a plugin's own stream may.
     */
    private static final class InlineStream implements ReadStream<Buffer> {

        private final Deque<Buffer> chunks;
        private Handler<Buffer> handler;
        private Handler<Void> endHandler;
        private long demand;

        InlineStream(List<Buffer> chunks) {
            this.chunks = new ArrayDeque<>(chunks);
        }

        @Override
        public ReadStream<Buffer> exceptionHandler(Handler<Throwable> handler) {
            return this;
        }

        @Override
        public ReadStream<Buffer> handler(Handler<Buffer> handler) {
            this.handler = handler;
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
            while (demand > 0 && !chunks.isEmpty()) {
                demand--;
                handler.handle(chunks.poll());
                if (chunks.isEmpty()) {
                    endHandler.handle(null);
                }
            }
            return this;
        }

        @Override
        public ReadStream<Buffer> endHandler(Handler<Void> endHandler) {
            this.endHandler = endHandler;
            return this;
        }
    }
}
