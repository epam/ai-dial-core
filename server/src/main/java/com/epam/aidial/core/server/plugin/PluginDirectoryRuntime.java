package com.epam.aidial.core.server.plugin;

import io.netty.channel.EventLoop;
import io.vertx.core.impl.ContextInternal;
import io.vertx.core.impl.VertxInternal;
import io.vertx.core.impl.WorkerPool;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nullable;

/**
 * What a plugin directory's code runs on, shared by every provider of the directory and every plugin they create: the
 * directory's loader and its Vert.x contexts, one base context per event loop, created with that loader as their class
 * loader. Vert.x sets a context's class loader as the thread context class loader whenever it runs something on it, so
 * everything a plugin schedules from its own code (timers, {@code runOnContext}, {@code executeBlocking}, its HTTP
 * clients' callbacks, the futures of host calls) runs under the plugin's loader without Core wrapping it.
 *
 * <ul>
 *   <li>{@code create} runs on the base context of the current event loop: what the plugin sets up there outlives the
 *   request that got there first, and holds no request's data.</li>
 *   <li>{@code handle} runs on a call context: a duplicate of the base context on the request's event loop, so the
 *   plugin and Core still take turns on one thread. It starts with a copy of the request context's locals (the
 *   request's {@code ProxyContext} for the log layout, the OpenTelemetry context, ...), so the plugin's logs and traces
 *   stay attributed to the request. Core's calls into the answer and its body run there too. {@code handle} called
 *   off a call context fails: Core never calls it elsewhere.</li>
 *   <li>Core's own code goes back to the request's context, under Core's loader: its handlers on the answer, whichever
 *   context the plugin emits on, and the child passes of the plugin's host calls.</li>
 *   <li>Calls with no Vert.x context to run on (what a provider declares, {@code validate}, {@code close}) only set the
 *   thread context class loader ({@link #loaderScope}).</li>
 * </ul>
 *
 * <p>The base contexts take Core's worker pool ({@code AsyncTaskExecutor.workerPool()}), so a plugin's
 * {@code executeBlocking} runs as Core's own blocking tasks do, measured by the same {@code dial_async_task*} meters.
 */
final class PluginDirectoryRuntime {

    private final ClassLoader loader;
    private final WorkerPool workerPool;
    private final Map<EventLoop, ContextInternal> bases = new ConcurrentHashMap<>();

    PluginDirectoryRuntime(ClassLoader loader, WorkerPool workerPool) {
        this.loader = loader;
        this.workerPool = workerPool;
    }

    ClassLoader loader() {
        return loader;
    }

    /** For the calls that have no Vert.x context to run on: the loader alone. */
    CallScope loaderScope() {
        return CallScope.ofClassLoader(loader);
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

    /**
     * A duplicate of the base context on the request's event loop, with a copy of the request's locals.
     */
    ContextInternal callContext(ContextInternal requestContext) {
        ContextInternal duplicate = base(requestContext.owner(), requestContext).duplicate();
        // every request-scoped value Core and Vert.x keep is an entry of this map: ProxyContext, OTel, controller
        duplicate.localContextData().putAll(requestContext.localContextData());
        return duplicate;
    }
}
