package com.epam.aidial.core.server.proxy.embedded;

import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.plugin.Response;
import com.epam.aidial.core.server.ContextManager;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.proxy.ProxyResponse;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.MultiMap;
import io.vertx.core.Promise;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.impl.ContextInternal;
import io.vertx.core.streams.ReadStream;
import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.annotation.Nullable;

/**
 * A plugin's answer as a {@link ProxyResponse}: the stream methods go to the plugin's body stream. The handlers Core
 * sets on it run on the request's context, whichever context the plugin emits on: Core's code keeps the request's
 * class loader and locals.
 */
@Slf4j
final class EmbeddedProxyResponse implements ProxyResponse {

    private final Response answer;
    private final ReadStream<Buffer> body;
    private final ContextInternal requestContext;
    private final Runnable onDiscard;
    private final Runnable onBodyRead;
    private final AtomicBoolean forceQueueing = new AtomicBoolean();
    private boolean cancelled;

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
        this.answer = answer;
        this.body = answer.body();
        if (body == null) {
            throw new IllegalStateException("The plugin answered without a body");
        }
        this.requestContext = requestContext;
        this.onDiscard = onDiscard;
        this.onBodyRead = onBodyRead;
    }

    @Override
    public int statusCode() {
        return answer.statusCode();
    }

    @Override
    public MultiMap headers() {
        return answer.headers();
    }

    @Override
    public String getHeader(CharSequence name) {
        return answer.headers().get(name);
    }

    @Override
    public Future<Buffer> body() {
        Promise<Buffer> promise = Promise.promise();
        Buffer content = Buffer.buffer();
        // completed with the request's context current: its listeners are Core's. The chunks go there too, so a plugin
        // emitting from another thread neither races the end handler on the buffer nor has its chunks overtaken by the end
        body.exceptionHandler(onRequestContext(promise::tryFail, promise::tryFail));
        body.endHandler(onRequestContext(ignored -> promise.tryComplete(content), promise::tryFail));
        body.handler(onRequestContext(content::appendBuffer, promise::tryFail));
        body.resume();
        return promise.future().onComplete(ignored -> onBodyRead.run());
    }

    @Override
    public void discard() {
        if (!cancelled) {
            cancelled = true;
            answer.cancel();
            onDiscard.run();
        }
    }

    @Override
    public EmbeddedProxyResponse exceptionHandler(Handler<Throwable> handler) {
        body.exceptionHandler(onRequestContext(handler));
        return this;
    }

    @Override
    public EmbeddedProxyResponse handler(Handler<Buffer> handler) {
        body.handler(onRequestContext(handler));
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
        body.endHandler(onRequestContext(endHandler));
        return this;
    }

    /**
     * On the request's context: run handler inline on event loop, unless plugin violates the rule, then switch to queue
     * until end-of-life of the request
     */
    private <E> Handler<E> onRequestContext(Handler<E> handler) {
        // Core's relay: no promise to fail when the loop is gone, and its handlers never run off the loop
        return onRequestContext(handler, null);
    }

    /**
     * @param onRejected run on the emitting thread when the request's loop is shut down and the event cannot reach it;
     *                   null when there is nothing to fail
     */
    private <E> Handler<E> onRequestContext(Handler<E> handler, @Nullable Handler<Throwable> onRejected) {
        if (handler == null) {
            return null;
        }
        return event -> onRequestContext(handler, event, onRejected);
    }

    private <E> void onRequestContext(Handler<E> handler, E event, @Nullable Handler<Throwable> onRejected) {
        if (!forceQueueing.get() && requestContext.inThread()) {
            requestContext.emit(event, handler);
            return;
        }
        if (forceQueueing.compareAndSet(false, true)) {
            // log from request context to access proxy context
            queue(() -> requestContext.emit(null, ignored -> warnOffLoop()), onRejected);
        }
        queue(() -> requestContext.emit(event, handler), onRejected);
    }

    private void queue(Runnable task, @Nullable Handler<Throwable> onRejected) {
        try {
            requestContext.executor().execute(task);
        } catch (RejectedExecutionException e) {
            // the request's loop is shut down, as only when Core stops: the event is dropped, never thrown at the plugin
            if (onRejected != null) {
                onRejected.handle(e);
            }
        }
    }

    private static void warnOffLoop() {
        ProxyContext ctx = ContextManager.getProxyContext();
        Deployment deployment = ctx == null ? null : ctx.getDeployment();
        log.warn("The plugin of deployment {} emits its answer's body off the request's event loop, against the contract: "
                 + "the body's events are queued from now on", deployment == null ? "unknown" : deployment.getName());
    }
}
