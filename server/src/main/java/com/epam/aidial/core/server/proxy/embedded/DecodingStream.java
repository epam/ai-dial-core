package com.epam.aidial.core.server.proxy.embedded;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.compression.DecompressionException;
import io.netty.handler.codec.compression.JdkZlibDecoder;
import io.netty.handler.codec.compression.SnappyFrameDecoder;
import io.netty.handler.codec.compression.ZlibDecoder;
import io.netty.handler.codec.compression.ZlibWrapper;
import io.vertx.core.Context;
import io.vertx.core.Handler;
import io.vertx.core.MultiMap;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.streams.ReadStream;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.annotation.Nullable;

/**
 * A compressed body decoded chunk by chunk, as the Vert.x HTTP client decodes an HTTP origin's
 * ({@code HttpContentDecompressor}): {@code gzip} and {@code x-gzip}; {@code deflate} and {@code x-deflate}, zlib or
 * raw; {@code snappy}. A chunk of the source gives one decoded chunk at most, so the reader's demand is the source's:
 * pause, resume and fetch go to the source as they are, and a chunk that decodes to nothing, as a gzip header does,
 * asks the source for one more unless the reader has paused. A body that does not decode fails and never ends; so does a
 * gzip or deflate body that ends before its compressed stream does or goes on after it, which a decoder of one stream
 * tells (a body of several gzip members fails, where the HTTP client decodes it, rather than be cut quietly), and a
 * snappy body that ends within a frame. The source must emit on {@code context}, where the stream is read too: the
 * stream is not thread-safe.
 */
final class DecodingStream implements ReadStream<Buffer> {

    private final ReadStream<Buffer> source;
    private final Context context;
    private final EmbeddedChannel decoder;
    // closed at the end of its one compressed stream; null for a format without an end to tell
    private final ZlibDecoder completion;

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
    private boolean sourceEnded;
    private boolean released;
    // the body failed with no exception handler set: kept for the one set later
    private Throwable unreported;

    private DecodingStream(ReadStream<Buffer> source, EmbeddedChannel decoder, @Nullable ZlibDecoder completion, Context context) {
        this.source = source;
        this.context = context;
        this.decoder = decoder;
        this.completion = completion;
    }

    /**
     * The body decoded, or null when the headers name no encoding Core decodes: none, one Core does not decode (such
     * as {@code br}), or more than one.
     *
     * @param body    the body to decode, emitting on {@code context}
     * @param context where the decoded body emits
     */
    @Nullable
    static DecodingStream of(MultiMap headers, ReadStream<Buffer> body, Context context) {
        List<String> encodings = headers.getAll(HttpHeaders.CONTENT_ENCODING);
        if (encodings.size() != 1) {
            return null;
        }
        return switch (encodings.getFirst().trim().toLowerCase(Locale.ROOT)) {
            case "gzip", "x-gzip" -> zlib(body, ZlibWrapper.GZIP, context);
            // 'deflate' means zlib, but some servers send raw deflate: the HTTP client accepts both
            case "deflate", "x-deflate" -> zlib(body, ZlibWrapper.ZLIB_OR_NONE, context);
            case "snappy" -> new DecodingStream(body, new EmbeddedChannel(new WholeFrameSnappyDecoder()), null, context);
            default -> null;
        };
    }

    /**
     * Decodes one compressed stream, so that its end tells a whole body from a cut one; the HTTP client's decoder goes
     * on to concatenated gzip members, which cannot tell.
     */
    private static DecodingStream zlib(ReadStream<Buffer> body, ZlibWrapper wrapper, Context context) {
        SingleStreamZlibDecoder zlib = new SingleStreamZlibDecoder(wrapper);
        return new DecodingStream(body, new EmbeddedChannel(zlib), zlib, context);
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
        return this;
    }

    /**
     * Stops decoding and releases the decoder: the body is no longer read.
     */
    void close() {
        if (!released) {
            released = true;
            try {
                decoder.finishAndReleaseAll();
            } catch (RuntimeException e) {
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
            source.exceptionHandler(this::onSourceFailure);
            source.endHandler(ignored -> onSourceEnd());
        }
    }

    private void onSourceChunk(Buffer chunk) {
        if (released) {
            return;
        }
        received |= chunk.length() > 0;
        Buffer decoded;
        try {
            decoder.writeInbound(Unpooled.wrappedBuffer(chunk.getBytes()));
            decoded = readDecoded();
        } catch (Throwable e) {
            // an Error too, as when the body inflates beyond the memory there is: the reader is told, not left waiting
            failOn(e);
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
            while (owed > 0 && !paused && !released) {
                owed--;
                try {
                    source.fetch(1);
                } catch (Throwable e) {
                    if (released) {
                        // not the fetch's own: thrown through it, by a source emitting within the call, once the body was over
                        throw e;
                    }
                    // nothing else would ask for the chunk: the body cannot go on
                    failOn(e);
                }
            }
        } finally {
            replenishing = false;
        }
    }

    private void onSourceEnd() {
        if (released) {
            return;
        }
        sourceEnded = true;
        Buffer decoded;
        try {
            decoder.finish();
            decoded = readDecoded();
            if (received && completion != null && !completion.isClosed()) {
                throw new DecompressionException("The compressed body ended before its compressed stream did");
            }
        } catch (Throwable e) {
            failOn(e);
            return;
        }
        try {
            close();
            if (decoded.length() > 0 && handler != null) {
                handler.handle(decoded);
            }
        } finally {
            // the body ends for the reader whatever its chunk handler threw, as after any other chunk
            if (endHandler != null) {
                endHandler.handle(null);
            }
        }
    }

    /**
     * @return what the decoder has decoded since the last call, as one chunk; empty when nothing
     */
    private Buffer readDecoded() {
        List<ByteBuf> pieces = new ArrayList<>();
        try {
            int length = 0;
            for (ByteBuf piece = decoder.readInbound(); piece != null; piece = decoder.readInbound()) {
                pieces.add(piece);
                length += piece.readableBytes();
            }
            // of its whole size at once: a chunk may inflate a thousandfold, and a buffer grown piece by piece copies it over and over
            Buffer decoded = Buffer.buffer(length);
            pieces.forEach(piece -> decoded.appendBytes(ByteBufUtil.getBytes(piece)));
            return decoded;
        } finally {
            pieces.forEach(ByteBuf::release);
        }
    }

    private void onSourceFailure(Throwable error) {
        // the body ended whole: a later failure of the source is not the body's
        if (!sourceEnded) {
            fail(error);
        }
    }

    /**
     * Fails the body with what its decoding threw; an error the JVM does not go on from is thrown on once the reader is
     * told, for the context to report.
     */
    private void failOn(Throwable thrown) {
        fail(thrown);
        if (thrown instanceof VirtualMachineError fatal) {
            throw fatal;
        }
    }

    private void fail(Throwable error) {
        if (released) {
            return;
        }
        // each step is taken whatever the one before threw: the decoder released, the source stopped, the reader told
        try {
            try {
                close();
            } finally {
                source.pause();
            }
        } finally {
            if (exceptionHandler != null) {
                exceptionHandler.handle(error);
            } else {
                unreported = error;
            }
        }
    }

    /**
     * A zlib decoder of one compressed stream that fails on any byte after the stream's end, in the same chunk or a later
     * one: {@link JdkZlibDecoder} drops them.
     */
    private static final class SingleStreamZlibDecoder extends JdkZlibDecoder {

        SingleStreamZlibDecoder(ZlibWrapper wrapper) {
            super(wrapper, 0);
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

    /**
     * A snappy decoder that fails on a body that ends within a frame: {@link SnappyFrameDecoder} drops the part it has.
     */
    private static final class WholeFrameSnappyDecoder extends SnappyFrameDecoder {

        @Override
        protected void decodeLast(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) throws Exception {
            super.decodeLast(ctx, in, out);
            if (in.isReadable()) {
                throw new DecompressionException("The compressed body ended within a frame");
            }
        }
    }
}
