package com.epam.aidial.core.server.proxy.embedded;

import io.netty.handler.codec.compression.DecompressionException;
import io.netty.handler.codec.compression.ZlibWrapper;
import io.vertx.core.Context;
import io.vertx.core.Handler;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.streams.ReadStream;
import lombok.SneakyThrows;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DecompressedBodyTest {

    private static Vertx vertx;

    private Context context;
    private SourceStream source;
    private DecompressedBody body;
    private final List<String> chunks = new CopyOnWriteArrayList<>();
    private final CompletableFuture<Void> ended = new CompletableFuture<>();
    private final CompletableFuture<Throwable> failed = new CompletableFuture<>();

    @BeforeAll
    static void startVertx() {
        vertx = Vertx.vertx();
    }

    @AfterAll
    static void stopVertx() {
        vertx.close();
    }

    @Test
    void testWrapperOfContentEncoding() {
        assertEquals(ZlibWrapper.GZIP, DecompressedBody.wrapperOf("gzip"));
        assertEquals(ZlibWrapper.GZIP, DecompressedBody.wrapperOf(" GZip "));
        assertEquals(ZlibWrapper.GZIP, DecompressedBody.wrapperOf("x-gzip"));
        assertEquals(ZlibWrapper.ZLIB_OR_NONE, DecompressedBody.wrapperOf("deflate"));
        assertEquals(ZlibWrapper.ZLIB_OR_NONE, DecompressedBody.wrapperOf("x-deflate"));
        assertNull(DecompressedBody.wrapperOf("identity"));
        assertNull(DecompressedBody.wrapperOf("gzip, deflate"));
        assertNull(DecompressedBody.wrapperOf("br"));
        assertNull(DecompressedBody.wrapperOf(null));
    }

    @Test
    void testGzipChunksDecodedAsTheyArrive() throws Exception {
        var flushed = compress(true, "first ", "second ", "third");
        start(ZlibWrapper.GZIP);

        onContext(() -> source.emit(flushed.get(0)));
        // the header and the first flush are enough for the first words
        assertEquals(List.of("first "), chunks);
        onContext(() -> source.emit(flushed.get(1)));
        assertEquals(List.of("first ", "second "), chunks);
        onContext(() -> {
            source.emit(flushed.get(2));
            source.emit(flushed.get(3));
            source.end();
        });

        ended.get(5, TimeUnit.SECONDS);
        assertEquals("first second third", String.join("", chunks));
        assertFalse(failed.isDone());
    }

    @Test
    void testZlibAndRawDeflateDecoded() throws Exception {
        for (var nowrap : List.of(false, true)) {
            var chunks = new ArrayList<Buffer>();
            var compressed = new ByteArrayOutputStream();
            try (var stream = new DeflaterOutputStream(compressed, new Deflater(Deflater.DEFAULT_COMPRESSION, nowrap), true)) {
                stream.write("deflated".getBytes(StandardCharsets.UTF_8));
            }
            chunks.add(Buffer.buffer(compressed.toByteArray()));
            var decoded = new CopyOnWriteArrayList<String>();
            var done = new CompletableFuture<Void>();
            onContext(() -> {
                var stream = new SourceStream();
                var deflated = new DecompressedBody(stream, ZlibWrapper.ZLIB_OR_NONE, context);
                deflated.handler(chunk -> decoded.add(chunk.toString()));
                deflated.endHandler(ignored -> done.complete(null));
                stream.emit(chunks.get(0));
                stream.end();
            });
            done.get(5, TimeUnit.SECONDS);
            assertEquals("deflated", String.join("", decoded), "nowrap=" + nowrap);
        }
    }

    @Test
    void testEmptyBodyEndsWithoutFailure() throws Exception {
        start(ZlibWrapper.GZIP);

        onContext(source::end);

        ended.get(5, TimeUnit.SECONDS);
        assertEquals(List.of(), chunks);
    }

    @Test
    void testInvalidGzipFails() throws Exception {
        start(ZlibWrapper.GZIP);

        onContext(() -> source.emit(Buffer.buffer("this is not a gzip stream")));

        assertInstanceOf(DecompressionException.class, failed.get(5, TimeUnit.SECONDS));
        assertFalse(ended.isDone());
        assertTrue(source.paused);
    }

    @Test
    void testTruncatedGzipFails() throws Exception {
        var flushed = compress(true, "first ", "second");
        start(ZlibWrapper.GZIP);

        onContext(() -> {
            source.emit(flushed.get(0));
            source.emit(flushed.get(1));
            source.end();
        });

        assertInstanceOf(DecompressionException.class, failed.get(5, TimeUnit.SECONDS));
        assertEquals("first second", String.join("", chunks));
        assertFalse(ended.isDone());
    }

    @Test
    void testDataAfterTheEndOfTheStreamFails() throws Exception {
        var flushed = compress(true, "a");
        start(ZlibWrapper.GZIP);

        onContext(() -> {
            source.emit(flushed.get(0));
            source.emit(flushed.get(1));
            source.emit(Buffer.buffer("more"));
        });

        assertInstanceOf(DecompressionException.class, failed.get(5, TimeUnit.SECONDS));
        assertEquals(List.of("a"), chunks);
    }

    @Test
    void testSourceFailureReachesTheReader() throws Exception {
        start(ZlibWrapper.GZIP);
        var failure = new IllegalStateException("plugin failed");

        onContext(() -> source.fail(failure));

        assertEquals(failure, failed.get(5, TimeUnit.SECONDS));
    }

    @Test
    void testFailureBeforeTheReaderListens() throws Exception {
        onContext(() -> {
            source = new SourceStream();
            body = new DecompressedBody(source, ZlibWrapper.GZIP, context);
            source.emit(Buffer.buffer("this is not a gzip stream"));
            body.exceptionHandler(failed::complete);
        });

        assertInstanceOf(DecompressionException.class, failed.get(5, TimeUnit.SECONDS));
    }

    @Test
    void testPausedReaderPausesTheSourceAndResumeResumesIt() throws Exception {
        var flushed = compress(true, "x".repeat(40).split(""));
        onContext(() -> {
            source = new SourceStream();
            body = new DecompressedBody(source, ZlibWrapper.GZIP, context);
            body.endHandler(ignored -> ended.complete(null));
            body.exceptionHandler(failed::complete);
            body.handler(chunk -> chunks.add(chunk.toString()));
            body.pause();
            // more than the queue holds: the source is paused before it ends
            flushed.stream().limit(40).forEach(source::emit);
        });
        assertTrue(source.paused);
        assertEquals(List.of(), chunks);

        onContext(() -> body.resume());
        awaitChunks(40);
        assertFalse(source.paused);
        onContext(() -> {
            source.emit(flushed.get(40));
            source.end();
        });

        ended.get(5, TimeUnit.SECONDS);
        assertEquals("x".repeat(40), String.join("", chunks));
        assertFalse(failed.isDone());
    }

    @Test
    void testFetchDeliversOneChunk() throws Exception {
        var flushed = compress(true, "a", "b");
        onContext(() -> {
            source = new SourceStream();
            body = new DecompressedBody(source, ZlibWrapper.GZIP, context);
            body.handler(chunk -> chunks.add(chunk.toString()));
            body.pause();
            source.emit(flushed.get(0));
            source.emit(flushed.get(1));
        });
        assertEquals(List.of(), chunks);

        onContext(() -> body.fetch(1));

        assertEquals(List.of("a"), awaitChunks(1));
    }

    @Test
    void testCloseIgnoresWhatTheSourceStillSends() throws Exception {
        var flushed = compress(true, "a");
        start(ZlibWrapper.GZIP);

        onContext(() -> {
            body.close();
            source.emit(flushed.get(0));
            source.end();
        });

        assertEquals(List.of(), chunks);
        assertFalse(ended.isDone());
        assertFalse(failed.isDone());
    }

    private void start(ZlibWrapper wrapper) {
        onContext(() -> {
            source = new SourceStream();
            body = new DecompressedBody(source, wrapper, context);
            body.handler(chunk -> chunks.add(chunk.toString()));
            body.endHandler(ignored -> ended.complete(null));
            body.exceptionHandler(failed::complete);
        });
    }

    private List<String> awaitChunks(int count) throws InterruptedException {
        for (var i = 0; i < 100 && chunks.size() < count; i++) {
            Thread.sleep(50);
        }
        return List.copyOf(chunks);
    }

    @SneakyThrows
    private void onContext(Runnable task) {
        if (context == null) {
            context = vertx.getOrCreateContext();
        }
        var done = new CompletableFuture<Void>();
        context.runOnContext(ignored -> {
            try {
                task.run();
                done.complete(null);
            } catch (Throwable e) {
                done.completeExceptionally(e);
            }
        });
        done.get(5, TimeUnit.SECONDS);
    }

    /**
     * One chunk for each piece, as an upstream that flushes after each of them sends it, then the chunk that ends the
     * gzip stream.
     */
    @SneakyThrows
    private static List<Buffer> compress(boolean gzip, String... pieces) {
        var compressed = new ByteArrayOutputStream();
        var result = new ArrayList<Buffer>();
        try (var stream = gzip ? new GZIPOutputStream(compressed, true) : new DeflaterOutputStream(compressed, true)) {
            for (var piece : pieces) {
                stream.write(piece.getBytes(StandardCharsets.UTF_8));
                stream.flush();
                result.add(Buffer.buffer(compressed.toByteArray()));
                compressed.reset();
            }
        }
        result.add(Buffer.buffer(compressed.toByteArray()));
        return result;
    }

    private static final class SourceStream implements ReadStream<Buffer> {

        private Handler<Buffer> handler;
        private Handler<Void> endHandler;
        private Handler<Throwable> exceptionHandler;
        boolean paused;

        void emit(Buffer chunk) {
            handler.handle(chunk);
        }

        void end() {
            endHandler.handle(null);
        }

        void fail(Throwable error) {
            exceptionHandler.handle(error);
        }

        @Override
        public ReadStream<Buffer> exceptionHandler(Handler<Throwable> handler) {
            exceptionHandler = handler;
            return this;
        }

        @Override
        public ReadStream<Buffer> handler(Handler<Buffer> handler) {
            this.handler = handler;
            return this;
        }

        @Override
        public ReadStream<Buffer> pause() {
            paused = true;
            return this;
        }

        @Override
        public ReadStream<Buffer> resume() {
            paused = false;
            return this;
        }

        @Override
        public ReadStream<Buffer> fetch(long amount) {
            paused = false;
            return this;
        }

        @Override
        public ReadStream<Buffer> endHandler(Handler<Void> endHandler) {
            this.endHandler = endHandler;
            return this;
        }
    }
}
