package com.epam.aidial.core.server.proxy.embedded;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.compression.DecompressionException;
import io.netty.handler.codec.compression.JdkZlibDecoder;
import io.netty.handler.codec.compression.ZlibWrapper;
import io.vertx.core.Context;
import io.vertx.core.Handler;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.streams.ReadStream;
import io.vertx.core.streams.impl.InboundBuffer;

import java.util.Locale;
import javax.annotation.Nullable;

/**
 * The body of a plugin's answer with a {@code gzip} or {@code deflate} content encoding, decoded chunk by chunk as the
 * Vert.x HTTP client does for an HTTP origin ({@code HttpContentDecompressor}). Back-pressure of the reader reaches the
 * plugin's stream, and the decoder is released when the body ends, fails, or is {@link #close closed}.
 */
final class DecompressedBody implements ReadStream<Buffer> {

    private static final int HIGH_WATER_MARK = 16;

    private final ReadStream<Buffer> source;
    private final Context context;
    private final JdkZlibDecoder zlibDecoder;
    private final EmbeddedChannel decoder;
    private final InboundBuffer<Object> decoded;
    private Handler<Buffer> handler;
    private Handler<Void> endHandler;
    private Handler<Throwable> exceptionHandler;
    private boolean paused;
    private boolean received;
    private boolean sourceEnded;
    private boolean released;
    private Throwable failure;

    DecompressedBody(ReadStream<Buffer> source, ZlibWrapper wrapper, Context context) {
        this.source = source;
        this.context = context;
        this.zlibDecoder = new JdkZlibDecoder(wrapper);
        this.decoder = new EmbeddedChannel(zlibDecoder);
        this.decoded = InboundBuffer.createPaused(context, HIGH_WATER_MARK, ignored -> onDrain(), this::emit);
        source.exceptionHandler(this::onSourceFailure);
        source.endHandler(ignored -> onSourceEnd());
        source.handler(this::onSourceChunk);
        // the source flows while the queue of decoded chunks has room, whatever the reader asks for
        source.resume();
    }

    /**
     * The decoder for a {@code Content-Encoding} value, as {@code HttpContentDecompressor} picks it, or null when the
     * encoding is not one that decodes without a native library.
     */
    @Nullable
    static ZlibWrapper wrapperOf(@Nullable String contentEncoding) {
        if (contentEncoding == null) {
            return null;
        }
        return switch (contentEncoding.trim().toLowerCase(Locale.ROOT)) {
            case "gzip", "x-gzip" -> ZlibWrapper.GZIP;
            case "deflate", "x-deflate" -> ZlibWrapper.ZLIB_OR_NONE;
            default -> null;
        };
    }

    void close() {
        release();
    }

    private void onSourceChunk(Buffer chunk) {
        if (failure != null || released) {
            return;
        }
        if (zlibDecoder.isClosed() && chunk.length() > 0) {
            fail(new DecompressionException("The compressed stream is followed by more data"));
            return;
        }
        received = true;
        try {
            decoder.writeInbound(chunk.getByteBuf().retain());
        } catch (RuntimeException e) {
            fail(e);
            return;
        }
        drainDecoder();
    }

    private void onSourceEnd() {
        if (failure != null || released) {
            return;
        }
        sourceEnded = true;
        try {
            decoder.finish();
        } catch (RuntimeException e) {
            fail(e);
            return;
        }
        drainDecoder();
        if (received && !zlibDecoder.isClosed()) {
            fail(new DecompressionException("The compressed body ends before its compressed stream does"));
            return;
        }
        release();
        decoded.write(InboundBuffer.END_SENTINEL);
    }

    private void drainDecoder() {
        var writable = true;
        for (ByteBuf out = decoder.readInbound(); out != null; out = decoder.readInbound()) {
            try {
                if (out.isReadable()) {
                    writable &= decoded.write(Buffer.buffer(ByteBufUtil.getBytes(out)));
                }
            } finally {
                out.release();
            }
        }
        if (!writable) {
            source.pause();
        }
    }

    private void onDrain() {
        if (failure == null) {
            source.resume();
        }
    }

    private void onSourceFailure(Throwable error) {
        if (!sourceEnded) {
            fail(error);
        }
    }

    private void fail(Throwable error) {
        if (failure != null) {
            return;
        }
        failure = error;
        release();
        source.pause();
        if (exceptionHandler != null) {
            exceptionHandler.handle(error);
        }
    }

    private void release() {
        if (!released) {
            released = true;
            try {
                decoder.finishAndReleaseAll();
            } catch (RuntimeException e) {
                // the decoder is dropped: whatever it still holds is not the answer anymore
            }
        }
    }

    private void emit(Object item) {
        if (failure != null) {
            return;
        }
        if (item == InboundBuffer.END_SENTINEL) {
            if (endHandler != null) {
                endHandler.handle(null);
            }
        } else if (handler != null) {
            handler.handle((Buffer) item);
        }
    }

    @Override
    public ReadStream<Buffer> exceptionHandler(Handler<Throwable> handler) {
        this.exceptionHandler = handler;
        var error = failure;
        if (handler != null && error != null) {
            // a body that failed before the reader listened still reports it, from a task of its own
            context.runOnContext(ignored -> handler.handle(error));
        }
        return this;
    }

    @Override
    public ReadStream<Buffer> handler(Handler<Buffer> handler) {
        this.handler = handler;
        if (handler != null && !paused) {
            decoded.resume();
        }
        return this;
    }

    @Override
    public ReadStream<Buffer> pause() {
        paused = true;
        decoded.pause();
        return this;
    }

    @Override
    public ReadStream<Buffer> resume() {
        paused = false;
        decoded.resume();
        return this;
    }

    @Override
    public ReadStream<Buffer> fetch(long amount) {
        decoded.fetch(amount);
        return this;
    }

    @Override
    public ReadStream<Buffer> endHandler(Handler<Void> endHandler) {
        this.endHandler = endHandler;
        return this;
    }
}
