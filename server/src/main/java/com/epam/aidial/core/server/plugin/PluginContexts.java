package com.epam.aidial.core.server.plugin;

import com.epam.aidial.core.plugin.Plugin;
import io.netty.channel.EventLoop;
import io.vertx.core.Handler;
import io.vertx.core.impl.ContextInternal;
import io.vertx.core.impl.VertxInternal;
import io.vertx.core.impl.WorkerPool;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import javax.annotation.Nullable;

/**
 * The Vert.x contexts a plugin directory's code runs on: one base context per event loop, created with the directory's
 * loader as its class loader. Vert.x sets a context's class loader as the thread context class loader whenever it runs
 * something on it, so everything a plugin schedules from its own code (timers, {@code runOnContext},
 * {@code executeBlocking}, its HTTP clients' callbacks, the futures of host calls) runs under the plugin's loader
 * without Core wrapping it.
 *
 * <p>A request's call into the plugin runs on a duplicate of the base context of the request's event loop, so the
 * plugin and Core still take turns on one thread. The duplicate starts with a copy of the request context's locals
 * (the request's {@code ProxyContext} for the log layout, the OpenTelemetry context, ...), so logs and traces of the
 * plugin's code stay attributed to the request.
 *
 * <p>The base contexts take Core's worker pool ({@code AsyncTaskExecutor.workerPool()}), so a plugin's
 * {@code executeBlocking} runs as Core's own blocking tasks do: a virtual thread per task, or Vert.x's worker pool when
 * {@code asyncTaskExecutor.useVirtualThreads} is {@code false}, measured by the same {@code dial_async_task*} meters.
 * Without one, Vert.x's worker pool, unmeasured.
 */
public final class PluginContexts {

    private final ClassLoader loader;
    @Nullable
    private final WorkerPool workerPool;
    private final Map<EventLoop, ContextInternal> bases = new ConcurrentHashMap<>();

    PluginContexts(ClassLoader loader) {
        this(loader, null);
    }

    /**
     * @param workerPool the pool of the contexts' {@code executeBlocking}; null for Vert.x's worker pool
     */
    PluginContexts(ClassLoader loader, @Nullable WorkerPool workerPool) {
        this.loader = loader;
        this.workerPool = workerPool;
    }

    /**
     * The context a call of {@code plugin} for the request on {@code requestContext} runs on: a duplicate of the
     * plugin's base context on the request's event loop, with a copy of the request's locals. {@code requestContext}
     * itself for a plugin Core does not load from a plugin directory.
     */
    public static ContextInternal callContext(Plugin plugin, ContextInternal requestContext) {
        return plugin instanceof ScopedPlugins.ScopedPlugin scoped ? scoped.contexts().duplicate(requestContext) : requestContext;
    }

    /**
     * Runs {@code call} with {@code context} as the current context, and so with its class loader as the thread context
     * class loader, restoring both on return. Inline, on whichever thread calls it.
     */
    public static <T> T call(ContextInternal context, Supplier<T> call) {
        if (context.isRunningOnContext()) {
            return call.get();
        }
        ContextInternal previous = context.beginDispatch();
        try {
            return call.get();
        } finally {
            context.endDispatch(previous);
        }
    }

    /**
     * {@code handler} run on {@code context}: Core's handlers on a plugin's stream keep the request's context whichever
     * context the plugin emits on. Inline on the context's event loop; from another thread, a task on that loop, as
     * Core's code is not thread-safe. As for an HTTP origin's stream, an exception the handler throws goes to the
     * context's exception handler, not to the plugin.
     */
    public static <E> Handler<E> on(ContextInternal context, Handler<E> handler) {
        return handler == null ? null : event -> context.emit(event, handler);
    }

    ClassLoader loader() {
        return loader;
    }

    /**
     * The plugin's base context on the event loop of {@code near}, or, when no context is current, on the event loop of
     * the context Vert.x creates or keeps for this thread.
     */
    ContextInternal base(VertxInternal vertx, @Nullable ContextInternal near) {
        EventLoop eventLoop = (near != null ? near : vertx.getOrCreateContext()).nettyEventLoop();
        // the context belongs to no deployment, so nothing undeploys it, nor closes the worker pool
        return bases.computeIfAbsent(eventLoop, loop -> vertx.createEventLoopContext(loop, workerPool, loader));
    }

    private ContextInternal duplicate(ContextInternal requestContext) {
        ContextInternal duplicate = base(requestContext.owner(), requestContext).duplicate();
        // every request-scoped value Core and Vert.x keep is an entry of this map: ProxyContext, OTel, controller
        duplicate.localContextData().putAll(requestContext.localContextData());
        return duplicate;
    }
}
