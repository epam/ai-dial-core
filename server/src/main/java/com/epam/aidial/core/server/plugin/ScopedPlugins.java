package com.epam.aidial.core.server.plugin;

import com.epam.aidial.core.plugin.HostDelegate;
import com.epam.aidial.core.plugin.Plugin;
import com.epam.aidial.core.plugin.PluginProvider;
import com.epam.aidial.core.plugin.PluginTarget;
import com.epam.aidial.core.plugin.Request;
import com.epam.aidial.core.plugin.Response;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.MultiMap;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.impl.ContextInternal;
import io.vertx.core.impl.VertxInternal;
import io.vertx.core.impl.WorkerPool;
import io.vertx.core.streams.ReadStream;

import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import javax.annotation.Nullable;

/**
 * Decorators that run a plugin directory's code under its loader whenever Core calls it. The registry wraps a
 * directory's providers once; the plugin a provider creates, its responses and their body streams are wrapped in turn.
 *
 * <p>{@code create} runs on the plugin's base context of the current event loop ({@link PluginContexts}), so what the
 * plugin sets up there (timers, clients) stays on a context whose class loader is the plugin's. {@code handle} runs on
 * the call context Core gives it ({@link PluginContexts#callContext}); Core's calls into the response and its body run
 * on that same context. What the plugin schedules from these calls, and the answers of its host calls, Vert.x runs on
 * the plugin's contexts, under its loader. Calls with no Vert.x context (what a provider declares, {@code validate},
 * {@code close}, a plugin called outside an embedded request) only set the thread context class loader.
 */
final class ScopedPlugins {

    private ScopedPlugins() {
    }

    private static <T> T call(ClassLoader loader, Supplier<T> call) {
        try (var _ = PluginClassLoaderScope.enter(loader)) {
            return call.get();
        }
    }

    /** On {@code context} when the plugin has one there, else under the loader alone. */
    private static <T> T call(@Nullable ContextInternal context, ClassLoader loader, Supplier<T> call) {
        return context == null ? call(loader, call) : PluginContexts.call(context, call);
    }

    private static void run(ClassLoader loader, Runnable call) {
        try (var _ = PluginClassLoaderScope.enter(loader)) {
            call.run();
        }
    }

    private static void run(@Nullable ContextInternal context, ClassLoader loader, Runnable call) {
        call(context, loader, () -> {
            call.run();
            return null;
        });
    }

    record ScopedProvider(PluginProvider delegate, PluginContexts contexts) implements PluginProvider {

        ScopedProvider(PluginProvider delegate, ClassLoader loader, @Nullable WorkerPool workerPool) {
            this(delegate, new PluginContexts(loader, workerPool));
        }

        // Every method of the provider, default ones included: a wrapper that kept a default would hide what the
        // provider declares. type() stays the default, which Core never calls: the default id() of the delegate does
        @Override
        public String id() {
            return call(contexts.loader(), delegate::id);
        }

        @Override
        public String description() {
            return call(contexts.loader(), delegate::description);
        }

        @Override
        public Set<PluginTarget> targets() {
            return call(contexts.loader(), delegate::targets);
        }

        @Override
        public ObjectNode settingsSchema() {
            return call(contexts.loader(), delegate::settingsSchema);
        }

        @Override
        public List<Problem> validate(ObjectNode settings) {
            return call(contexts.loader(), () -> delegate.validate(settings));
        }

        @Override
        public Plugin create(ObjectNode settings, Vertx vertx) {
            // the base context, not a request's: what the plugin sets up here outlives the request that got here first
            ContextInternal base = vertx instanceof VertxInternal internal ? contexts.base(internal, ContextInternal.current()) : null;
            Plugin plugin = call(base, contexts.loader(), () -> delegate.create(settings, vertx));
            // null stays null: PluginManager reports a provider that returned none
            return plugin == null ? null : new ScopedPlugin(plugin, contexts);
        }
    }

    record ScopedPlugin(Plugin delegate, PluginContexts contexts) implements Plugin {

        @Override
        public Future<Response> handle(Request request, HostDelegate host) {
            // the call context Core runs this on (PluginContexts.callContext), or none outside an embedded request
            ContextInternal current = ContextInternal.current();
            ContextInternal context = current != null && current.classLoader() == contexts.loader() ? current : null;
            Future<Response> answer = call(context, contexts.loader(), () -> delegate.handle(request, host));
            // null stays null, and so does a null response: the embedded request reports both
            return answer == null ? null : answer.map(response -> response == null ? null : new ScopedResponse(response, context, contexts.loader()));
        }

        @Override
        public void close() {
            run(contexts.loader(), delegate::close);
        }
    }

    record ScopedResponse(Response delegate, @Nullable ContextInternal context, ClassLoader loader) implements Response {

        @Override
        public int statusCode() {
            return call(context, loader, delegate::statusCode);
        }

        @Override
        public MultiMap headers() {
            return call(context, loader, delegate::headers);
        }

        @Override
        public ReadStream<Buffer> body() {
            ReadStream<Buffer> body = call(context, loader, delegate::body);
            return body == null ? null : new ScopedReadStream(body, context, loader);
        }

        @Override
        public void cancel() {
            run(context, loader, delegate::cancel);
        }
    }

    record ScopedReadStream(ReadStream<Buffer> delegate, @Nullable ContextInternal context, ClassLoader loader) implements ReadStream<Buffer> {

        @Override
        public ReadStream<Buffer> exceptionHandler(Handler<Throwable> handler) {
            run(context, loader, () -> delegate.exceptionHandler(handler));
            return this;
        }

        @Override
        public ReadStream<Buffer> handler(Handler<Buffer> handler) {
            run(context, loader, () -> delegate.handler(handler));
            return this;
        }

        @Override
        public ReadStream<Buffer> pause() {
            run(context, loader, delegate::pause);
            return this;
        }

        @Override
        public ReadStream<Buffer> resume() {
            run(context, loader, delegate::resume);
            return this;
        }

        @Override
        public ReadStream<Buffer> fetch(long amount) {
            run(context, loader, () -> delegate.fetch(amount));
            return this;
        }

        @Override
        public ReadStream<Buffer> endHandler(Handler<Void> endHandler) {
            run(context, loader, () -> delegate.endHandler(endHandler));
            return this;
        }
    }
}
