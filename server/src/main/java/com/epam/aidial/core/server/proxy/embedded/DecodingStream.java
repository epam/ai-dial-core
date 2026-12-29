package com.epam.aidial.core.server.proxy.embedded;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.compression.DecompressionException;
import io.netty.handler.codec.compression.JdkZlibDecoder;
import io.netty.handler.codec.compression.SnappyFrameDecoder;
import io.netty.handler.codec.compression.ZlibCodecFactory;
import io.netty.handler.codec.compression.ZlibDecoder;
import io.netty.handler.codec.compression.ZlibWrapper;
import io.vertx.core.Context;
import io.vertx.core.Handler;
import io.vertx.core.MultiMap;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.streams.ReadStream;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.annotation.Nullable;

/**
 * A compressed body decoded chunk by chunk, as the Vert.x HTTP client decodes an HTTP origin's
 * ({@code HttpContentDecompressor}): {@code gzip} and {@code x-gzip}; {@code deflate} and {@code x-deflate}, zlib or
 * raw; {@code snappy}. A chunk of the source gives one decoded chunk at most, so the reader's demand is the source's:
 * pause, resume and fetch go to the source as they are, and a chunk that decodes to nothing, as a gzip header does,
 * asks the source for one more unless the reader has paused. Gzip accepts concatenated members as for an HTTP origin,
 * but a truncated member fails when the decoder finishes. A deflate body must be one whole compressed stream: truncation
 * or trailing data fails. A body that does not decode fails and never ends. As for an HTTP origin, an incomplete final
 * snappy frame is discarded and decoding ends normally. The source must emit on {@code context}, where the stream is
 * read too: the stream is not thread-safe.
 */
@Slf4j
final class DecodingStream implements ReadStream<Buffer> {

    private final ReadStream<Buffer> source;
    private final Context context;
    private final EmbeddedChannel decoder;
    // the deflate decoder closes at the end of its one compressed stream; null for other formats
    private final ZlibDecoder completion;
    private final AtomicBoolean released;

    private Handler<Buffer> handler;
    private Handler<Void> endHandler;
    private Handler<Throwable> exceptionHandler;
    private boolean listening;
    // the reader paused: a chunk still on its way from a source emitting off the context asks for no more
    private boolean paused;
    // the chunks that gave nothing and are still to be asked for again, and whether that is being done
    private long owed;
    private boolean replenishing;
    // a non-empty chunk came: an empty body has no compressed stream to end
    private boolean received;
    // the body failed with no exception handler set: kept for the one set later
    private Throwable unreported;
    // the body ended with no end handler set: kept for the one set later
    private boolean unreportedEnd;

    private DecodingStream(ReadStream<Buffer> source, EmbeddedChannel decoder, @Nullable ZlibDecoder completion, Context context) {
        this.source = source;
        this.context = context;
        this.decoder = decoder;
        this.completion = completion;
        this.released = new AtomicBoolean();
    }

    /**
     * The body decoded using the first Content-Encoding header value, as for an HTTP origin, or null when that value
     * is absent or unsupported (such as {@code br} or a comma-separated list). Later header entries do not select decoding.
     *
     * @param body    the body to decode, emitting on {@code context}
     * @param context where the decoded body emits
     */
    @Nullable
    static DecodingStream of(MultiMap headers, ReadStream<Buffer> body, Context context) {
        String encoding = headers.get(HttpHeaders.CONTENT_ENCODING);
        if (encoding == null) {
            return null;
        }
        return switch (encoding.trim().toLowerCase(Locale.ROOT)) {
            case "gzip", "x-gzip" -> gzip(body, context);
            // 'deflate' means zlib, but some servers send raw deflate: the HTTP client accepts both
            case "deflate", "x-deflate" -> deflate(body, context);
            case "snappy" -> new DecodingStream(body, new EmbeddedChannel(new SnappyFrameDecoder()), null, context);
            default -> null;
        };
    }

    /**
     * The HTTP client's gzip decoder accepts concatenated members and checks for truncation when finished. Its
     * isClosed flag stays false between complete members, so it is not used to check completion here.
     */
    private static DecodingStream gzip(ReadStream<Buffer> body, Context context) {
        ZlibDecoder gzip = ZlibCodecFactory.newZlibDecoder(ZlibWrapper.GZIP, 0);
        return new DecodingStream(body, new EmbeddedChannel(gzip), null, context);
    }

    private static DecodingStream deflate(ReadStream<Buffer> body, Context context) {
        SingleStreamDeflateDecoder deflate = new SingleStreamDeflateDecoder();
        return new DecodingStream(body, new EmbeddedChannel(deflate), deflate, context);
    }

    @Override
    public DecodingStream exceptionHandler(Handler<Throwable> handler) {
        this.exceptionHandler = handler;
        listen();
        Throwable error = unreported;
        if (handler != null && error != null) {
            // a reader that sets its chunk handler first still learns of a body that failed at once, from a task of its own
            unreported = null;
            context.runOnContext(ignored -> handler.handle(error));
        }
        return this;
    }

    @Override
    public DecodingStream handler(Handler<Buffer> handler) {
        this.handler = handler;
        listen();
        source.handler(handler == null ? null : this::onSourceChunk);
        return this;
    }

    @Override
    public DecodingStream pause() {
        paused = true;
        owed = 0;
        source.pause();
        return this;
    }

    @Override
    public DecodingStream resume() {
        paused = false;
        source.resume();
        return this;
    }

    @Override
    public DecodingStream fetch(long amount) {
        if (amount > 0) {
            // asking for nothing leaves a paused reader paused
            paused = false;
        }
        source.fetch(amount);
        return this;
    }

    @Override
    public DecodingStream endHandler(Handler<Void> endHandler) {
        this.endHandler = endHandler;
        listen();
        if (endHandler != null && unreportedEnd) {
            unreportedEnd = false;
            context.runOnContext(ignored -> endHandler.handle(null));
        }
        return this;
    }

    /**
     * Stops decoding and releases the decoder: the body is no longer read.
     */
    void close() {
        if (released.compareAndSet(false, true)) {
            try {
                decoder.finishAndReleaseAll();
            } catch (DecompressionException e) {
                // the decoder's own failure, already reported or of a body no longer read
            }
        }
    }

    /**
     * The body's end and failure are the decoder's to know, whichever handlers the reader sets; its chunks are taken
     * only when the reader takes them.
     */
    private void listen() {
        if (!listening) {
            listening = true;
            source.exceptionHandler(this::fail);
            source.endHandler(ignored -> onSourceEnd());
        }
    }

    private void onSourceChunk(Buffer chunk) {
        if (released.get()) {
            return;
        }
        received |= chunk.length() > 0;
        // an Error too, as when the body inflates beyond the memory there is: the reader is told, not left waiting
        Buffer decoded = ThrowableHandlingPolicy.call(() -> {
            decoder.writeInbound(Unpooled.wrappedBuffer(chunk.getBytes()));
            return readDecoded();
        }, this::fail);
        if (decoded == null) {
            return;
        }
        if (decoded.length() == 0) {
            if (!paused) {
                // the reader asked for a chunk and this one gave none
                fetchOneMore();
            }
        } else if (handler != null) {
            handler.handle(decoded);
        }
    }

    /**
     * Asks the source for one more chunk in place of one that gave nothing. A source may emit from within the call,
     * chunks that give nothing in their turn: those are counted and asked for in a loop here, not from within their
     * own callbacks, so a long run of them (a gzip header in small pieces) neither grows the stack nor loses the
     * reader's demand.
     */
    private void fetchOneMore() {
        owed++;
        if (replenishing) {
            return;
        }
        replenishing = true;
        try {
            while (owed > 0 && !paused && !released.get()) {
                owed--;
                // nothing else would ask for the chunk: when the source throws on being asked, the body cannot go on
                ThrowableHandlingPolicy.run(() -> source.fetch(1), this::fail);
            }
        } finally {
            replenishing = false;
        }
    }

    private void onSourceEnd() {
        if (released.get()) {
            return;
        }
        Buffer decoded = ThrowableHandlingPolicy.call(() -> {
            decoder.finish();
            Buffer last = readDecoded();
            if (received && completion != null && !completion.isClosed()) {
                throw new DecompressionException("The compressed body ended before its compressed stream did");
            }
            return last;
        }, this::fail);
        if (decoded == null) {
            return;
        }
        ThrowableHandlingPolicy.runAll(this::close, () -> {
            if (decoded.length() > 0 && handler != null) {
                handler.handle(decoded);
            }
        }, () -> {
            // the body ends for the reader whatever its chunk handler threw, as after any other chunk
            if (endHandler != null) {
                endHandler.handle(null);
            } else {
                unreportedEnd = true;
            }
        });
    }

    /**
     * @return what the decoder has decoded since the last call, as one chunk; empty when nothing
     */
    private Buffer readDecoded() {
        // of its whole size at once: a chunk may inflate a thousandfold, and a buffer grown piece by piece copies it over
        // and over. The pieces are the decoder's until each is taken, so that it releases those a failure leaves behind
        int length = 0;
        for (Object piece : decoder.inboundMessages()) {
            length += ((ByteBuf) piece).readableBytes();
        }
        Buffer decoded = Buffer.buffer(length);
        for (ByteBuf piece = decoder.readInbound(); piece != null; piece = decoder.readInbound()) {
            try {
                decoded.appendBytes(ByteBufUtil.getBytes(piece));
            } finally {
                piece.release();
            }
        }
        return decoded;
    }

    private void fail(Throwable error) {
        // failed, closed or ended whole already: a later failure of the source is not the body's
        if (released.get()) {
            return;
        }
        log.warn(error.getMessage(), error);
        ThrowableHandlingPolicy.runAll(this::close, source::pause, () -> {
            if (exceptionHandler != null) {
                exceptionHandler.handle(error);
            } else {
                unreported = error;
            }
        });
    }

    /**
     * A deflate decoder of one compressed stream that fails on any byte after the stream's end, in the same chunk or a later
     * one: {@link JdkZlibDecoder} drops them.
     */
    private static final class SingleStreamDeflateDecoder extends JdkZlibDecoder {

        SingleStreamDeflateDecoder() {
            super(ZlibWrapper.ZLIB_OR_NONE, 0);
        }

        @Override
        protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) throws Exception {
            failOnTrailingData(in);
            super.decode(ctx, in, out);
            failOnTrailingData(in);
        }

        private void failOnTrailingData(ByteBuf in) {
            if (isClosed() && in.isReadable()) {
                throw new DecompressionException("The compressed stream is followed by more data");
            }
        }
    }
}
