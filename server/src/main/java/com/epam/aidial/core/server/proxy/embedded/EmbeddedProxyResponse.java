package com.epam.aidial.core.server.proxy.embedded;

import com.epam.aidial.core.plugin.Response;
import com.epam.aidial.core.server.proxy.ProxyResponse;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.MultiMap;
import io.vertx.core.Promise;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.impl.ContextInternal;
import io.vertx.core.streams.ReadStream;
import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A plugin's answer as a {@link ProxyResponse}, read as an HTTP origin's answer is: the handlers Core sets on it run on
 * the request's context, whichever context the plugin emits on ({@link RequestContextStream}), and an answer with a
 * {@code Content-Encoding} Core decodes reads decoded, its headers without {@code Content-Encoding} and
 * {@code Content-Length}, which describe the encoded body ({@link DecodingStream}).
 */
@Slf4j
final class EmbeddedProxyResponse implements ProxyResponse {

    private final Response answer;
    private final MultiMap headers;
    private final RequestContextStream rawBody;
    private final DecodingStream decodedBody;
    private final ReadStream<Buffer> body;
    private final Runnable onDiscard;
    private final Runnable onBodyRead;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private Promise<Buffer> bodyPromise;

    /**
     * @param requestContext the context of the request the answer is relayed to
     * @param onDiscard      what else ends with the answer: the in-process calls of the attempt
     */
    EmbeddedProxyResponse(Response answer, ContextInternal requestContext, Runnable onDiscard) {
        this(answer, requestContext, onDiscard, () -> {});
    }

    /**
     * @param onBodyRead runs once {@link #body()} has read the whole body or failed
     * @throws IllegalStateException when the answer has no headers or no body
     */
    EmbeddedProxyResponse(Response answer, ContextInternal requestContext, Runnable onDiscard, Runnable onBodyRead) {
        if (answer.headers() == null) {
            throw new IllegalStateException("The plugin answered without headers");
        }
        this.rawBody = rawBodyOnRequestContext(answer, requestContext);
        this.answer = answer;
        this.decodedBody = DecodingStream.of(answer.headers(), rawBody, requestContext);
        this.headers = decodedBody == null ? answer.headers() : decodedHeaders(answer);
        this.body = decodedBody == null ? rawBody : decodedBody;
        this.onDiscard = onDiscard;
        this.onBodyRead = onBodyRead;
    }

    private static RequestContextStream rawBodyOnRequestContext(Response answer, ContextInternal requestContext) {
        // taken once: a scoped plugin answer wraps its body anew on each call
        ReadStream<Buffer> rawBody = answer.body();
        if (rawBody == null) {
            throw new IllegalStateException("The plugin answered without a body");
        }
        // on the request's context first: the decoder then runs there too, where Core reads and pauses it
        return new RequestContextStream(rawBody, requestContext);
    }

    private static MultiMap decodedHeaders(Response answer) {
        return MultiMap.caseInsensitiveMultiMap().addAll(answer.headers())
            .remove(HttpHeaders.CONTENT_ENCODING)
            .remove(HttpHeaders.CONTENT_LENGTH);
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
        if (cancelled.get()) {
            return Future.<Buffer>failedFuture(new IllegalStateException("The plugin's answer was discarded"))
                    .onComplete(ignored -> onBodyRead.run());
        }
        Promise<Buffer> promise = Promise.promise();
        bodyPromise = promise;
        Future<Buffer> bodyFuture = promise.future().onComplete(ignored -> onBodyRead.run());
        // a plugin's body that throws on being read fails the read as one that fails later does, and the caller gets
        // the failed read whatever discarding the answer throws then
        ThrowableHandlingPolicy.run(() -> readWhole(promise), this::failBodyKeepingDiscardFailure);
        return bodyFuture;
    }

    /**
     * Fails the read of the whole body, then discards the answer: a body that failed is read no more, and the plugin is
     * told, as a failed HTTP origin's connection is closed. The read's listeners come first, so whatever the plugin's
     * cancel throws, Core's code waiting on the body has learnt of its failure.
     */
    private void failBody(Throwable error) {
        ThrowableHandlingPolicy.runAll(
                    () -> bodyPromise.tryFail(error),
                    () -> {
                        if (bodyPromise.future().failed()) {
                            discard();
                        }
                    }
        );
    }

    /**
     * Fails the read where what discarding the answer throws has nowhere to go: that goes with the failure, as suppressed.
     */
    private void failBodyKeepingDiscardFailure(Throwable error) {
        ThrowableHandlingPolicy.run(() -> failBody(error), discardFailure -> {
            // a plugin's cancel may throw the very failure of its body: a throwable cannot suppress itself
            if (discardFailure != error) {
                error.addSuppressed(discardFailure);
            }
            log.warn("Failed to discard the plugin's answer after a body read failure", discardFailure);
        });
    }

    private void readWhole(Promise<Buffer> promise) {
        Buffer content = Buffer.buffer();
        // completed with the request's context current: its listeners are Core's. The chunks go there too, so a plugin
        // emitting from another thread neither races the end handler on the buffer nor has its chunks overtaken by the end
        // an event the shut-down loop rejected is never thrown at the plugin, nor is what its cancel throws then
        rawBody.rejectionHandler(this::failBodyKeepingDiscardFailure);
        body.exceptionHandler(this::failBody);
        body.endHandler(ignored -> promise.tryComplete(content));
        body.handler(content::appendBuffer);
        body.resume();
    }

    @Override
    public void discard() {
        if (cancelled.compareAndSet(false, true)) {
            ThrowableHandlingPolicy.runAll(
                    this::closeDecodedBody,
                    answer::cancel,
                    onDiscard,
                    this::tryFailBodyPromise
            );
        }
    }

    private void closeDecodedBody() {
        if (decodedBody != null) {
            decodedBody.close();
        }
    }

    private void tryFailBodyPromise() {
        if (bodyPromise != null) {
            // a read under way ends here, whether or not the plugin fails its body on being cancelled
            bodyPromise.tryFail(new IllegalStateException("The plugin's answer was discarded while its body was read"));
        }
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
