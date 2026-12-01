package com.epam.aidial.core.server.plugin;

import com.epam.aidial.core.plugin.Call;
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
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.streams.ReadStream;

import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Decorators that set the thread context class loader to a plugin directory's loader whenever Core runs the plugin's
 * code, and restore the previous loader on return. The registry wraps a directory's providers once; everything a
 * provider hands back (the plugin, its responses, their body streams) is wrapped in turn, and so is the host a plugin
 * gets with each request: the plugin's callbacks on what the host answers (its futures, the answers' body streams)
 * run under the plugin's loader too. The rest of Core calls plugin code without knowing about class loaders.
 */
final class ScopedPlugins {

    private ScopedPlugins() {
    }

    private static <T> T call(ClassLoader loader, Supplier<T> call) {
        try (var _ = PluginClassLoaderScope.enter(loader)) {
            return call.get();
        }
    }

    private static void run(ClassLoader loader, Runnable call) {
        try (var _ = PluginClassLoaderScope.enter(loader)) {
            call.run();
        }
    }

    /**
     * A future whose callbacks run under the plugin's loader. Vert.x sets a context's own loader when it dispatches a
     * callback, so the loader is set inside the callback; a context-free promise then runs the plugin's callbacks
     * inline, on the thread that completed Core's future.
     */
    private static <T> Future<T> scopedFuture(ClassLoader loader, Future<T> future) {
        Promise<T> scoped = Promise.promise();
        future.onComplete(result -> run(loader, () -> scoped.handle(result)));
        return scoped.future();
    }

    private static <E> Handler<E> scopedHandler(ClassLoader loader, Handler<E> handler) {
        return handler == null ? null : event -> run(loader, () -> handler.handle(event));
    }

    record ScopedProvider(PluginProvider delegate, ClassLoader loader) implements PluginProvider {

        // Every method of the provider, default ones included: a wrapper that kept a default would hide what the
        // provider declares. type() stays the default, which Core never calls: the default id() of the delegate does
        @Override
        public String id() {
            return call(loader, delegate::id);
        }

        @Override
        public String description() {
            return call(loader, delegate::description);
        }

        @Override
        public Set<PluginTarget> targets() {
            return call(loader, delegate::targets);
        }

        @Override
        public ObjectNode settingsSchema() {
            return call(loader, delegate::settingsSchema);
        }

        @Override
        public List<Problem> validate(ObjectNode settings) {
            return call(loader, () -> delegate.validate(settings));
        }

        @Override
        public Plugin create(ObjectNode settings, Vertx vertx) {
            Plugin plugin = call(loader, () -> delegate.create(settings, vertx));
            // null stays null: PluginManager reports a provider that returned none
            return plugin == null ? null : new ScopedPlugin(plugin, loader);
        }
    }

    record ScopedPlugin(Plugin delegate, ClassLoader loader) implements Plugin {

        @Override
        public Future<Response> handle(Request request, HostDelegate host) {
            HostDelegate scopedHost = host == null ? null : new ScopedHost(host, loader);
            Future<Response> answer = call(loader, () -> delegate.handle(request, scopedHost));
            // null stays null, and so does a null response: the embedded request reports both
            return answer == null ? null : answer.map(response -> response == null ? null : new ScopedResponse(response, loader));
        }

        @Override
        public void close() {
            run(loader, delegate::close);
        }
    }

    record ScopedResponse(Response delegate, ClassLoader loader) implements Response {

        @Override
        public int statusCode() {
            return call(loader, delegate::statusCode);
        }

        @Override
        public MultiMap headers() {
            return call(loader, delegate::headers);
        }

        @Override
        public ReadStream<Buffer> body() {
            ReadStream<Buffer> body = call(loader, delegate::body);
            return body == null ? null : new ScopedReadStream(body, loader);
        }

        @Override
        public void cancel() {
            run(loader, delegate::cancel);
        }
    }

    record ScopedReadStream(ReadStream<Buffer> delegate, ClassLoader loader) implements ReadStream<Buffer> {

        @Override
        public ReadStream<Buffer> exceptionHandler(Handler<Throwable> handler) {
            run(loader, () -> delegate.exceptionHandler(handler));
            return this;
        }

        @Override
        public ReadStream<Buffer> handler(Handler<Buffer> handler) {
            run(loader, () -> delegate.handler(handler));
            return this;
        }

        @Override
        public ReadStream<Buffer> pause() {
            run(loader, delegate::pause);
            return this;
        }

        @Override
        public ReadStream<Buffer> resume() {
            run(loader, delegate::resume);
            return this;
        }

        @Override
        public ReadStream<Buffer> fetch(long amount) {
            run(loader, () -> delegate.fetch(amount));
            return this;
        }

        @Override
        public ReadStream<Buffer> endHandler(Handler<Void> endHandler) {
            run(loader, () -> delegate.endHandler(endHandler));
            return this;
        }
    }

    /** Core's side of one request: the plugin's callbacks on what it answers run under the plugin's loader. */
    record ScopedHost(HostDelegate delegate, ClassLoader loader) implements HostDelegate {

        @Override
        public Future<Response> call(Call call) {
            Future<Response> answer = delegate.call(call).map(response -> response == null ? null : new ScopedHostResponse(response, loader));
            return scopedFuture(loader, answer);
        }

        @Override
        public Future<Void> cancelled() {
            return scopedFuture(loader, delegate.cancelled());
        }
    }

    /** Core's answer to a call of the plugin: its methods are Core's code, the handlers set on its body the plugin's. */
    record ScopedHostResponse(Response delegate, ClassLoader loader) implements Response {

        @Override
        public int statusCode() {
            return delegate.statusCode();
        }

        @Override
        public MultiMap headers() {
            return delegate.headers();
        }

        @Override
        public ReadStream<Buffer> body() {
            ReadStream<Buffer> body = delegate.body();
            return body == null ? null : new ScopedHostBody(body, loader);
        }

        @Override
        public void cancel() {
            delegate.cancel();
        }
    }

    record ScopedHostBody(ReadStream<Buffer> delegate, ClassLoader loader) implements ReadStream<Buffer> {

        @Override
        public ReadStream<Buffer> exceptionHandler(Handler<Throwable> handler) {
            delegate.exceptionHandler(scopedHandler(loader, handler));
            return this;
        }

        @Override
        public ReadStream<Buffer> handler(Handler<Buffer> handler) {
            delegate.handler(scopedHandler(loader, handler));
            return this;
        }

        @Override
        public ReadStream<Buffer> pause() {
            delegate.pause();
            return this;
        }

        @Override
        public ReadStream<Buffer> resume() {
            delegate.resume();
            return this;
        }

        @Override
        public ReadStream<Buffer> fetch(long amount) {
            delegate.fetch(amount);
            return this;
        }

        @Override
        public ReadStream<Buffer> endHandler(Handler<Void> endHandler) {
            delegate.endHandler(scopedHandler(loader, endHandler));
            return this;
        }
    }
}
