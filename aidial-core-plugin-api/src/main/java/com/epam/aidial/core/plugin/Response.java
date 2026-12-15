package com.epam.aidial.core.plugin;

import io.vertx.core.MultiMap;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.streams.ReadStream;

/**
 * A plugin's answer. Core relays it as it relays an HTTP origin's answer: the status, the headers and the body. As for
 * an HTTP origin, Core decodes a body whose single {@code Content-Encoding} value is {@code gzip}, {@code x-gzip},
 * {@code deflate}, {@code x-deflate} or {@code snappy}, in any case, and drops the {@code Content-Encoding} and
 * {@code Content-Length} headers, so a plugin can hand over an upstream's body as received. A gzip or deflate body must
 * be one whole compressed stream: one cut short, or followed by more data such as a second gzip member, fails as a body
 * that does not decode. As for an HTTP origin, an incomplete final snappy frame is discarded and decoding ends normally.
 * A body in any other encoding, or with several {@code Content-Encoding} values, is relayed as it is.
 */
public interface Response {

    int statusCode();

    MultiMap headers();

    /**
     * The body. It emits on the context {@link Plugin#handle} was called on, and only from a task of its own: never
     * from inside a call Core makes to it ({@code handler}, {@code endHandler}, {@code fetch}, {@code resume}), as Core
     * sets its handlers one after another. It flows once Core has set a handler, unless Core pauses it.
     */
    ReadStream<Buffer> body();

    /**
     * Called when Core stops reading the answer early: the client went away, or Core retries past this answer. The
     * plugin stops producing the body and releases what it holds.
     */
    void cancel();
}
