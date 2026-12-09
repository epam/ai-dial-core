package com.epam.aidial.core.server.proxy.embedded;

import com.epam.aidial.core.plugin.Call;
import com.epam.aidial.core.plugin.HostDelegate;
import com.epam.aidial.core.plugin.Response;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.RouteTemplate;
import com.epam.aidial.core.storage.http.HttpStatus;
import io.opentelemetry.sdk.trace.IdGenerator;
import io.vertx.core.Future;
import io.vertx.core.MultiMap;
import io.vertx.core.Promise;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.impl.ContextInternal;
import io.vertx.tracing.opentelemetry.VertxContextStorageProvider;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.Strings;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import javax.annotation.Nullable;

/**
 * Serves the in-process calls a plugin makes while it answers one attempt of an embedded pass, and the target pass of
 * an alias call that Core serves in process through its built-in forward plugin ({@link #forAliasHop}). Each call is a
 * child pass: an in-memory request routed by Core's own controller selection, authenticated by the per-request key
 * record of the plugin's pass, so it is served as that request sent to Core with that key (a create operation checked,
 * limited, charged and logged), with no HTTP request into Core and no key lookup.
 *
 * <p>Calls run on the plugin's context, the one {@code Plugin.handle} was called on, and their answers complete there.
 * Each child pass runs on a duplicate of the request's context, under Core's class loader, with its own locals but the
 * plugin's OTel context, so the child's HTTP origin calls are traced under the plugin's server span. {@link #close}
 * ends the attempt: open answers are cancelled and later calls get {@code 401}, as an HTTP child gets once the key is
 * deleted.
 */
@Slf4j
public final class VertxHostDelegate implements HostDelegate {

    private static final List<RouteTemplate> CREATE_ROUTES = List.of(RouteTemplate.POST_DEPLOYMENT,
            RouteTemplate.LLM_CHAT_COMPLETIONS_API, RouteTemplate.LLM_RESPONSES_API, RouteTemplate.LLM_RESPONSES_API_UNVERSIONED,
            RouteTemplate.LLM_MESSAGES_API);

    // a plugin whose calls come back to itself is stopped here: an in-process call has no connection pool or timeout
    // to slow it down, as a deployment calling itself over HTTP has
    static final int MAX_CALL_DEPTH = 32;

    private final Proxy proxy;
    private final ProxyContext parent;
    private final ContextInternal pluginContext;
    // the child passes run on duplicates of it: Core's code, under Core's class loader
    private final ContextInternal coreContext;
    // the key record the calls carry; null for the parent pass's proxy key, read at each call
    private final ApiKeyData callKey;
    // the calls serve the target pass of an alias call, which may write on the alias pass's span
    private final boolean aliasHop;
    private final Promise<Void> cancelled;
    /**
     * The answers of the calls whose passes may still write, cancelled when the attempt closes: the pass serving a call
     * then stops, as an HTTP child pass stops when its client goes away, instead of reading its upstream for an answer
     * nobody reads. An answer leaves once its pass has nothing left to write. Touched on the plugin's context only.
     */
    private final Set<EmbeddedServerResponse> responses = new HashSet<>();
    private boolean closed;

    /**
     * @param parent        the pass whose plugin makes the calls, with its proxy key
     * @param pluginContext the context the plugin was called on, where the answers and {@link #cancelled()} complete
     * @param coreContext   the request's context, on the plugin context's event loop: each child pass runs on a
     *                      duplicate. The same context as {@code pluginContext} for a plugin on Core's classpath
     */
    public VertxHostDelegate(Proxy proxy, ProxyContext parent, ContextInternal pluginContext, ContextInternal coreContext) {
        this(proxy, parent, pluginContext, coreContext, null, false, false);
    }

    private VertxHostDelegate(Proxy proxy, ProxyContext parent, ContextInternal pluginContext, ContextInternal coreContext,
                              ApiKeyData callKey, boolean closed, boolean aliasHop) {
        this.proxy = proxy;
        this.parent = parent;
        this.pluginContext = pluginContext;
        this.coreContext = coreContext;
        this.callKey = callKey;
        this.closed = closed;
        this.aliasHop = aliasHop;
        this.cancelled = pluginContext.promise();
    }

    /**
     * The host of a router's decide or notice request: its calls carry {@code callKey}, the decide request's key. A
     * notice carries no key, so with none the host is closed from the start and every call is answered {@code 401}.
     */
    public static VertxHostDelegate forRouter(Proxy proxy, ProxyContext parent, ContextInternal pluginContext, ContextInternal coreContext,
                                              @Nullable ApiKeyData callKey) {
        return new VertxHostDelegate(proxy, parent, pluginContext, coreContext, callKey, callKey == null, false);
    }

    /**
     * The host that serves the target pass of an alias call in process: {@code parent} is the alias pass. Its child
     * pass is marked as an alias target pass ({@link ProxyContext#isAliasTargetPass}).
     */
    public static VertxHostDelegate forAliasHop(Proxy proxy, ProxyContext parent, ContextInternal pluginContext, ContextInternal coreContext) {
        return new VertxHostDelegate(proxy, parent, pluginContext, coreContext, null, false, true);
    }

    /**
     * Whether the target pass of an alias hop under {@code aliasPass} may write on the current span: the alias pass has
     * a server span of its own, or is itself such a target pass (an alias candidate of a router behind an alias). An
     * alias that an origin plugin's call reached runs under the plugin's span, which its target must not write over.
     */
    static boolean writesOnAliasSpan(ProxyContext aliasPass) {
        return !aliasPass.isChildPass() || aliasPass.isAliasTargetPass();
    }

    /**
     * Whether a {@code POST} to {@code path} (without the query) reaches a create operation, whose pass takes the body
     * as a tree; any other pass reads it as bytes.
     */
    public static boolean takesBodyTree(String path) {
        return CREATE_ROUTES.stream().anyMatch(route -> route.matches(path));
    }

    @Override
    public Future<Void> cancelled() {
        return cancelled.future();
    }

    @Override
    public Future<Response> call(Call call) {
        if (!coreContext.inThread()) {
            // The plugin called from another thread, breaking the HostDelegate contract. `closed` and `responses` are plain
            // fields that close() changes on the request's event loop; when touched from another thread, an answer
            // could escape close() and outlive the request. So run this call again on that loop, and hand its answer
            // back via a promise that completes on the plugin's context.
            return rerouteToCoreContext(call);
        }

        if (call == null || call.method() == null || call.uri() == null) {
            return pluginContext.failedFuture(new IllegalArgumentException("A call needs a method and a uri"));
        }
        String path = pathOf(call.uri());
        // a create operation's pass takes the body as a tree; any other pass reads its bytes, as over HTTP
        boolean bodyAsTree = HttpMethod.POST.equals(call.method()) && takesBodyTree(path);
        if (bodyAsTree && call.body() == null) {
            return pluginContext.failedFuture(new IllegalArgumentException("A call to a create operation needs a body"));
        }
        ContextInternal childContext = coreContext.duplicate();
        Object otelContext = pluginContext.getLocal(VertxContextStorageProvider.ACTIVE_CONTEXT);
        if (otelContext != null) {
            childContext.putLocal(VertxContextStorageProvider.ACTIVE_CONTEXT, otelContext);
        }
        EmbeddedServerResponse response = new EmbeddedServerResponse(childContext, pluginContext);
        if (closed) {
            response.setStatusCode(HttpStatus.UNAUTHORIZED.getCode()).end("Unknown api key");
            return response.answer();
        }
        if (aliasHop && !bodyAsTree) {
            // an alias pass's request to its target: a toolset alias's chat completion names the toolset's MCP
            // endpoint, and fails, as a chat completion to the toolset does
            return pluginContext.failedFuture(new IllegalArgumentException("An alias hop serves the create operations only, not " + path));
        }
        if (bodyAsTree && isResponses(path) && call.body().path("background").asBoolean(false)) {
            return pluginContext.failedFuture(new IllegalArgumentException("A call cannot create a background response"));
        }
        if (isUploadOrWebSocket(call.headers())) {
            return pluginContext.failedFuture(new IllegalArgumentException("A file upload or a WebSocket is not a call: send it over HTTP"));
        }

        ApiKeyData key = callKey != null ? callKey : parent.getProxyApiKeyData();
        List<String> executionPath = key.getExecutionPath();
        if (executionPath != null && executionPath.size() >= MAX_CALL_DEPTH) {
            response.setStatusCode(HttpStatus.BAD_REQUEST.getCode()).end("Call depth limit reached: " + MAX_CALL_DEPTH);
            return response.answer();
        }

        EmbeddedServerRequest request = new EmbeddedServerRequest(call.method(), call.uri(), call.headers(), call.body(),
                bodyAsTree ? null : proxy.getTaskExecutor(), response);
        ProxyContext child = new ProxyContext(proxy, request, key, null, null,
                IdGenerator.random().generateSpanId(), parent.getTraceFlags());
        child.setCallTree(bodyAsTree ? call.body() : null);
        child.setAliasTargetPass(aliasHop && writesOnAliasSpan(parent));
        responses.add(response);
        response.finished().onSuccess(ignored -> {
            // once closed, close() owns the set: cancelling an answer may finish it while close() goes through the set
            if (!closed) {
                responses.remove(response);
            }
        });
        response.answer().onSuccess(answer -> {
            if (closed) {
                answer.cancel();
            }
        });
        // the bytes are read before the pass, on its context: over HTTP, Core answers a body over the size limit before
        // any controller reads it; a tree is not measured, as no create operation's call ever was
        childContext.runOnContext(ignored -> request.body().onComplete(bytes -> {
            if (closed) {
                // close() has cancelled the answer
                return;
            }
            if (bytes.succeeded() && bytes.result().length() > proxy.getResourceService().getMaxSize()) {
                response.setStatusCode(HttpStatus.REQUEST_ENTITY_TOO_LARGE.getCode()).end("Request body is too large");
                return;
            }
            Future<?> result;
            try {
                result = proxy.dispatch(child);
            } catch (Throwable e) {
                result = Future.failedFuture(e);
            }
            result.onFailure(error -> proxy.handleError(error, request));
        }));
        return response.answer();
    }

    private Future<Response> rerouteToCoreContext(Call call) {
        Promise<Response> answer = pluginContext.promise();
        try {
            coreContext.runOnContext(ignored -> {
                try {
                    call(call).onComplete(answer);
                } catch (Throwable t) {
                    // intentionally broad: an Error escaping here would reach the context's exception handler, and the
                    // plugin's future would never complete
                    answer.tryFail(t);
                }
            });
        } catch (RejectedExecutionException e) {
            // handle rejection such that host call always results in future
            answer.tryFail(e);
        }
        return answer.future();
    }

    private static boolean isUploadOrWebSocket(@Nullable MultiMap headers) {
        return headers != null && (Strings.CI.startsWith(headers.get(HttpHeaders.CONTENT_TYPE), "multipart/")
                || Strings.CI.contains(headers.get(HttpHeaders.UPGRADE), "websocket"));
    }

    /**
     * Ends the attempt because Core stopped waiting for its answer: {@link #cancelled()} completes, and the attempt
     * closes. Safe to call from any thread and more than once.
     */
    public void cancel() {
        pluginContext.emit(null, ignored -> cancelled.tryComplete());
        close();
    }

    /**
     * Ends the attempt the calls belong to. Safe to call from any thread and more than once.
     */
    public void close() {
        pluginContext.emit(null, ignored -> {
            if (closed) {
                return;
            }
            closed = true;
            responses.forEach(EmbeddedServerResponse::cancel);
            responses.clear();
        });
    }

    private static String pathOf(String uri) {
        int question = uri.indexOf('?');
        return question < 0 ? uri : uri.substring(0, question);
    }

    private static boolean isResponses(String path) {
        return RouteTemplate.LLM_RESPONSES_API.matches(path) || RouteTemplate.LLM_RESPONSES_API_UNVERSIONED.matches(path);
    }
}
