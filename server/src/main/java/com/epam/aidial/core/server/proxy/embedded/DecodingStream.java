package com.epam.aidial.core.server.proxy.embedded;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.compression.DecompressionException;
import io.netty.handler.codec.compression.ZlibDecoder;
import io.vertx.core.Context;
import io.vertx.core.Handler;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.impl.ContextInternal;
import io.vertx.core.streams.ReadStream;
import io.vertx.core.streams.impl.InboundBuffer;

import javax.annotation.Nullable;

/**
 * A compressed body decoded chunk by chunk, as the Vert.x HTTP client decodes an HTTP origin's. The decoded chunks wait
 * in a bounded queue for the reader's demand, and the source is paused while the queue is full, so the reader's
 * back-pressure reaches it. A body that does not decode fails and never ends; so does a gzip or deflate body that ends
 * before its compressed stream does or goes on after it, which a decoder of one stream tells (a body of several gzip
 * members fails, where the HTTP client decodes it, rather than be cut quietly). The source starts flowing once the
 * stream is read, and must emit on {@code context}: the stream is not thread-safe.
 */
final class DecodingStream implements ReadStream<Buffer> {

    private static final Object END = new Object();
    private static final long HIGH_WATER_MARK = 16;

    private final ReadStream<Buffer> source;
    private final Context context;
    private final EmbeddedChannel decoder;
    // closed at the end of its one compressed stream; null for a format without an end to tell
    private final ZlibDecoder completion;
    private final InboundBuffer<Object> decoded;
    private Handler<Buffer> handler;
    private Handler<Void> endHandler;
    private Handler<Throwable> exceptionHandler;
    // the reader set its demand: it flows from the start otherwise, as a Vert.x stream does
    private boolean demandSet;
    private boolean started;
    // a non-empty chunk came: an empty body has no compressed stream to end
    private boolean received;
    private boolean sourceEnded;
    private boolean released;
    private Throwable failure;

    /**
     * @param decoder    the decoder of the body's encoding, which this stream releases
     * @param completion the decoder's zlib handler, decoding one compressed stream and failing on data after its end:
     *                   a body ending before that stream ends fails too; null for a format without an end to tell
     */
    DecodingStream(ReadStream<Buffer> source, EmbeddedChannel decoder, @Nullable ZlibDecoder completion, Context context) {
        this.source = source;
        this.context = context;
        this.decoder = decoder;
        this.completion = completion;
        this.decoded = InboundBuffer.createPaused(context, HIGH_WATER_MARK, ignored -> onDrain(), this::deliver);
        // a reader's handler that throws is reported as on any other stream Core reads, not dropped
        this.decoded.exceptionHandler(((ContextInternal) context)::reportException);
    }

    @Override
    public DecodingStream exceptionHandler(Handler<Throwable> handler) {
        this.exceptionHandler = handler;
        Throwable error = failure;
        if (handler != null && error != null) {
            // a body that failed before the reader listened still reports it, from a task of its own
            context.runOnContext(ignored -> handler.handle(error));
        }
        return this;
    }

    @Override
    public DecodingStream handler(Handler<Buffer> handler) {
        this.handler = handler;
        if (handler != null) {
            if (!demandSet) {
                decoded.resume();
            }
            start();
        }
        return this;
    }

    @Override
    public DecodingStream pause() {
        demandSet = true;
        decoded.pause();
        return this;
    }

    @Override
    public DecodingStream resume() {
        demandSet = true;
        decoded.resume();
        start();
        return this;
    }

    @Override
    public DecodingStream fetch(long amount) {
        demandSet = true;
        decoded.fetch(amount);
        start();
        return this;
    }

    @Override
    public DecodingStream endHandler(Handler<Void> endHandler) {
        this.endHandler = endHandler;
        return this;
    }

    /**
     * Stops decoding and releases the decoder: the body is no longer read.
     */
    void close() {
        release();
        decoded.clear();
    }

    private void start() {
        if (started) {
            return;
        }
        started = true;
        source.exceptionHandler(this::onSourceFailure);
        source.endHandler(ignored -> onSourceEnd());
        source.handler(this::onSourceChunk);
        // the source flows while the queue has room, whatever the reader's demand
        source.resume();
    }

    private void onSourceChunk(Buffer chunk) {
        if (released) {
            return;
        }
        received |= chunk.length() > 0;
        try {
            decoder.writeInbound(Unpooled.wrappedBuffer(chunk.getBytes()));
            if (!queueDecoded()) {
                source.pause();
            }
        } catch (RuntimeException e) {
            fail(e);
        }
    }

    private void onSourceEnd() {
        if (released) {
            return;
        }
        sourceEnded = true;
        try {
            decoder.finish();
            queueDecoded();
            if (received && completion != null && !completion.isClosed()) {
                throw new DecompressionException("The compressed body ended before its compressed stream did");
            }
        } catch (RuntimeException e) {
            fail(e);
            return;
        }
        release();
        decoded.write(END);
    }

    /**
     * @return whether the queue has room for more
     */
    private boolean queueDecoded() {
        boolean writable = true;
        for (ByteBuf out = decoder.readInbound(); out != null; out = decoder.readInbound()) {
            try {
                if (out.isReadable()) {
                    writable &= decoded.write(Buffer.buffer(ByteBufUtil.getBytes(out)));
                }
            } finally {
                out.release();
            }
        }
        return writable;
    }

    private void onDrain() {
        if (!released) {
            source.resume();
        }
    }

    private void deliver(Object element) {
        if (failure != null) {
            // what was decoded before the failure is not the answer
            return;
        }
        if (element == END) {
            if (endHandler != null) {
                endHandler.handle(null);
            }
            return;
        }
        if (handler != null) {
            handler.handle((Buffer) element);
        }
    }

    private void onSourceFailure(Throwable error) {
        // the body ended whole: a later failure of the source is not the body's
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
                // the decoder's own failure, already reported or of a body no longer read
            }
        }
    }
}
