package com.epam.aidial.core.plugin;

import io.vertx.core.MultiMap;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.streams.ReadStream;

/**
 * A plugin's answer. Core relays it as it relays an HTTP origin's answer: the status, the headers and the body. As for
 * an HTTP origin, Core selects decoding from the first {@code Content-Encoding} header value, trimmed and matched
 * case-insensitively. It decodes {@code gzip}, {@code x-gzip}, {@code deflate}, {@code x-deflate} or {@code snappy} and
 * drops all {@code Content-Encoding} and {@code Content-Length} headers, so a plugin can hand over an upstream's body
 * as received. Gzip accepts concatenated members, as for an HTTP origin, but a malformed or truncated member fails as
 * a broken body. A deflate body must be one whole compressed stream: truncation or trailing data fails. As for an HTTP
 * origin, an incomplete final snappy frame is discarded and decoding ends normally.
 * Any other first value, including a comma-separated list, leaves the headers and body as given; later header entries
 * do not select decoding.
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
