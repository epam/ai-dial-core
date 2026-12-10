package com.epam.aidial.core.server.proxy.embedded;

import com.epam.aidial.core.config.Interceptor;
import com.epam.aidial.core.plugin.Caller;
import com.epam.aidial.core.plugin.Plugin;
import com.epam.aidial.core.plugin.Request;
import com.epam.aidial.core.plugin.Response;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.plugin.ScopedPlugins;
import com.epam.aidial.core.server.proxy.ProxyRequest;
import com.epam.aidial.core.server.proxy.ProxyResponse;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.vertx.ContextUtil;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.AsyncResult;
import io.vertx.core.Future;
import io.vertx.core.MultiMap;
import io.vertx.core.Promise;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.impl.ContextInternal;

import java.io.IOException;
import java.util.List;
import java.util.function.Supplier;
import javax.annotation.Nullable;

/**
 * A {@link ProxyRequest} answered by a plugin running in Core. Its futures complete on the request's Vert.x context,
 * as the HTTP client's do, so {@link #send(Buffer)} is called on the request's event loop and calls the plugin there,
 * on the plugin's call context ({@link ScopedPlugins#callContext}; the contexts are described in
 * {@code PluginDirectoryRuntime}). Not thread-safe: the request's context and the call context share its event loop.
 *
 * <p>The {@code Plugin} contract has the plugin complete its future and emit its body on its call context. A plugin
 * that breaks it and uses another thread still reaches Core on the request's event loop: Core moves the answer, its
 * body events ({@link ContextUtil#emitOn}) and the plugin's host calls ({@link VertxHostDelegate#call}) there. Events a
 * plugin emits from mixed threads may then reach Core out of order.
 */
public final class EmbeddedProxyRequest implements ProxyRequest {

    private final ContextInternal context;
    private final ProxyContext proxyContext;
    private final Supplier<Plugin> plugin;
    private final HttpMethod method;
    private final String baseUrl;
    private final String absoluteUri;
    private final MultiMap headers = MultiMap.caseInsensitiveMultiMap();
    // set for a router's decide or notice request, null for a request to a deployment's interface
    private final RouterRequest router;
    // the request of an alias pass to its target, served in process: its host marks the target pass
    private final boolean aliasHop;
    private EmbeddedProxyResponse response;
    // serves the calls the plugin makes while it answers this attempt; set when the attempt is sent
    private VertxHostDelegate host;
    private boolean reset;
    // the plugin's future completed
    private boolean settled;
    // the client went away before the plugin answered
    private boolean clientGone;

    /**
     * @param proxyContext the pass the plugin answers
     * @param plugin       the plugin, taken when the attempt is sent
     * @param baseUrl      the {@code dial-plugin://<name>} url the interface resolves to, or the alias pass's base url
     * @param absoluteUri  that url with the path and query, the plugin getting the path and query
     */
    public EmbeddedProxyRequest(ContextInternal context, ProxyContext proxyContext, Supplier<Plugin> plugin, HttpMethod method,
                         String baseUrl, String absoluteUri) {
        this(context, proxyContext, plugin, method, baseUrl, absoluteUri, null);
    }

    /**
     * @param router for a router's decide or notice request: the key its calls carry and the body tree it gets
     */
    public EmbeddedProxyRequest(ContextInternal context, ProxyContext proxyContext, Supplier<Plugin> plugin, HttpMethod method,
                         String baseUrl, String absoluteUri, RouterRequest router) {
        this(context, proxyContext, plugin, method, baseUrl, absoluteUri, router, false);
    }

    private EmbeddedProxyRequest(ContextInternal context, ProxyContext proxyContext, Supplier<Plugin> plugin, HttpMethod method,
                                 String baseUrl, String absoluteUri, RouterRequest router, boolean aliasHop) {
        this.context = context;
        this.proxyContext = proxyContext;
        this.plugin = plugin;
        this.method = method;
        this.baseUrl = baseUrl;
        this.absoluteUri = absoluteUri;
        this.router = router;
        this.aliasHop = aliasHop;
    }

    /**
     * The request of an alias pass ({@code proxyContext}) to its target, which {@code plugin} hands to the target pass
     * in process. As a request to a deployment's interface, except that its host marks the target pass as an alias
     * target pass ({@link VertxHostDelegate#forAliasHop}).
     */
    public static EmbeddedProxyRequest forAliasHop(ContextInternal context, ProxyContext proxyContext, Supplier<Plugin> plugin,
                                                   HttpMethod method, String baseUrl, String absoluteUri) {
        return new EmbeddedProxyRequest(context, proxyContext, plugin, method, baseUrl, absoluteUri, null, true);
    }

    /**
     * What sets a router's decide or notice request apart from a request to a deployment's interface. The calls of its
     * attempt carry {@code callKey}, none for a notice. Its plugin gets {@code bodyTree}, or no tree. The attempt does not
     * watch the client, whose leaving the decision handles. It closes once the plugin's answer has been read or has
     * failed.
     */
    public record RouterRequest(@Nullable ApiKeyData callKey, @Nullable ObjectNode bodyTree) {
    }

    @Override
    public MultiMap headers() {
        return headers;
    }

    @Override
    public ProxyRequest putHeader(CharSequence name, CharSequence value) {
        headers.set(name, value);
        return this;
    }

    @Override
    public Future<ProxyResponse> send() {
        return send(Buffer.buffer());
    }

    @Override
    public Future<ProxyResponse> send(Buffer body) {
        if (router != null) {
            return send(body, router.bodyTree());
        }
        // taken from the context, so that a later attempt does not get a tree an earlier call has changed
        ObjectNode tree = proxyContext.getRequestTree();
        proxyContext.setRequestTree(null);
        if (tree != null || body.length() == 0) {
            return send(body, tree);
        }
        // a retried attempt: the body is parsed again, off the event loop, and the plugin called back on this context
        return proxyContext.getProxy().getTaskExecutor().submit(() -> parseOrNull(body))
                .compose(parsed -> reset
                        ? Future.failedFuture(new IllegalStateException("The request was reset before the plugin was called"))
                        : send(body, parsed));
    }

    private Future<ProxyResponse> send(Buffer body, @Nullable ObjectNode tree) {
        Promise<ProxyResponse> promise = context.promise();

        PluginCreation created = setupPlugin();
        if (!(created instanceof ContextualizedPlugin(Plugin target, ContextInternal pluginContext))) {
            // Core is shutting down, or creating the plugin again failed: no attempt, so no host to close
            settled = true;
            promise.fail(((Failure) created).cause());
            return promise.future();
        }

        registerHost(pluginContext);

        if (router == null) {
            watchClient();
        }

        try {
            Request request = new Request(method, absoluteUri.substring(baseUrl.length()), headers, body, tree, caller());
            // Core goes on on the request's context, whichever context the plugin completed its future on
            Future<Response> answer = ContextUtil.dispatch(pluginContext, () -> target.handle(request, host));
            if (answer == null) {
                throw new IllegalStateException("The plugin returned a null future");
            }
            answer.onComplete(ContextUtil.emitOn(context, result -> onAnswer(result, promise)));
        } catch (RuntimeException | LinkageError e) {
            // plugin code threw: a jar missing a class throws NoClassDefFoundError on first use
            fail(promise, e);
        }

        return promise.future();
    }

    private PluginCreation setupPlugin() {
        Plugin target;
        ContextInternal pluginContext;
        try {
            target = plugin.get();
            pluginContext = ScopedPlugins.callContext(target, context);
            return new ContextualizedPlugin(target, pluginContext);
        } catch (Throwable t) {
            return new Failure(t);
        }
    }

    private void registerHost(ContextInternal pluginContext) {
        if (router != null) {
            host = VertxHostDelegate.forRouter(proxyContext.getProxy(), proxyContext, pluginContext, context, router.callKey());
        } else if (aliasHop) {
            host = VertxHostDelegate.forAliasHop(proxyContext.getProxy(), proxyContext, pluginContext, context);
        } else {
            host = new VertxHostDelegate(proxyContext.getProxy(), proxyContext, pluginContext, context);
        }
        // registered for a router request too: the pass's end closes an attempt nothing else closed
        proxyContext.addHostDelegate(host);
    }

    /**
     * The relay notices a client gone once it writes; while the plugin works, Core watches the connection itself.
     */
    private void watchClient() {
        HttpServerResponse client = proxyContext.getResponse();
        client.closeHandler(ignored -> onClientGone());
        if (client.closed()) {
            // a close handler set on a closed connection never fires: a client gone during the parse or a retry
            onClientGone();
        }
    }

    private void onAnswer(AsyncResult<Response> result, Promise<ProxyResponse> promise) {
        settled = true;
        Throwable failure = result.failed() ? result.cause() : null;
        EmbeddedProxyResponse answer = null;
        if (failure == null) {
            try {
                answer = toProxyResponse(result.result());
            } catch (RuntimeException | LinkageError e) {
                // thrown here, on a context the plugin completed, it would be swallowed and the request left hanging
                failure = e;
            }
        }
        if (failure != null && clientGone && !aliasHop && !(proxyContext.getDeployment() instanceof Interceptor)) {
            // ponytail: the pass ends here, as after a client gone from an application: no retry, no row, no
            // finalize; the per-request key and the trace's usage record expire by their TTL. Its attempts close,
            // so that their calls end
            proxyContext.closeHostDelegates();
        } else if (failure != null) {
            // for an alias hop or an interceptor's pass with its client gone too: the pass's failure path tries no
            // other candidate for a closed client, and its finalize deletes the key and writes the router row, as the
            // HTTP hop did
            fail(promise, failure);
        } else if (reset) {
            response = answer;
            answer.discard();
            promise.fail(new IllegalStateException("The request was reset before the plugin answered"));
        } else {
            response = answer;
            promise.complete(answer);
        }
    }

    /**
     * The plugin's answer as Core relays it. A null answer, or one without a body or headers, fails the attempt, as a
     * plugin that throws does.
     */
    private EmbeddedProxyResponse toProxyResponse(@Nullable Response answer) {
        if (answer == null) {
            throw new IllegalStateException("The plugin answered null");
        }
        return router == null
                ? new EmbeddedProxyResponse(answer, context, host::cancel)
                : new EmbeddedProxyResponse(answer, context, host::cancel, host::close);
    }

    private void fail(Promise<ProxyResponse> promise, Throwable error) {
        settled = true;
        if (router != null) {
            // a router request's attempt ends with its answer: its calls carry the decide key, which an in-process
            // call does not look up again, so invalidating the key alone would not stop them
            host.close();
        }
        promise.fail(error);
    }

    private static ObjectNode parseOrNull(Buffer body) {
        try {
            return ProxyUtil.parseObject(body);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private void onClientGone() {
        // runs on the request's context, on the event loop the plugin's callbacks run on too
        if (!settled && !reset) {
            clientGone = true;
            host.cancel();
        }
    }

    private Caller caller() {
        List<String> roles = proxyContext.getUserRoles();
        return new Caller(proxyContext.getUserId(), roles == null ? List.of() : List.copyOf(roles), proxyContext.getProject());
    }

    @Override
    public boolean reset() {
        reset = true;
        if (response != null) {
            // first: the plugin's answer is cancelled before the calls it may relay are
            response.discard();
        }
        if (host != null) {
            host.cancel();
        }
        return true;
    }

    @Override
    public String remoteAddress() {
        return baseUrl;
    }

    @Override
    public String absoluteUri() {
        return absoluteUri;
    }

    private sealed interface PluginCreation permits ContextualizedPlugin, Failure {}

    private record ContextualizedPlugin(Plugin plugin, ContextInternal context) implements PluginCreation {}

    private record Failure(Throwable cause) implements PluginCreation {}
}
