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
import io.vertx.core.streams.ReadStream;

import java.util.List;
import java.util.Set;

/**
 * Decorators that run a plugin directory's code in its {@link CallScope} whenever Core calls it. The registry wraps a
 * directory's providers once; the plugin a provider creates, its responses and their body streams are wrapped in turn.
 *
 * <p>{@code create} runs on the plugin's base context of the current event loop, so what the plugin sets up there
 * (timers, clients) stays on a context whose class loader is the plugin's. {@code handle} runs on the call context Core
 * gives it ({@link #callContext}), and Core's calls into the response and its body run there too. Calls with no Vert.x
 * context (what a provider declares, {@code validate}, {@code close}, a plugin called outside an embedded request) only
 * set the thread context class loader.
 */
public final class ScopedPlugins {

    private ScopedPlugins() {
    }

    /**
     * The context Core calls {@code plugin} on for the request on {@code requestContext}: a duplicate of the plugin's
     * base context on the request's event loop, with a copy of the request's locals ({@link PluginDirectoryRuntime}).
     * {@code requestContext} itself for a plugin Core does not load from a plugin directory.
     */
    public static ContextInternal callContext(Plugin plugin, ContextInternal requestContext) {
        return plugin instanceof ScopedPlugin scoped ? scoped.runtime.callContext(requestContext) : requestContext;
    }

    static final class ScopedProvider implements PluginProvider {

        private final PluginProvider delegate;
        private final PluginDirectoryRuntime runtime;

        ScopedProvider(PluginProvider delegate, PluginDirectoryRuntime runtime) {
            this.delegate = delegate;
            this.runtime = runtime;
        }

        PluginProvider delegate() {
            return delegate;
        }

        ClassLoader loader() {
            return runtime.loader();
        }

        // Every method of the provider, default ones included: a wrapper that kept a default would hide what the
        // provider declares. type() stays the default, which Core never calls: the default id() of the delegate does
        @Override
        public String id() {
            return runtime.loaderScope().call(delegate::id);
        }

        @Override
        public String description() {
            return runtime.loaderScope().call(delegate::description);
        }

        @Override
        public Set<PluginTarget> targets() {
            return runtime.loaderScope().call(delegate::targets);
        }

        @Override
        public ObjectNode settingsSchema() {
            return runtime.loaderScope().call(delegate::settingsSchema);
        }

        @Override
        public List<Problem> validate(ObjectNode settings) {
            return runtime.loaderScope().call(() -> delegate.validate(settings));
        }

        @Override
        public Plugin create(ObjectNode settings, Vertx vertx) {
            // the base context, not a request's: what the plugin sets up here outlives the request that got here first
            CallScope scope = vertx instanceof VertxInternal internal
                    ? CallScope.ofVertxContext(runtime.base(internal, ContextInternal.current()))
                    : runtime.loaderScope();
            Plugin plugin = scope.call(() -> delegate.create(settings, vertx));
            // null stays null: PluginManager reports a provider that returned none
            return plugin == null ? null : new ScopedPlugin(plugin, runtime);
        }
    }

    static final class ScopedPlugin implements Plugin {

        private final Plugin delegate;
        private final PluginDirectoryRuntime runtime;

        ScopedPlugin(Plugin delegate, PluginDirectoryRuntime runtime) {
            this.delegate = delegate;
            this.runtime = runtime;
        }

        Plugin delegate() {
            return delegate;
        }

        @Override
        public Future<Response> handle(Request request, HostDelegate host) {
            // the call context Core runs this on (callContext), or none outside an embedded request
            ContextInternal current = ContextInternal.current();
            CallScope scope = current != null && current.classLoader() == runtime.loader()
                    ? CallScope.ofVertxContext(current)
                    : runtime.loaderScope();
            Future<Response> answer = scope.call(() -> delegate.handle(request, host));
            // null stays null, and so does a null response: the embedded request reports both
            return answer == null ? null : answer.map(response -> response == null ? null : new ScopedResponse(response, scope));
        }

        @Override
        public void close() {
            runtime.loaderScope().run(delegate::close);
        }
    }

    private static final class ScopedResponse implements Response {

        private final Response delegate;
        private final CallScope scope;

        ScopedResponse(Response delegate, CallScope scope) {
            this.delegate = delegate;
            this.scope = scope;
        }

        @Override
        public int statusCode() {
            return scope.call(delegate::statusCode);
        }

        @Override
        public MultiMap headers() {
            return scope.call(delegate::headers);
        }

        @Override
        public ReadStream<Buffer> body() {
            ReadStream<Buffer> body = scope.call(delegate::body);
            return body == null ? null : new ScopedReadStream(body, scope);
        }

        @Override
        public void cancel() {
            scope.run(delegate::cancel);
        }
    }

    private static final class ScopedReadStream implements ReadStream<Buffer> {

        private final ReadStream<Buffer> delegate;
        private final CallScope scope;

        ScopedReadStream(ReadStream<Buffer> delegate, CallScope scope) {
            this.delegate = delegate;
            this.scope = scope;
        }

        @Override
        public ReadStream<Buffer> exceptionHandler(Handler<Throwable> handler) {
            return inScope(() -> delegate.exceptionHandler(handler));
        }

        @Override
        public ReadStream<Buffer> handler(Handler<Buffer> handler) {
            return inScope(() -> delegate.handler(handler));
        }

        @Override
        public ReadStream<Buffer> pause() {
            return inScope(delegate::pause);
        }

        @Override
        public ReadStream<Buffer> resume() {
            return inScope(delegate::resume);
        }

        @Override
        public ReadStream<Buffer> fetch(long amount) {
            return inScope(() -> delegate.fetch(amount));
        }

        @Override
        public ReadStream<Buffer> endHandler(Handler<Void> endHandler) {
            return inScope(() -> delegate.endHandler(endHandler));
        }

        private ScopedReadStream inScope(Runnable call) {
            scope.run(call);
            return this;
        }
    }
}
