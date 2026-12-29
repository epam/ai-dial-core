package com.epam.aidial.core.server.proxy.embedded;

import com.epam.aidial.core.config.Key;
import com.epam.aidial.core.plugin.Call;
import com.epam.aidial.core.plugin.Response;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.service.ResourceService;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.Future;
import io.vertx.core.MultiMap;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.impl.ContextInternal;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class VertxHostDelegateTest {

    private static final int MAX_BODY_SIZE = 64;

    private static Vertx vertx;

    private ContextInternal pluginContext;
    private Proxy proxy;
    private ProxyContext parent;
    private final List<ProxyContext> dispatched = new CopyOnWriteArrayList<>();
    private VertxHostDelegate host;

    @BeforeAll
    static void startVertx() {
        vertx = Vertx.vertx();
    }

    @AfterAll
    static void stopVertx() {
        vertx.close();
    }

    @BeforeEach
    void createHost() {
        pluginContext = (ContextInternal) vertx.getOrCreateContext();
        proxy = mock(Proxy.class);
        when(proxy.dispatch(any())).thenAnswer(invocation -> {
            dispatched.add(invocation.getArgument(0));
            return Future.succeededFuture();
        });
        AsyncTaskExecutor executor = mock(AsyncTaskExecutor.class);
        when(executor.submit(any())).thenAnswer(invocation -> Future.succeededFuture(invocation.<Callable<?>>getArgument(0).call()));
        when(proxy.getTaskExecutor()).thenReturn(executor);
        ResourceService resourceService = mock(ResourceService.class);
        when(resourceService.getMaxSize()).thenReturn(MAX_BODY_SIZE);
        when(proxy.getResourceService()).thenReturn(resourceService);
        ApiKeyData key = new ApiKeyData();
        key.setOriginalKey(new Key());
        key.setPerRequestKey("per-request-key");
        key.setTraceId("trace-1");
        key.setSpanId("span-1");
        parent = mock(ProxyContext.class);
        when(parent.getProxyApiKeyData()).thenReturn(key);
        when(parent.getTraceFlags()).thenReturn("01");
        host = new VertxHostDelegate(proxy, parent, pluginContext, pluginContext);
    }

    // alias-in-process-hop: the target pass of an alias hop writes on the alias's span, unless that span is a plugin's

    @Test
    void testAliasTargetWritesOnTheAliasSpanUnlessItIsThePluginsSpan() {
        ProxyContext aliasWithServerSpan = mock(ProxyContext.class);
        assertTrue(VertxHostDelegate.writesOnAliasSpan(aliasWithServerSpan));

        ProxyContext aliasCalledByPlugin = mock(ProxyContext.class);
        when(aliasCalledByPlugin.isChildPass()).thenReturn(true);
        assertFalse(VertxHostDelegate.writesOnAliasSpan(aliasCalledByPlugin));

        // an alias candidate of a router that is itself an alias's target: the span is still the first alias's
        ProxyContext aliasCandidate = mock(ProxyContext.class);
        when(aliasCandidate.isChildPass()).thenReturn(true);
        when(aliasCandidate.isAliasTargetPass()).thenReturn(true);
        assertTrue(VertxHostDelegate.writesOnAliasSpan(aliasCandidate));
    }

    @Test
    void testAliasHopServesTheCreateRoutesOnly() throws Exception {
        VertxHostDelegate aliasHop = VertxHostDelegate.forAliasHop(proxy, parent, pluginContext, pluginContext);

        assertThrows(ExecutionException.class, () -> await(on(pluginContext,
                () -> aliasHop.call(new Call("/v1/toolset/search/mcp", MultiMap.caseInsensitiveMultiMap(), body())))));
        on(pluginContext, () -> aliasHop.call(new Call("/openai/deployments/m/chat/completions", MultiMap.caseInsensitiveMultiMap(), body())));

        awaitCondition(() -> dispatched.size() == 1);
        assertEquals("/openai/deployments/m/chat/completions", dispatched.get(0).getRequest().path());
    }

    @Test
    void testCallOutsideTheCreateRoutesTakesTheBodyAsBytes() throws Exception {
        call(HttpMethod.PUT, "/v1/conversations/b/c", body());

        awaitCondition(() -> dispatched.size() == 1);
        ProxyContext child = dispatched.get(0);
        assertNull(child.getCallTree());
        assertEquals("application/json", child.getRequest().getHeader("content-type"));
        assertEquals("{\"model\":\"m\"}", await(child.getRequest().body()).toString());
    }

    @Test
    void testBackgroundResponsesCallFails() {
        ObjectNode body = body().put("background", true);

        assertThrows(ExecutionException.class, () -> await(call("/openai/v1/responses", body)));
        verify(proxy, never()).dispatch(any());
    }

    @Test
    void testCreateRoutesDispatched() throws Exception {
        for (String uri : List.of("/openai/deployments/m/chat/completions?api-version=1", "/openai/deployments/m/embeddings",
                "/openai/v1/chat/completions", "/openai/v1/responses", "/openai/responses", "/anthropic/v1/messages")) {
            call(uri, body());
        }

        awaitCondition(() -> dispatched.size() == 6);
        ProxyContext child = dispatched.get(0);
        assertTrue(child.isChildPass());
        assertEquals("trace-1", child.getTraceId());
        assertEquals("span-1", child.getParentSpanId());
        assertEquals(16, child.getSpanId().length());
        assertNotEquals(dispatched.get(1).getSpanId(), child.getSpanId());
        assertEquals("/openai/deployments/m/chat/completions", child.getRequest().path());
        assertNotNull(child.getCallTree());
        assertEquals(0, await(child.getRequest().body()).length());
    }

    @Test
    void testCallAfterCloseAnswers401() throws Exception {
        host.close();

        Response answer = await(call("/openai/v1/chat/completions", body()));

        assertEquals(401, answer.statusCode());
        verify(proxy, never()).dispatch(any());
    }

    @Test
    void testCallAtTheDepthLimitAnswers400() throws Exception {
        parent.getProxyApiKeyData().setExecutionPath(Collections.nCopies(VertxHostDelegate.MAX_CALL_DEPTH, "app"));

        Response answer = await(call("/openai/v1/chat/completions", body()));

        assertEquals(400, answer.statusCode());
        verify(proxy, never()).dispatch(any());
    }

    @Test
    void testRouterHostCallsCarryItsKey() throws Exception {
        ApiKeyData decideKey = new ApiKeyData();
        decideKey.setOriginalKey(new Key());
        decideKey.setPerRequestKey("decide-key");
        decideKey.setTraceId("trace-2");
        decideKey.setSpanId("span-2");
        host = VertxHostDelegate.forRouter(proxy, parent, pluginContext, pluginContext, decideKey);

        call("/openai/v1/chat/completions", body());

        awaitCondition(() -> dispatched.size() == 1);
        ProxyContext child = dispatched.get(0);
        assertEquals("trace-2", child.getTraceId());
        assertEquals("span-2", child.getParentSpanId());
    }

    @Test
    void testRouterHostWithoutKeyIsClosed() throws Exception {
        host = VertxHostDelegate.forRouter(proxy, parent, pluginContext, pluginContext, null);

        Response answer = await(call("/openai/v1/chat/completions", body()));

        assertEquals(401, answer.statusCode());
        verify(proxy, never()).dispatch(any());
    }

    @Test
    void testCancelCompletesCancelled() throws Exception {
        host.cancel();

        await(host.cancelled());
        assertEquals(401, await(call("/openai/v1/chat/completions", body())).statusCode());
    }

    @Test
    void testCloseLeavesCancelledPending() throws Exception {
        host.close();
        // a call after close runs after the close on the plugin's context
        await(call("/openai/v1/chat/completions", body()));

        assertFalse(host.cancelled().isComplete());
    }

    @Test
    void testPendingCallFailsOnClose() {
        Future<Response> pending = call("/openai/v1/chat/completions", body());
        awaitConditionQuietly(() -> dispatched.size() == 1);

        host.close();

        assertThrows(ExecutionException.class, () -> await(pending));
    }

    @Test
    void testChildStoppedOnClose() throws Exception {
        call("/openai/v1/chat/completions", body());
        awaitCondition(() -> dispatched.size() == 1);

        host.close();
        ProxyContext child = dispatched.get(0);
        on(child, () -> child.getResponse().setChunked(true).write(Buffer.buffer("late")));

        awaitCondition(() -> child.getResponse().closed());
        Future<Void> next = on(child, () -> child.getResponse().write(Buffer.buffer("more")));
        assertThrows(ExecutionException.class, () -> await(next));
    }

    @Test
    void testEndedAnswerOutlivesClose() throws Exception {
        Future<Response> pending = call("/openai/v1/chat/completions", body());
        awaitCondition(() -> dispatched.size() == 1);
        ProxyContext child = dispatched.get(0);
        on(child, () -> child.getResponse().end("done"));
        Response answer = await(pending);

        // its pass had nothing left to write, so the attempt no longer holds the answer to cancel it
        host.close();
        CompletableFuture<String> read = new CompletableFuture<>();
        Buffer seen = Buffer.buffer();
        on(pluginContext, () -> answer.body().exceptionHandler(read::completeExceptionally)
                .handler(seen::appendBuffer).endHandler(ignored -> read.complete(seen.toString())));

        assertEquals("done", read.get(5, TimeUnit.SECONDS));
    }

    // deployment-origin "Core's API through the host"

    @Test
    void testUserInfoCallDispatchedAsChildPass() throws Exception {
        call(HttpMethod.GET, "/v1/user/info", null);

        awaitCondition(() -> dispatched.size() == 1);
        ProxyContext child = dispatched.get(0);
        assertEquals(HttpMethod.GET, child.getRequest().method());
        assertEquals("/v1/user/info", child.getRequest().path());
        assertTrue(child.isChildPass());
        assertNull(child.getCallTree());
    }

    @Test
    void testUserInfoCallPastTheDepthLimit() throws Exception {
        parent.getProxyApiKeyData().setExecutionPath(Collections.nCopies(VertxHostDelegate.MAX_CALL_DEPTH, "app"));

        Response answer = await(call(HttpMethod.GET, "/v1/user/info", null));

        assertEquals(400, answer.statusCode());
        verify(proxy, never()).dispatch(any());
    }

    @Test
    void testCallWithoutMethodOrUriFails() {
        assertThrows(ExecutionException.class, () -> await(call(null, "/openai/v1/chat/completions", body())));
        assertThrows(ExecutionException.class, () -> await(call(HttpMethod.GET, null, null)));
        verify(proxy, never()).dispatch(any());
    }

    @Test
    void testAnyMethodAndRouteDispatched() throws Exception {
        call(HttpMethod.GET, "/v1/user/limits", null);
        call(HttpMethod.DELETE, "/v1/conversations/b/c", null);
        call(HttpMethod.POST, "/v1/ops/resource/share/list", body());
        call(HttpMethod.GET, "/v1/user/info", body());

        awaitCondition(() -> dispatched.size() == 4);
    }

    @Test
    void testCreateCallWithoutBodyFails() {
        assertThrows(ExecutionException.class, () -> await(call("/openai/v1/chat/completions", null)));
        verify(proxy, never()).dispatch(any());
    }

    @Test
    void testBodyOverTheSizeLimitAnswers413() throws Exception {
        ObjectNode large = body().put("text", "x".repeat(MAX_BODY_SIZE));

        Response answer = await(call(HttpMethod.PUT, "/v1/conversations/b/c", large));

        assertEquals(413, answer.statusCode());
        verify(proxy, never()).dispatch(any());
        // a create operation's tree is not measured
        call("/openai/v1/chat/completions", large);
        awaitCondition(() -> dispatched.size() == 1);
    }

    @Test
    void testUploadOrWebSocketCallFails() {
        MultiMap upload = MultiMap.caseInsensitiveMultiMap().add("Content-Type", "multipart/form-data; boundary=b");
        MultiMap webSocket = MultiMap.caseInsensitiveMultiMap().add("Upgrade", "websocket");

        assertThrows(ExecutionException.class, () -> await(on(pluginContext,
                () -> host.call(new Call(HttpMethod.PUT, "/v1/files/b/f.txt", upload, null)))));
        assertThrows(ExecutionException.class, () -> await(on(pluginContext,
                () -> host.call(new Call(HttpMethod.GET, "/v1/route/r", webSocket, null)))));
        verify(proxy, never()).dispatch(any());
    }

    // plugin-call-user-info design D5: the call's own fields first, then the closed host's 401

    @Test
    void testChecksAfterCloseKeepTheirOrder() throws Exception {
        host.close();

        assertThrows(ExecutionException.class, () -> await(call(null, "/v1/user/info", null)));
        assertEquals(401, await(call(HttpMethod.GET, "/v1/user/limits", null)).statusCode());
        verify(proxy, never()).dispatch(any());
    }

    @Test
    void testCallOffTheEventLoopRunsOnIt() throws Exception {
        // this test thread is not the request's event loop: the attempt's state is touched there only
        AtomicBoolean dispatchedOnLoop = new AtomicBoolean();
        AtomicBoolean dispatchedAtAll = new AtomicBoolean();
        when(proxy.dispatch(any())).thenAnswer(invocation -> {
            dispatchedOnLoop.set(pluginContext.inThread());
            dispatchedAtAll.set(true);
            return Future.succeededFuture();
        });

        Future<Response> answer = host.call(new Call(HttpMethod.GET, "/v1/user/info", MultiMap.caseInsensitiveMultiMap(), null));
        assertThrows(ExecutionException.class, () -> await(host.call(new Call(null, "/v1/user/info", MultiMap.caseInsensitiveMultiMap(), null))));

        awaitCondition(dispatchedAtAll::get);
        assertTrue(dispatchedOnLoop.get());
        // the answer is the one the pass on the loop gives: closing the attempt cancels it
        host.close();
        assertThrows(ExecutionException.class, () -> await(answer));
    }

    @Test
    void testRerouteFailsTheAnswerOnAnError() {
        // a host of its own, built after the stub: the error fires whether the host reads the key when built or per call
        ProxyContext failingParent = mock(ProxyContext.class);
        when(failingParent.getProxyApiKeyData()).thenThrow(new LinkageError("Core class missing"));
        VertxHostDelegate failingHost = new VertxHostDelegate(proxy, failingParent, pluginContext, pluginContext);

        // this test thread is not the event loop: the call is rerouted to it
        Future<Response> answer = failingHost.call(new Call(HttpMethod.GET, "/v1/user/info", MultiMap.caseInsensitiveMultiMap(), null));

        // the cause pins the path: only the error thrown by the rerouted call may fail the plugin's future
        ExecutionException error = assertThrows(ExecutionException.class, () -> await(answer), "the plugin's call future did not fail");
        assertInstanceOf(LinkageError.class, error.getCause());
        assertEquals("Core class missing", error.getCause().getMessage());
    }

    @Test
    void testRerouteFailsTheAnswerWhenTheLoopIsShutDown() throws Exception {
        // a Vert.x of its own: closing it leaves the class's instance to the other tests
        Vertx closing = Vertx.vertx();
        ContextInternal dead = (ContextInternal) closing.getOrCreateContext();
        closing.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
        VertxHostDelegate deadHost = new VertxHostDelegate(proxy, parent, dead, dead);

        // this test thread is not the event loop: the reroute's runOnContext is rejected, synchronously
        Future<Response> answer = assertDoesNotThrow(
                () -> deadHost.call(new Call(HttpMethod.GET, "/v1/user/info", MultiMap.caseInsensitiveMultiMap(), null)),
                "the rejected reroute threw to the plugin instead of failing its future");

        // read at once, not awaited: the future's listeners would run on the dead loop, but its state is set already
        assertTrue(answer.failed(), "the plugin's call future did not fail");
        assertInstanceOf(RejectedExecutionException.class, answer.cause());
    }

    private Future<Response> call(String uri, ObjectNode body) {
        return call(HttpMethod.POST, uri, body);
    }

    private Future<Response> call(HttpMethod method, String uri, ObjectNode body) {
        return on(pluginContext, () -> host.call(new Call(method, uri, MultiMap.caseInsensitiveMultiMap(), body)));
    }

    private static ObjectNode body() {
        return ProxyUtil.MAPPER.createObjectNode().put("model", "m");
    }

    private static <T> T on(ProxyContext child, Supplier<T> action) {
        // a context of its own: the in-memory response takes writes from any thread, as a pass on a virtual thread makes
        return on(vertx.getOrCreateContext(), action);
    }

    private static <T> T on(io.vertx.core.Context context, Supplier<T> action) {
        CompletableFuture<T> result = new CompletableFuture<>();
        context.runOnContext(ignored -> {
            try {
                result.complete(action.get());
            } catch (Throwable e) {
                result.completeExceptionally(e);
            }
        });
        try {
            return result.get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static <T> T await(Future<T> future) throws Exception {
        return future.toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    private static void awaitConditionQuietly(Supplier<Boolean> condition) {
        try {
            awaitCondition(condition);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void awaitCondition(Supplier<Boolean> condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (!condition.get()) {
            assertTrue(System.currentTimeMillis() < deadline, "condition not met in 5 s");
            Thread.sleep(10);
        }
    }
}
