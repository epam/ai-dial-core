package com.epam.aidial.core.server.proxy.embedded;

import com.epam.aidial.core.plugin.Response;
import com.epam.aidial.core.server.proxy.ProxyResponse;
import io.vertx.core.Context;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.MultiMap;
import io.vertx.core.Promise;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.streams.ReadStream;

/**
 * A plugin's answer as a {@link ProxyResponse}: the stream methods go to the plugin's body stream. A body with a
 * {@code gzip} or {@code deflate} content encoding is decoded first, and its answer loses the {@code Content-Encoding}
 * and {@code Content-Length} headers, as the Vert.x HTTP client does for an HTTP origin.
 */
final class EmbeddedProxyResponse implements ProxyResponse {

    private final Response answer;
    private final MultiMap headers;
    private final ReadStream<Buffer> body;
    private final DecompressedBody decompressedBody;
    private final Runnable onDiscard;
    private final Runnable onBodyRead;
    private boolean cancelled;

    /**
     * @param context   the context the plugin's body emits on, where the decoded body does
     * @param onDiscard what else ends with the answer: the in-process calls of the attempt
     */
    EmbeddedProxyResponse(Response answer, Context context, Runnable onDiscard) {
        this(answer, context, onDiscard, () -> {
        });
    }

    /**
     * @param onBodyRead runs once {@link #body()} has read the whole body or failed
     * @throws IllegalStateException when the answer has no headers or no body
     */
    EmbeddedProxyResponse(Response answer, Context context, Runnable onDiscard, Runnable onBodyRead) {
        if (answer.headers() == null) {
            throw new IllegalStateException("The plugin answered without headers");
        }
        if (answer.body() == null) {
            throw new IllegalStateException("The plugin answered without a body");
        }
        this.answer = answer;
        var wrapper = DecompressedBody.wrapperOf(answer.headers().get(HttpHeaders.CONTENT_ENCODING));
        if (wrapper == null) {
            this.headers = answer.headers();
            this.body = answer.body();
            this.decompressedBody = null;
        } else {
            this.headers = decodedHeaders(answer.headers());
            this.decompressedBody = new DecompressedBody(answer.body(), wrapper, context);
            this.body = decompressedBody;
        }
        this.onDiscard = onDiscard;
        this.onBodyRead = onBodyRead;
    }

    @Override
    public int statusCode() {
        return answer.statusCode();
    }

    @Override
    public MultiMap headers() {
        return headers;
    }

    @Override
    public String getHeader(CharSequence name) {
        return headers.get(name);
    }

    @Override
    public Future<Buffer> body() {
        Promise<Buffer> promise = Promise.promise();
        Buffer content = Buffer.buffer();
        body.exceptionHandler(promise::tryFail);
        body.endHandler(ignored -> promise.tryComplete(content));
        body.handler(content::appendBuffer);
        body.resume();
        return promise.future().onComplete(ignored -> onBodyRead.run());
    }

    @Override
    public void discard() {
        if (!cancelled) {
            cancelled = true;
            if (decompressedBody != null) {
                decompressedBody.close();
            }
            answer.cancel();
            onDiscard.run();
        }
    }

    private static MultiMap decodedHeaders(MultiMap encoded) {
        return MultiMap.caseInsensitiveMultiMap().addAll(encoded)
                .remove(HttpHeaders.CONTENT_ENCODING)
                .remove(HttpHeaders.CONTENT_LENGTH);
    }

    @Override
    public EmbeddedProxyResponse exceptionHandler(Handler<Throwable> handler) {
        body.exceptionHandler(handler);
        return this;
    }

    @Override
    public EmbeddedProxyResponse handler(Handler<Buffer> handler) {
        body.handler(handler);
        return this;
    }

    @Override
    public EmbeddedProxyResponse pause() {
        body.pause();
        return this;
    }

    @Override
    public EmbeddedProxyResponse resume() {
        body.resume();
        return this;
    }

    @Override
    public EmbeddedProxyResponse fetch(long amount) {
        body.fetch(amount);
        return this;
    }

    @Override
    public EmbeddedProxyResponse endHandler(Handler<Void> endHandler) {
        body.endHandler(endHandler);
        return this;
    }
}
