package com.epam.aidial.core.server.proxy.embedded;

import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.server.ContextManager;
import com.epam.aidial.core.server.ProxyContext;
import io.vertx.core.Handler;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.impl.ContextInternal;
import io.vertx.core.streams.ReadStream;
import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.annotation.Nullable;

/**
 * A plugin's body whose handlers run on the request's context, whichever context the plugin emits on: what reads it
 * keeps the request's class loader and locals, and never runs off the request's event loop. The control methods go to
 * the plugin's body as they are.
 */
@Slf4j
final class RequestContextStream implements ReadStream<Buffer> {

    private final ReadStream<Buffer> source;
    private final ContextInternal requestContext;
    private final AtomicBoolean forceQueueing = new AtomicBoolean();
    @Nullable
    private volatile Handler<Throwable> rejectionHandler;

    RequestContextStream(ReadStream<Buffer> source, ContextInternal requestContext) {
        this.source = source;
        this.requestContext = requestContext;
    }

    /**
     * @param handler run on the emitting thread when the request's loop is shut down and an event cannot reach it;
     *                null when there is nothing to fail
     */
    RequestContextStream rejectionHandler(@Nullable Handler<Throwable> handler) {
        this.rejectionHandler = handler;
        return this;
    }

    @Override
    public RequestContextStream exceptionHandler(Handler<Throwable> handler) {
        source.exceptionHandler(onRequestContext(handler));
        return this;
    }

    @Override
    public RequestContextStream handler(Handler<Buffer> handler) {
        source.handler(onRequestContext(handler));
        return this;
    }

    @Override
    public RequestContextStream pause() {
        source.pause();
        return this;
    }

    @Override
    public RequestContextStream resume() {
        source.resume();
        return this;
    }

    @Override
    public RequestContextStream fetch(long amount) {
        source.fetch(amount);
        return this;
    }

    @Override
    public RequestContextStream endHandler(Handler<Void> endHandler) {
        source.endHandler(onRequestContext(endHandler));
        return this;
    }

    /**
     * On the request's context: run handler inline on event loop, unless plugin violates the rule, then switch to queue
     * until end-of-life of the request
     */
    private <E> Handler<E> onRequestContext(Handler<E> handler) {
        if (handler == null) {
            return null;
        }
        return event -> onRequestContext(handler, event);
    }

    private <E> void onRequestContext(Handler<E> handler, E event) {
        if (!forceQueueing.get() && requestContext.inThread()) {
            requestContext.emit(event, handler);
            return;
        }
        if (forceQueueing.compareAndSet(false, true)) {
            // log from request context to access proxy context
            queue(() -> requestContext.emit(null, ignored -> warnOffLoop()));
        }
        queue(() -> requestContext.emit(event, handler));
    }

    private void queue(Runnable task) {
        try {
            requestContext.executor().execute(task);
        } catch (RejectedExecutionException e) {
            // the request's loop is shut down, as only when Core stops: the event is dropped, never thrown at the plugin
            Handler<Throwable> onRejected = rejectionHandler;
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
