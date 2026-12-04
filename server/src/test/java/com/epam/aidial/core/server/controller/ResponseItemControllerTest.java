package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.DeploymentInterface;
import com.epam.aidial.core.config.Interceptor;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.Upstream;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.ResponseMetadata;
import com.epam.aidial.core.server.proxy.ProxyClient;
import com.epam.aidial.core.server.proxy.ProxyResponse;
import com.epam.aidial.core.server.security.ApiKeyStore;
import com.epam.aidial.core.server.service.ResponsesApiClient;
import com.epam.aidial.core.server.upstream.UpstreamRoute;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResponseIdUtil;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientOptions;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.http.RequestOptions;
import io.vertx.core.http.impl.headers.HeadersMultiMap;
import io.vertx.core.json.JsonObject;
import io.vertx.junit5.VertxExtension;
import io.vertx.junit5.VertxTestContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Answers;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static com.epam.aidial.core.server.controller.ResponseItemController.Operation.CANCEL;
import static com.epam.aidial.core.server.controller.ResponseItemController.Operation.DELETE;
import static com.epam.aidial.core.server.controller.ResponseItemController.Operation.GET;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith({MockitoExtension.class, VertxExtension.class})
public class ResponseItemControllerTest {

    private static final String PER_REQUEST_KEY = "generated-per-request-key";

    @Mock(answer = Answers.RETURNS_DEEP_STUBS)
    private Proxy proxy;

    @Mock
    private ProxyContext context;

    @Mock
    private HttpServerResponse response;

    @Mock
    private HttpServerRequest serverRequest;

    private final Map<String, String> ids = new HashMap<>();

    @BeforeEach
    void stubConfig() {
        // the controller resolves translator references against the request's config on every routing step
        lenient().when(context.getConfig()).thenReturn(new Config());
        lenient().when(proxy.getProxyClient()).thenAnswer(invocation -> new ProxyClient(proxy.getClient(), null, null));
    }

    @BeforeEach
    void stubContextState() {
        // the controller keeps deployment, upstream route and proxy key data on the context between steps
        lenient().doCallRealMethod().when(context).setDeployment(any());
        lenient().doCallRealMethod().when(context).getDeployment();
        lenient().doCallRealMethod().when(context).setUpstreamRoute(any());
        lenient().doCallRealMethod().when(context).getUpstreamRoute();
        lenient().doCallRealMethod().when(context).setProxyApiKeyData(any());
        lenient().doCallRealMethod().when(context).getProxyApiKeyData();
    }

    @BeforeEach
    void stubApiKeyStore() {
        ApiKeyStore apiKeyStore = proxy.getApiKeyStore();
        lenient().doAnswer(invocation -> {
            ApiKeyData data = invocation.getArgument(0);
            data.setPerRequestKey(PER_REQUEST_KEY);
            return null;
        }).when(apiKeyStore).assignPerRequestApiKey(any(ApiKeyData.class));
        lenient().when(apiKeyStore.invalidatePerRequestApiKey(any(ApiKeyData.class)))
                .thenReturn(Future.succeededFuture(true));
    }

    private void verifyPerRequestKeyUsed(String expectedUrl, HttpMethod expectedMethod) {
        ArgumentCaptor<ApiKeyData> assigned = ArgumentCaptor.captor();
        verify(proxy.getApiKeyStore()).assignPerRequestApiKey(assigned.capture());
        assertEquals(PER_REQUEST_KEY, assigned.getValue().getPerRequestKey());
        verify(context).setProxyApiKeyData(assigned.getValue());
        verify(proxy.getResponsesApiClient()).send(eq(expectedUrl), eq(expectedMethod), eq("test-deployment"), any(Upstream.class), eq(PER_REQUEST_KEY), any());
        verify(proxy.getApiKeyStore(), timeout(1000)).invalidatePerRequestApiKey(assigned.getValue());
    }

    // an id without an upstream has a random part, so one test gets the same id for the same parts
    private String id(String upstreamId, String originId, String deployment) {
        return ids.computeIfAbsent(upstreamId + "|" + originId + "|" + deployment,
                ignored -> ResponseIdUtil.wrapResponseId(upstreamId, originId, deployment));
    }

    private ResponseItemController controller(String dialId, ResponseItemController.Operation op) {
        return new ResponseItemController(proxy, context, dialId, op);
    }

    private static Stream<Arguments> rejectedItemOperations() {
        return Arrays.stream(ResponseItemController.Operation.values())
                .flatMap(operation -> Stream.of(Arguments.of(operation, false), Arguments.of(operation, true)));
    }

    private void stubCallerKey(boolean interceptor) {
        ApiKeyData key = new ApiKeyData();
        if (interceptor) {
            key.setPerRequestKey("interceptor-key");
            key.setInterceptors(List.of("guard", "next"));
            key.setInterceptorIndex(0);
            key.setInitialDeployment("test-deployment");
            assertTrue(key.isInterceptor());
        }
        lenient().when(context.getApiKeyData()).thenReturn(key);
    }

    private void verifyRejectedBeforeDispatch() {
        verifyNoInteractions(proxy.getDeploymentService(), proxy.getResponsesApiClient(), proxy.getClient());
        verify(proxy.getApiKeyStore(), never()).assignPerRequestApiKey(any(ApiKeyData.class));
        verify(context, never()).getApiKeyData();
        verify(proxy.getResponseMetadataService(), never()).deleteMetadata(anyString());
    }

    @ParameterizedTest
    @MethodSource("rejectedItemOperations")
    public void testAccessDenied(ResponseItemController.Operation operation, boolean interceptor,
                                 Vertx vertx, VertxTestContext testContext) throws Throwable {
        stubCallerKey(interceptor);
        ResponseMetadata mapping = ResponseMetadata.builder()
.deploymentName("test-deployment")
                .initiatorBucket("Users/other-user/")
                .build();

        when(proxy.getResponseMetadataService().getMetadata(anyString())).thenReturn(mapping);
        when(proxy.getTaskExecutor()).thenReturn(taskExecutor(vertx));
        when(context.getUserId()).thenReturn("test-user");
        when(context.getResponse()).thenReturn(response);
        when(response.ended()).thenReturn(false);
        when(context.respond(any(Throwable.class), anyString())).thenAnswer(invocation -> complete(testContext));

        controller(id(null, "upstream-id-forbidden", "test-deployment"), operation).handle();

        await(testContext);

        verify(context).respond(
                argThat((Throwable e) -> e instanceof HttpException
                        && ((HttpException) e).getStatus() == HttpStatus.FORBIDDEN
                        && "Access denied".equals(e.getMessage())),
                anyString());
        verifyRejectedBeforeDispatch();
    }

    @ParameterizedTest
    @MethodSource("rejectedItemOperations")
    public void testMetadataNotFound(ResponseItemController.Operation operation, boolean interceptor,
                                     Vertx vertx, VertxTestContext testContext) throws Throwable {
        stubCallerKey(interceptor);
        when(proxy.getResponseMetadataService().getMetadata(anyString())).thenReturn(null);
        when(proxy.getTaskExecutor()).thenReturn(taskExecutor(vertx));
        when(context.getResponse()).thenReturn(response);
        when(response.ended()).thenReturn(false);
        when(context.respond(any(Throwable.class), anyString())).thenAnswer(invocation -> complete(testContext));

        controller(id(null, "upstream-id-unknown", "test-deployment"), operation).handle();

        await(testContext);

        verify(context).respond(
                argThat((Throwable e) -> e instanceof HttpException
                        && ((HttpException) e).getStatus() == HttpStatus.NOT_FOUND
                        && e.getMessage().contains("Response with id '" + id(null, "upstream-id-unknown", "test-deployment") + "' not found.")),
                anyString());
        verifyRejectedBeforeDispatch();
    }

    // responses-api "Id that reaches the deployment": an interceptor's own id has metadata, but names no origin id
    @Test
    public void testInterceptorIdThatReachesTheDeploymentIsNotFound(Vertx vertx, VertxTestContext testContext) throws Throwable {
        Model deployment = new Model();
        deployment.setName("test-deployment");
        deployment.setResponsesEndpoint("http://adapter/responses");
        when(proxy.getResponseMetadataService().getMetadata("icpt_1")).thenReturn(ResponseMetadata.builder()
                .deploymentName("test-deployment")
                .initiatorBucket("Users/test-user/")
                .build());
        when(proxy.getDeploymentService().findCallableDeployment(context, "test-deployment")).thenReturn(deployment);
        when(context.getUserId()).thenReturn("test-user");
        when(context.getConfig()).thenReturn(new Config());
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        doCallRealMethod().when(context).setDeployment(any());
        doCallRealMethod().when(context).getDeployment();
        when(context.getResponse()).thenReturn(response);
        when(response.ended()).thenReturn(false);
        when(context.respond(any(Throwable.class), anyString())).thenAnswer(invocation -> complete(testContext));
        when(proxy.getTaskExecutor()).thenReturn(taskExecutor(vertx));

        controller("icpt_1", GET).handle();

        await(testContext);

        verify(context).respond(argThat((Throwable e) -> e instanceof HttpException
                && ((HttpException) e).getStatus() == HttpStatus.NOT_FOUND), anyString());
        verifyNoInteractions(proxy.getResponsesApiClient(), proxy.getUpstreamRouteProvider());
    }

    @Test
    public void testGetForwardsToUpstream(Vertx vertx, VertxTestContext testContext) throws Throwable {
        ResponseMetadata mapping = ResponseMetadata.builder()
.deploymentName("test-deployment")
                .initiatorBucket("Users/test-user/")
                .build();
        Model deployment = new Model();
        deployment.setName("test-deployment");
        deployment.setResponsesEndpoint("http://adapter/responses");
        Upstream upstream = new Upstream(null, "endpoint", "api-key", null, null, 0, 0, null, null, null, null);
        UpstreamRoute upstreamRoute = mock(UpstreamRoute.class, RETURNS_DEEP_STUBS);
        ProxyResponse proxyResponse = mock(ProxyResponse.class, RETURNS_DEEP_STUBS);
        Buffer responseBody = Buffer.buffer("{\"id\":\"upstream-id-123\",\"status\":\"completed\"}");

        when(proxy.getResponseMetadataService().getMetadata(anyString())).thenReturn(mapping);
        when(proxy.getDeploymentService().findCallableDeployment(context, "test-deployment")).thenReturn(deployment);
        when(proxy.getUpstreamRouteProvider().get(eq(deployment), isNull(), any(), isNull())).thenReturn(upstreamRoute);
        when(upstreamRoute.next()).thenReturn(upstream);
        when(proxy.getResponsesApiClient().send(anyString(), any(HttpMethod.class), any(), any(Upstream.class), any(), any()))
                .thenReturn(Future.succeededFuture(proxyResponse));
        when(proxyResponse.statusCode()).thenReturn(200);
        when(proxyResponse.body()).thenReturn(Future.succeededFuture(responseBody));
        when(proxyResponse.getHeader(HttpHeaders.CONTENT_TYPE)).thenReturn("application/json");
        when(context.getResponse()).thenReturn(response);
        when(context.getRequest()).thenReturn(serverRequest);
        when(context.getUserId()).thenReturn("test-user");
        when(serverRequest.headers()).thenReturn(new HeadersMultiMap());
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        when(response.setStatusCode(200)).thenReturn(response);
        when(response.putHeader(any(CharSequence.class), anyString())).thenReturn(response);
        when(response.end(any(Buffer.class))).thenAnswer(invocation -> complete(testContext));
        when(proxy.getTaskExecutor()).thenReturn(taskExecutor(vertx));

        controller(id(null, "upstream-id-123", "test-deployment"), GET).handle();

        await(testContext);

        ArgumentCaptor<String> urlCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<HttpMethod> methodCaptor = ArgumentCaptor.forClass(HttpMethod.class);
        verify(proxy.getResponsesApiClient()).send(urlCaptor.capture(), methodCaptor.capture(), any(), any(Upstream.class), any(), any());
        assertEquals("http://adapter/responses/upstream-id-123", urlCaptor.getValue());
        assertEquals(HttpMethod.GET, methodCaptor.getValue());
        verifyPerRequestKeyUsed("http://adapter/responses/upstream-id-123", HttpMethod.GET);

        ArgumentCaptor<Buffer> bodyCaptor = ArgumentCaptor.forClass(Buffer.class);
        verify(response).end(bodyCaptor.capture());
        JsonNode sentJson = ProxyUtil.MAPPER.readTree(bodyCaptor.getValue().getBytes());
        assertEquals(id(null, "upstream-id-123", "test-deployment"), sentJson.path("id").asText());

        verifyClientResponse("application/json");

        verify(proxy.getResponseMetadataService(), never()).deleteMetadata(anyString());
    }

    @Test
    public void testGetAllowedWhileBackgroundJobActive(Vertx vertx, VertxTestContext testContext) throws Throwable {
        ResponseMetadata mapping = ResponseMetadata.builder()
.deploymentName("test-deployment")
                .initiatorBucket("Users/test-user/")
                .build();
        Model deployment = new Model();
        deployment.setName("test-deployment");
        deployment.setResponsesEndpoint("http://adapter/responses");
        Upstream upstream = new Upstream(null, "endpoint", "api-key", null, null, 0, 0, null, null, null, null);
        UpstreamRoute upstreamRoute = mock(UpstreamRoute.class, RETURNS_DEEP_STUBS);
        ProxyResponse proxyResponse = mock(ProxyResponse.class, RETURNS_DEEP_STUBS);

        when(proxy.getResponseMetadataService().getMetadata(anyString())).thenReturn(mapping);
        when(proxy.getDeploymentService().findCallableDeployment(context, "test-deployment")).thenReturn(deployment);
        when(proxy.getUpstreamRouteProvider().get(eq(deployment), isNull(), any(), isNull())).thenReturn(upstreamRoute);
        when(upstreamRoute.next()).thenReturn(upstream);
        when(proxy.getResponsesApiClient().send(anyString(), any(HttpMethod.class), any(), any(Upstream.class), any(), any()))
                .thenReturn(Future.succeededFuture(proxyResponse));
        when(proxyResponse.statusCode()).thenReturn(200);
        when(proxyResponse.body()).thenReturn(Future.succeededFuture(Buffer.buffer("{\"id\":\"upstream-id-123\",\"status\":\"in_progress\"}")));
        when(proxyResponse.getHeader(HttpHeaders.CONTENT_TYPE)).thenReturn("application/json");
        when(context.getResponse()).thenReturn(response);
        when(context.getRequest()).thenReturn(serverRequest);
        when(context.getUserId()).thenReturn("test-user");
        when(serverRequest.headers()).thenReturn(new HeadersMultiMap());
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        when(response.setStatusCode(200)).thenReturn(response);
        when(response.putHeader(any(CharSequence.class), anyString())).thenReturn(response);
        when(response.end(any(Buffer.class))).thenAnswer(invocation -> complete(testContext));
        when(proxy.getTaskExecutor()).thenReturn(taskExecutor(vertx));

        controller(id(null, "upstream-id-123", "test-deployment"), GET).handle();

        await(testContext);

        verify(proxy.getResponsesApiClient()).send(eq("http://adapter/responses/upstream-id-123"), eq(HttpMethod.GET), any(), any(Upstream.class), any(), any());
        verify(proxy.getBackgroundJobService(), never()).isJobActive(anyString());
        verify(context, never()).respond(any(Throwable.class), anyString());
    }

    @Test
    public void testGetForwardsToUpstreamWithInterfaces(Vertx vertx, VertxTestContext testContext) throws Throwable {
        ResponseMetadata mapping = ResponseMetadata.builder()
.deploymentName("test-deployment")
                .initiatorBucket("Users/test-user/")
                .build();
        Model deployment = new Model();
        deployment.setName("test-deployment");
        deployment.setInterfaces(Map.of(
                InterfaceType.OPENAI_RESPONSES.getValue(), new DeploymentInterface("http://adapter")));
        Upstream upstream = new Upstream(null, "endpoint", "api-key", null, null, 0, 0, null, null, null, null);
        UpstreamRoute upstreamRoute = mock(UpstreamRoute.class, RETURNS_DEEP_STUBS);
        ProxyResponse proxyResponse = mock(ProxyResponse.class, RETURNS_DEEP_STUBS);
        Buffer responseBody = Buffer.buffer("{\"id\":\"upstream-id-123\",\"status\":\"completed\"}");

        when(proxy.getResponseMetadataService().getMetadata(anyString())).thenReturn(mapping);
        when(proxy.getDeploymentService().findCallableDeployment(context, "test-deployment")).thenReturn(deployment);
        when(proxy.getUpstreamRouteProvider().get(eq(deployment), isNull(), any(), isNull())).thenReturn(upstreamRoute);
        when(upstreamRoute.next()).thenReturn(upstream);
        when(proxy.getResponsesApiClient().send(anyString(), any(HttpMethod.class), any(), any(Upstream.class), any(), any()))
                .thenReturn(Future.succeededFuture(proxyResponse));
        when(proxyResponse.statusCode()).thenReturn(200);
        when(proxyResponse.body()).thenReturn(Future.succeededFuture(responseBody));
        when(proxyResponse.getHeader(HttpHeaders.CONTENT_TYPE)).thenReturn("application/json");
        when(context.getResponse()).thenReturn(response);
        when(context.getRequest()).thenReturn(serverRequest);
        when(context.getUserId()).thenReturn("test-user");
        when(serverRequest.headers()).thenReturn(new HeadersMultiMap());
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        when(response.setStatusCode(200)).thenReturn(response);
        when(response.putHeader(any(CharSequence.class), anyString())).thenReturn(response);
        when(response.end(any(Buffer.class))).thenAnswer(invocation -> complete(testContext));
        when(proxy.getTaskExecutor()).thenReturn(taskExecutor(vertx));

        controller(id(null, "upstream-id-123", "test-deployment"), GET).handle();

        await(testContext);

        ArgumentCaptor<String> urlCaptor = ArgumentCaptor.captor();
        ArgumentCaptor<HttpMethod> methodCaptor = ArgumentCaptor.captor();
        verify(proxy.getResponsesApiClient()).send(urlCaptor.capture(), methodCaptor.capture(), any(), any(Upstream.class), any(), any());
        assertEquals("http://adapter/openai/v1/responses/upstream-id-123", urlCaptor.getValue());
        assertEquals(HttpMethod.GET, methodCaptor.getValue());
        verifyPerRequestKeyUsed("http://adapter/openai/v1/responses/upstream-id-123", HttpMethod.GET);
    }

    @Test
    public void testCancelForwardsToUpstream(Vertx vertx, VertxTestContext testContext) throws Throwable {
        ResponseMetadata mapping = ResponseMetadata.builder()
.deploymentName("test-deployment")
                .initiatorBucket("Users/test-user/")
                .build();
        Model deployment = new Model();
        deployment.setName("test-deployment");
        deployment.setResponsesEndpoint("http://adapter/responses");
        Upstream upstream = new Upstream(null, "endpoint", "api-key", null, null, 0, 0, null, null, null, null);
        UpstreamRoute upstreamRoute = mock(UpstreamRoute.class, RETURNS_DEEP_STUBS);
        ProxyResponse proxyResponse = mock(ProxyResponse.class, RETURNS_DEEP_STUBS);
        Buffer responseBody = Buffer.buffer("{\"id\":\"upstream-id-123\",\"status\":\"cancelled\"}");

        when(proxy.getResponseMetadataService().getMetadata(anyString())).thenReturn(mapping);
        when(proxy.getDeploymentService().findCallableDeployment(context, "test-deployment")).thenReturn(deployment);
        when(proxy.getUpstreamRouteProvider().get(eq(deployment), isNull(), any(), isNull())).thenReturn(upstreamRoute);
        when(upstreamRoute.next()).thenReturn(upstream);
        when(proxy.getResponsesApiClient().send(anyString(), any(HttpMethod.class), any(), any(Upstream.class), any(), any()))
                .thenReturn(Future.succeededFuture(proxyResponse));
        when(proxyResponse.statusCode()).thenReturn(200);
        when(proxyResponse.body()).thenReturn(Future.succeededFuture(responseBody));
        when(proxyResponse.getHeader(HttpHeaders.CONTENT_TYPE)).thenReturn("application/json");
        when(context.getResponse()).thenReturn(response);
        when(context.getRequest()).thenReturn(serverRequest);
        when(context.getUserId()).thenReturn("test-user");
        when(serverRequest.headers()).thenReturn(new HeadersMultiMap());
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        when(response.setStatusCode(200)).thenReturn(response);
        when(response.putHeader(any(CharSequence.class), anyString())).thenReturn(response);
        when(response.end(any(Buffer.class))).thenAnswer(invocation -> complete(testContext));
        when(proxy.getTaskExecutor()).thenReturn(taskExecutor(vertx));

        controller(id(null, "upstream-id-123", "test-deployment"), CANCEL).handle();

        await(testContext);

        ArgumentCaptor<String> urlCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<HttpMethod> methodCaptor = ArgumentCaptor.forClass(HttpMethod.class);
        verify(proxy.getResponsesApiClient()).send(urlCaptor.capture(), methodCaptor.capture(), any(), any(Upstream.class), any(), any());
        assertEquals("http://adapter/responses/upstream-id-123/cancel", urlCaptor.getValue());
        assertEquals(HttpMethod.POST, methodCaptor.getValue());
        verifyPerRequestKeyUsed("http://adapter/responses/upstream-id-123/cancel", HttpMethod.POST);

        verifyClientResponse("application/json");
        assertEquals(id(null, "upstream-id-123", "test-deployment"), sentJson().path("id").asText());
    }

    @Test
    public void testDeleteDeletesMappingOn200(Vertx vertx, VertxTestContext testContext) throws Throwable {
        ResponseMetadata mapping = ResponseMetadata.builder()
.deploymentName("test-deployment")
                .initiatorBucket("Users/test-user/")
                .build();
        Model deployment = new Model();
        deployment.setName("test-deployment");
        deployment.setResponsesEndpoint("http://adapter/responses");
        Upstream upstream = new Upstream(null, "endpoint", "api-key", null, null, 0, 0, null, null, null, null);
        UpstreamRoute upstreamRoute = mock(UpstreamRoute.class, RETURNS_DEEP_STUBS);
        ProxyResponse proxyResponse = mock(ProxyResponse.class, RETURNS_DEEP_STUBS);

        when(proxy.getResponseMetadataService().getMetadata(anyString())).thenReturn(mapping);
        when(proxy.getBackgroundJobService().isJobActive(anyString())).thenReturn(false);
        when(proxy.getDeploymentService().findCallableDeployment(context, "test-deployment")).thenReturn(deployment);
        when(proxy.getUpstreamRouteProvider().get(eq(deployment), isNull(), any(), isNull())).thenReturn(upstreamRoute);
        when(upstreamRoute.next()).thenReturn(upstream);
        when(proxy.getResponsesApiClient().send(anyString(), any(HttpMethod.class), any(), any(Upstream.class), any(), any()))
                .thenReturn(Future.succeededFuture(proxyResponse));
        when(proxyResponse.statusCode()).thenReturn(200);
        when(proxyResponse.body()).thenReturn(Future.succeededFuture(Buffer.buffer("")));
        when(proxyResponse.getHeader(HttpHeaders.CONTENT_TYPE)).thenReturn(null);
        when(context.getResponse()).thenReturn(response);
        when(context.getRequest()).thenReturn(serverRequest);
        when(context.getUserId()).thenReturn("test-user");
        when(serverRequest.headers()).thenReturn(new HeadersMultiMap());
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        when(response.setStatusCode(200)).thenReturn(response);
        when(response.putHeader(any(CharSequence.class), anyString())).thenReturn(response);
        when(response.end(any(Buffer.class))).thenAnswer(invocation -> complete(testContext));
        when(proxy.getTaskExecutor()).thenReturn(taskExecutor(vertx));

        controller(id(null, "upstream-id-del", "test-deployment"), DELETE).handle();

        await(testContext);

        verify(proxy.getResponseMetadataService()).deleteMetadata(id(null, "upstream-id-del", "test-deployment"));
        verifyPerRequestKeyUsed("http://adapter/responses/upstream-id-del", HttpMethod.DELETE);
        verifyClientResponse(null);
        assertEquals(0, sentBody().length());
    }

    @Test
    public void testDeleteKeepsMappingOnNon200(Vertx vertx, VertxTestContext testContext) throws Throwable {
        ResponseMetadata mapping = ResponseMetadata.builder()
.deploymentName("test-deployment")
                .initiatorBucket("Users/test-user/")
                .build();
        Model deployment = new Model();
        deployment.setName("test-deployment");
        deployment.setResponsesEndpoint("http://adapter/responses");
        Upstream upstream = new Upstream(null, "endpoint", "api-key", null, null, 0, 0, null, null, null, null);
        UpstreamRoute upstreamRoute = mock(UpstreamRoute.class, RETURNS_DEEP_STUBS);
        ProxyResponse proxyResponse = mock(ProxyResponse.class, RETURNS_DEEP_STUBS);

        when(proxy.getResponseMetadataService().getMetadata(anyString())).thenReturn(mapping);
        when(proxy.getBackgroundJobService().isJobActive(anyString())).thenReturn(false);
        when(proxy.getDeploymentService().findCallableDeployment(context, "test-deployment")).thenReturn(deployment);
        when(proxy.getUpstreamRouteProvider().get(eq(deployment), isNull(), any(), isNull())).thenReturn(upstreamRoute);
        when(upstreamRoute.next()).thenReturn(upstream);
        when(proxy.getResponsesApiClient().send(anyString(), any(HttpMethod.class), any(), any(Upstream.class), any(), any()))
                .thenReturn(Future.succeededFuture(proxyResponse));
        when(proxyResponse.statusCode()).thenReturn(400);
        when(proxyResponse.body()).thenReturn(Future.succeededFuture(Buffer.buffer("{\"id\":\"upstream-id-del\"}")));
        when(proxyResponse.getHeader(HttpHeaders.CONTENT_TYPE)).thenReturn("application/json");
        when(context.getResponse()).thenReturn(response);
        when(context.getRequest()).thenReturn(serverRequest);
        when(context.getUserId()).thenReturn("test-user");
        when(serverRequest.headers()).thenReturn(new HeadersMultiMap());
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        when(response.setStatusCode(400)).thenReturn(response);
        when(response.putHeader(any(CharSequence.class), anyString())).thenReturn(response);
        when(response.end(any(Buffer.class))).thenAnswer(invocation -> complete(testContext));
        when(proxy.getTaskExecutor()).thenReturn(taskExecutor(vertx));

        controller(id(null, "upstream-id-del", "test-deployment"), DELETE).handle();

        await(testContext);

        verify(proxy.getResponseMetadataService(), never()).deleteMetadata(anyString());
        verifyClientResponse("application/json");
        assertEquals("upstream-id-del", sentJson().path("id").asText());
    }

    @Test
    public void testDeleteBlockedByActiveBackgroundJob(Vertx vertx, VertxTestContext testContext) throws Throwable {
        ResponseMetadata mapping = ResponseMetadata.builder()
.deploymentName("test-deployment")
                .initiatorBucket("Users/test-user/")
                .build();

        Model deployment = new Model();
        deployment.setName("test-deployment");
        deployment.setResponsesEndpoint("http://adapter/responses");

        when(proxy.getResponseMetadataService().getMetadata(anyString())).thenReturn(mapping);
        when(proxy.getDeploymentService().findCallableDeployment(context, "test-deployment")).thenReturn(deployment);
        when(proxy.getBackgroundJobService().isJobActive(anyString())).thenReturn(true);
        when(proxy.getTaskExecutor()).thenReturn(taskExecutor(vertx));
        when(context.getUserId()).thenReturn("test-user");
        when(context.getResponse()).thenReturn(response);
        when(response.ended()).thenReturn(false);
        when(context.respond(any(Throwable.class), anyString())).thenAnswer(invocation -> complete(testContext));

        controller(id(null, "upstream-id-del", "test-deployment"), DELETE).handle();

        await(testContext);

        verify(context).respond(
                argThat((Throwable e) -> e instanceof HttpException
                        && ((HttpException) e).getStatus() == HttpStatus.CONFLICT
                        && "Cannot delete response while background job is in progress".equals(e.getMessage())),
                anyString());
        verify(proxy.getResponseMetadataService(), never()).deleteMetadata(anyString());
    }

    @Test
    public void testNoResponsesEndpoint(Vertx vertx, VertxTestContext testContext) throws Throwable {
        ResponseMetadata mapping = ResponseMetadata.builder()
.deploymentName("no-responses-deployment")
                .initiatorBucket("Users/test-user/")
                .build();
        Model deployment = new Model();
        deployment.setName("no-responses-deployment");

        when(proxy.getResponseMetadataService().getMetadata(anyString())).thenReturn(mapping);
        when(proxy.getDeploymentService().findCallableDeployment(context, "no-responses-deployment")).thenReturn(deployment);
        when(proxy.getTaskExecutor()).thenReturn(taskExecutor(vertx));
        when(context.getUserId()).thenReturn("test-user");
        when(context.getResponse()).thenReturn(response);
        when(response.ended()).thenReturn(false);
        when(context.respond(any(Throwable.class), anyString())).thenAnswer(invocation -> complete(testContext));

        controller(id(null, "upstream-id", "no-responses-deployment"), GET).handle();

        await(testContext);

        verify(context).respond(
                argThat((Throwable e) -> e instanceof HttpException
                        && ((HttpException) e).getStatus() == HttpStatus.SERVICE_UNAVAILABLE
                        && "Deployment for response_id does not support Responses API".equals(e.getMessage())),
                anyString());
        verify(proxy.getApiKeyStore(), never()).assignPerRequestApiKey(any(ApiKeyData.class));
    }

    @Test
    public void testUpstreamNotFound(Vertx vertx, VertxTestContext testContext) throws Throwable {
        ResponseMetadata mapping = ResponseMetadata.builder()
.deploymentName("test-deployment")
                .initiatorBucket("Users/test-user/")
                .build();
        Model deployment = new Model();
        deployment.setName("test-deployment");
        deployment.setResponsesEndpoint("http://adapter/responses");
        deployment.setUpstreams(List.of(configuredUpstream("up-a")));

        when(proxy.getResponseMetadataService().getMetadata(anyString())).thenReturn(mapping);
        when(proxy.getDeploymentService().findCallableDeployment(context, "test-deployment")).thenReturn(deployment);
        when(proxy.getUpstreamRouteProvider().get(eq(deployment), isNull(), any(), eq("missing-upstream-key")))
                .thenThrow(new HttpException(HttpStatus.BAD_REQUEST, "Unknown upstream id missing-upstream-key"));
        when(proxy.getTaskExecutor()).thenReturn(taskExecutor(vertx));
        when(context.getUserId()).thenReturn("test-user");
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        when(context.getResponse()).thenReturn(response);
        when(response.ended()).thenReturn(false);
        when(context.respond(any(Throwable.class), anyString())).thenAnswer(invocation -> complete(testContext));

        controller(id("missing-upstream-key", "upstream-id", "test-deployment"), GET).handle();

        await(testContext);

        verify(context).respond(
                argThat((Throwable e) -> e instanceof HttpException
                        && ((HttpException) e).getStatus() == HttpStatus.BAD_REQUEST
                        && "Unknown upstream id missing-upstream-key".equals(e.getMessage())),
                anyString());
    }

    @Test
    public void testIdUpstreamIgnoredWithoutConfiguredUpstreams(Vertx vertx, VertxTestContext testContext) throws Throwable {
        ResponseMetadata mapping = ResponseMetadata.builder()
                .deploymentName("test-deployment")
                .initiatorBucket("Users/test-user/")
                .build();
        // the id names an upstream, but the deployment has no configured upstreams (any more): nothing is pinned
        Model deployment = new Model();
        deployment.setName("test-deployment");
        deployment.setResponsesEndpoint("http://adapter/responses");

        when(proxy.getResponseMetadataService().getMetadata(anyString())).thenReturn(mapping);
        when(proxy.getDeploymentService().findCallableDeployment(context, "test-deployment")).thenReturn(deployment);
        when(proxy.getUpstreamRouteProvider().get(eq(deployment), isNull(), any(), isNull()))
                .thenThrow(new HttpException(HttpStatus.BAD_GATEWAY, "balanced"));
        when(proxy.getTaskExecutor()).thenReturn(taskExecutor(vertx));
        when(context.getUserId()).thenReturn("test-user");
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        when(context.getResponse()).thenReturn(response);
        when(response.ended()).thenReturn(false);
        when(context.respond(any(Throwable.class), anyString())).thenAnswer(invocation -> complete(testContext));

        controller(id("up-old", "upstream-id", "test-deployment"), GET).handle();

        await(testContext);

        verify(proxy.getUpstreamRouteProvider()).get(eq(deployment), isNull(), any(), isNull());
        verify(context).respond(argThat((Throwable e) -> "balanced".equals(e.getMessage())), anyString());
    }

    private static Upstream configuredUpstream(String id) {
        Upstream upstream = new Upstream();
        upstream.setId(id);
        upstream.setEndpoint("http://" + id);
        upstream.setKey("key");
        return upstream;
    }

    @Test
    public void testEmptyBodySkipsRewrite(Vertx vertx, VertxTestContext testContext) throws Throwable {
        ResponseMetadata mapping = ResponseMetadata.builder()
.deploymentName("test-deployment")
                .initiatorBucket("Users/test-user/")
                .build();
        Model deployment = new Model();
        deployment.setName("test-deployment");
        deployment.setResponsesEndpoint("http://adapter/responses");
        Upstream upstream = new Upstream(null, "endpoint", "api-key", null, null, 0, 0, null, null, null, null);
        UpstreamRoute upstreamRoute = mock(UpstreamRoute.class, RETURNS_DEEP_STUBS);
        ProxyResponse proxyResponse = mock(ProxyResponse.class, RETURNS_DEEP_STUBS);

        when(proxy.getResponseMetadataService().getMetadata(anyString())).thenReturn(mapping);
        when(proxy.getDeploymentService().findCallableDeployment(context, "test-deployment")).thenReturn(deployment);
        when(proxy.getUpstreamRouteProvider().get(eq(deployment), isNull(), any(), isNull())).thenReturn(upstreamRoute);
        when(upstreamRoute.next()).thenReturn(upstream);
        when(proxy.getResponsesApiClient().send(anyString(), any(HttpMethod.class), any(), any(Upstream.class), any(), any()))
                .thenReturn(Future.succeededFuture(proxyResponse));
        when(proxyResponse.statusCode()).thenReturn(200);
        when(proxyResponse.body()).thenReturn(Future.succeededFuture(Buffer.buffer("")));
        when(proxyResponse.getHeader(HttpHeaders.CONTENT_TYPE)).thenReturn(null);
        when(context.getResponse()).thenReturn(response);
        when(context.getRequest()).thenReturn(serverRequest);
        when(context.getUserId()).thenReturn("test-user");
        when(serverRequest.headers()).thenReturn(new HeadersMultiMap());
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        when(response.setStatusCode(200)).thenReturn(response);
        when(response.putHeader(any(CharSequence.class), anyString())).thenReturn(response);
        when(response.end(any(Buffer.class))).thenAnswer(invocation -> complete(testContext));
        when(proxy.getTaskExecutor()).thenReturn(taskExecutor(vertx));

        controller(id(null, "upstream-id-empty", "test-deployment"), GET).handle();

        await(testContext);

        ArgumentCaptor<Buffer> bodyCaptor = ArgumentCaptor.forClass(Buffer.class);
        verify(response).end(bodyCaptor.capture());
        assertEquals(0, bodyCaptor.getValue().length());
        verifyClientResponse(null);
        verify(proxy.getResponseMetadataService(), never()).deleteMetadata(anyString());
    }

    @Test
    public void testGetStreamingForwardsSseWithRewrittenId(Vertx vertx, VertxTestContext testContext) throws Throwable {
        ResponseMetadata mapping = ResponseMetadata.builder()
.deploymentName("test-deployment")
                .initiatorBucket("Users/test-user/")
                .build();
        Model deployment = new Model();
        deployment.setName("test-deployment");
        deployment.setResponsesEndpoint("http://adapter/responses");
        Upstream upstream = new Upstream(null, "endpoint", "api-key", null, null, 0, 0, null, null, null, null);
        UpstreamRoute upstreamRoute = mock(UpstreamRoute.class, RETURNS_DEEP_STUBS);
        ProxyResponse proxyResponse = mock(ProxyResponse.class, RETURNS_DEEP_STUBS);

        String upstreamId = "upstream-id-stream";
        String sseContent = "event: response.created\n"
                + "data: {\"response\":{\"id\":\"" + upstreamId + "\"}}\n\n"
                + "event: response.completed\n"
                + "data: {\"response\":{\"id\":\"" + upstreamId + "\"}}\n\n";

        AtomicReference<Handler<Buffer>> chunkHandlerRef = new AtomicReference<>();
        AtomicReference<Handler<Void>> endHandlerRef = new AtomicReference<>();
        List<Buffer> writtenChunks = new ArrayList<>();
        AtomicReference<Buffer> endChunkRef = new AtomicReference<>();

        when(proxy.getResponseMetadataService().getMetadata(anyString())).thenReturn(mapping);
        when(proxy.getDeploymentService().findCallableDeployment(context, "test-deployment")).thenReturn(deployment);
        when(proxy.getUpstreamRouteProvider().get(eq(deployment), isNull(), any(), isNull())).thenReturn(upstreamRoute);
        when(upstreamRoute.next()).thenReturn(upstream);
        when(proxy.getResponsesApiClient().send(anyString(), any(HttpMethod.class), any(), any(Upstream.class), any(), any()))
                .thenReturn(Future.succeededFuture(proxyResponse));
        when(context.getRequest()).thenReturn(serverRequest);
        when(serverRequest.query()).thenReturn("stream=true");
        when(serverRequest.headers()).thenReturn(new HeadersMultiMap());
        when(proxyResponse.statusCode()).thenReturn(200);
        when(proxyResponse.getHeader(HttpHeaders.CONTENT_TYPE)).thenReturn("text/event-stream");
        when(proxyResponse.headers()).thenReturn(new HeadersMultiMap());
        when(proxyResponse.pause()).thenReturn(proxyResponse);
        when(proxyResponse.exceptionHandler(any())).thenReturn(proxyResponse);
        when(proxyResponse.handler(any())).thenAnswer(inv -> {
            chunkHandlerRef.set(inv.getArgument(0));
            return proxyResponse;
        });
        when(proxyResponse.endHandler(any())).thenAnswer(inv -> {
            endHandlerRef.set(inv.getArgument(0));
            return proxyResponse;
        });
        when(proxyResponse.fetch(anyLong())).thenAnswer(inv -> {
            chunkHandlerRef.get().handle(Buffer.buffer(sseContent));
            endHandlerRef.get().handle(null);
            return proxyResponse;
        });

        when(context.getResponse()).thenReturn(response);
        when(context.getUserId()).thenReturn("test-user");
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        when(response.setChunked(anyBoolean())).thenReturn(response);
        when(response.setStatusCode(anyInt())).thenReturn(response);
        when(response.putHeader(anyString(), anyString())).thenReturn(response);
        when(response.headers()).thenReturn(new HeadersMultiMap());
        doAnswer(inv -> {
            writtenChunks.add(inv.getArgument(0));
            return response;
        }).when(response).write(any(Buffer.class), any());
        doAnswer(inv -> {
            endChunkRef.set(inv.getArgument(0));
            testContext.completeNow();
            return Future.succeededFuture();
        }).when(response).end(any(Buffer.class));
        when(proxy.getTaskExecutor()).thenReturn(taskExecutor(vertx));

        controller(id(null, "upstream-id-stream", "test-deployment"), GET).handle();

        await(testContext);

        ArgumentCaptor<String> urlCaptor = ArgumentCaptor.forClass(String.class);
        verify(proxy.getResponsesApiClient()).send(urlCaptor.capture(), any(HttpMethod.class), any(), any(Upstream.class), any(), any());
        assertEquals("http://adapter/responses/upstream-id-stream?stream=true", urlCaptor.getValue());

        // First event (response.created) forwarded as a regular chunk with rewritten id
        assertEquals(1, writtenChunks.size());
        String firstEvent = writtenChunks.get(0).toString();
        assertTrue(firstEvent.contains(id(null, "upstream-id-stream", "test-deployment")));
        assertFalse(firstEvent.contains(upstreamId));

        // Last event (response.completed) sent via end() with rewritten id
        assertNotNull(endChunkRef.get());
        String lastEvent = endChunkRef.get().toString();
        assertTrue(lastEvent.contains(id(null, "upstream-id-stream", "test-deployment")));
        assertFalse(lastEvent.contains(upstreamId));
    }

    @Test
    public void testInterceptorReentryDispatchesToNextInterceptor(Vertx vertx, VertxTestContext testContext) throws Throwable {
        ResponseMetadata mapping = ResponseMetadata.builder()
.deploymentName("test-deployment")
                .initiatorBucket("Users/test-user/")
                .build();
        Model deployment = new Model();
        deployment.setName("test-deployment");
        deployment.setResponsesEndpoint("http://adapter/responses");

        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("per-request-key");
        apiKeyData.setInterceptors(List.of("interceptor1", "interceptor2"));
        apiKeyData.setInterceptorIndex(0);
        apiKeyData.setInitialDeployment("test-model");
        apiKeyData.setExecutionPath(List.of());

        Interceptor interceptor2 = new Interceptor();
        interceptor2.setResponsesEndpoint("http://interceptor2/responses");

        Config config = new Config();
        config.setInterceptors(Map.of("interceptor1", new Interceptor(), "interceptor2", interceptor2));

        HttpClient httpClient = mock(HttpClient.class, RETURNS_DEEP_STUBS);

        when(proxy.getResponseMetadataService().getMetadata(anyString())).thenReturn(mapping);
        when(proxy.getDeploymentService().findCallableDeployment(context, "test-deployment")).thenReturn(deployment);
        when(proxy.getTaskExecutor()).thenReturn(taskExecutor(vertx));
        when(proxy.getTokenStatsTracker().startSpan(context)).thenReturn(Future.succeededFuture());
        when(proxy.getClient()).thenReturn(httpClient);
        when(proxy.getClientOptions()).thenReturn(new HttpClientOptions());
        when(context.getUserId()).thenReturn("test-user");
        when(context.getApiKeyData()).thenReturn(apiKeyData);
        when(context.getInterceptors()).thenReturn(apiKeyData.getInterceptors());
        when(context.getConfig()).thenReturn(config);
        when(context.getRequest()).thenReturn(serverRequest);
        when(serverRequest.headers()).thenReturn(new HeadersMultiMap());
        when(serverRequest.body()).thenReturn(Future.succeededFuture(Buffer.buffer("")));
        when(serverRequest.method()).thenReturn(HttpMethod.GET);
        doAnswer(invocation -> {
            testContext.completeNow();
            return Future.failedFuture(new RuntimeException("abort"));
        }).when(httpClient).request(any(RequestOptions.class));
        doCallRealMethod().when(context).setDeployment(any());
        doCallRealMethod().when(context).getDeployment();
        // taken before the request starts: a deep stub called while the controller still runs on another thread races
        ResponsesApiClient responsesApiClient = proxy.getResponsesApiClient();

        controller(id(null, "upstream-id-123", "test-deployment"), GET).handle();

        await(testContext);

        verify(serverRequest, times(1)).body();
        verify(context).setProxyApiKeyData(argThat(data -> data.getInterceptorIndex() == 1));
        verify(httpClient).request(argThat(opts ->
                "interceptor2".equals(opts.getHost())
                && ("/responses/" + id(null, "upstream-id-123", "test-deployment")).equals(opts.getURI().toString())));
        verify(proxy.getResponsesApiClient(), never()).send(any(), any(), any(), any(), any(), any());
    }

    @Test
    public void testDeploymentInterceptorForwardsToInterceptor(Vertx vertx, VertxTestContext testContext) throws Throwable {
        ResponseMetadata mapping = ResponseMetadata.builder()
.deploymentName("test-deployment")
                .initiatorBucket("Users/test-user/")
                .build();
        Model deployment = new Model();
        deployment.setName("test-deployment");
        deployment.setResponsesEndpoint("http://adapter/responses");

        Interceptor interceptor1 = new Interceptor();
        interceptor1.setResponsesEndpoint("http://interceptor1/responses");

        Config config = new Config();
        config.setInterceptors(Map.of("interceptor1", interceptor1));

        HttpClient httpClient = mock(HttpClient.class, RETURNS_DEEP_STUBS);

        when(proxy.getResponseMetadataService().getMetadata(anyString())).thenReturn(mapping);
        when(proxy.getDeploymentService().findCallableDeployment(context, "test-deployment")).thenReturn(deployment);
        when(proxy.getDeploymentService().getInterceptors(context, deployment)).thenReturn(List.of("interceptor1"));
        when(proxy.getTaskExecutor()).thenReturn(taskExecutor(vertx));
        when(proxy.getTokenStatsTracker().startSpan(context)).thenReturn(Future.succeededFuture());
        when(proxy.getClient()).thenReturn(httpClient);
        when(proxy.getClientOptions()).thenReturn(new HttpClientOptions());
        when(context.getUserId()).thenReturn("test-user");
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        when(context.hasNextInterceptor()).thenReturn(true);
        when(context.getInterceptors()).thenReturn(List.of("interceptor1"));
        when(context.getConfig()).thenReturn(config);
        when(context.getRequest()).thenReturn(serverRequest);
        when(serverRequest.headers()).thenReturn(new HeadersMultiMap());
        when(serverRequest.body()).thenReturn(Future.succeededFuture(Buffer.buffer("")));
        when(serverRequest.method()).thenReturn(HttpMethod.GET);
        doAnswer(invocation -> {
            testContext.completeNow();
            return Future.failedFuture(new RuntimeException("abort"));
        }).when(httpClient).request(any(RequestOptions.class));
        doCallRealMethod().when(context).setDeployment(any());
        doCallRealMethod().when(context).getDeployment();

        controller(id(null, "upstream-id-123", "test-deployment"), GET).handle();

        await(testContext);

        verify(serverRequest, times(1)).body();
        verify(context).setProxyApiKeyData(argThat(data -> data.getInterceptorIndex() == 0));
        verify(httpClient).request(argThat(opts ->
                "interceptor1".equals(opts.getHost())
                && ("/responses/" + id(null, "upstream-id-123", "test-deployment")).equals(opts.getURI().toString())));
        verify(proxy.getResponsesApiClient(), never()).send(any(), any(), any(), any(), any(), any());
    }

    @Test
    public void testInterceptorReentryFromLastInterceptorForwardsToUpstream(Vertx vertx, VertxTestContext testContext) throws Throwable {
        ResponseMetadata mapping = ResponseMetadata.builder()
.deploymentName("test-deployment")
                .initiatorBucket("Users/test-user/")
                .build();
        Model deployment = new Model();
        deployment.setName("test-deployment");
        deployment.setResponsesEndpoint("http://adapter/responses");
        Upstream upstream = new Upstream(null, "endpoint", "api-key", null, null, 0, 0, null, null, null, null);
        UpstreamRoute upstreamRoute = mock(UpstreamRoute.class, RETURNS_DEEP_STUBS);
        ProxyResponse proxyResponse = mock(ProxyResponse.class, RETURNS_DEEP_STUBS);

        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("per-request-key");
        apiKeyData.setInterceptors(List.of("interceptor1"));
        apiKeyData.setInterceptorIndex(0);
        apiKeyData.setInitialDeployment("test-deployment");
        apiKeyData.setExecutionPath(List.of());

        when(proxy.getResponseMetadataService().getMetadata(anyString())).thenReturn(mapping);
        when(proxy.getDeploymentService().findCallableDeployment(context, "test-deployment")).thenReturn(deployment);
        when(proxy.getUpstreamRouteProvider().get(eq(deployment), isNull(), any(), isNull())).thenReturn(upstreamRoute);
        when(upstreamRoute.next()).thenReturn(upstream);
        when(proxy.getResponsesApiClient().send(anyString(), any(HttpMethod.class), any(), any(Upstream.class), any(), any()))
                .thenReturn(Future.succeededFuture(proxyResponse));
        when(proxyResponse.statusCode()).thenReturn(200);
        when(proxyResponse.body()).thenReturn(Future.succeededFuture(Buffer.buffer("{\"id\":\"upstream-id-123\"}")));
        when(proxyResponse.getHeader(HttpHeaders.CONTENT_TYPE)).thenReturn("application/json");
        when(context.getResponse()).thenReturn(response);
        when(context.getRequest()).thenReturn(serverRequest);
        when(context.getUserId()).thenReturn("test-user");
        when(context.getApiKeyData()).thenReturn(apiKeyData);
        when(serverRequest.headers()).thenReturn(new HeadersMultiMap());
        when(response.setStatusCode(200)).thenReturn(response);
        when(response.putHeader(any(CharSequence.class), anyString())).thenReturn(response);
        when(response.end(any(Buffer.class))).thenAnswer(invocation -> complete(testContext));
        when(proxy.getTaskExecutor()).thenReturn(taskExecutor(vertx));

        controller(id(null, "upstream-id-123", "test-deployment"), GET).handle();

        await(testContext);

        verify(context).setInitialDeployment("test-deployment");
        verify(context).setInterceptors(List.of("interceptor1"));
        verify(proxy.getResponsesApiClient()).send(eq("http://adapter/responses/upstream-id-123"), eq(HttpMethod.GET), any(), any(Upstream.class), any(), any());
        verify(proxy.getTokenStatsTracker(), never()).startSpan(any());
    }

    @Test
    public void testInterceptorReentryDispatchesToNextInterceptorWithoutReadingBody(Vertx vertx, VertxTestContext testContext) throws Throwable {
        ResponseMetadata mapping = ResponseMetadata.builder()
.deploymentName("test-deployment")
                .initiatorBucket("Users/test-user/")
                .build();
        Model deployment = new Model();
        deployment.setName("test-deployment");
        deployment.setResponsesEndpoint("http://adapter/responses");

        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("per-request-key");
        apiKeyData.setInterceptors(List.of("interceptor1", "interceptor2"));
        apiKeyData.setInterceptorIndex(0);
        apiKeyData.setInitialDeployment("test-deployment");

        when(proxy.getResponseMetadataService().getMetadata(anyString())).thenReturn(mapping);
        when(proxy.getDeploymentService().findCallableDeployment(context, "test-deployment")).thenReturn(deployment);
        when(proxy.getTaskExecutor()).thenReturn(taskExecutor(vertx));
        when(context.getUserId()).thenReturn("test-user");
        when(context.getApiKeyData()).thenReturn(apiKeyData);
        when(context.getInterceptors()).thenReturn(apiKeyData.getInterceptors());
        // interceptor2 is not declared in the config, so reaching this response proves it was dispatched to
        when(context.respond(HttpStatus.NOT_FOUND, "Interceptor is not found")).thenAnswer(invocation -> {
            testContext.completeNow();
            return Future.succeededFuture();
        });

        controller(id(null, "upstream-id-123", "test-deployment"), GET).handle();

        await(testContext);

        verify(context).setInterceptors(List.of("interceptor1", "interceptor2"));
        // the body is read by the interceptor controller itself, not on reentry
        verify(serverRequest, never()).body();
        verify(context, never()).setProxyApiKeyData(any());
        verify(proxy.getTokenStatsTracker(), never()).startSpan(any());
    }

    private void verifyClientResponse(String expectedContentType) {
        if (expectedContentType == null) {
            verify(response, never()).putHeader(eq(HttpHeaders.CONTENT_TYPE), anyString());
        } else {
            verify(response).putHeader(HttpHeaders.CONTENT_TYPE, expectedContentType);
        }
        String expectedLength = Integer.toString(sentBody().length());
        verify(response).putHeader(HttpHeaders.CONTENT_LENGTH, expectedLength);
    }

    private Buffer sentBody() {
        ArgumentCaptor<Buffer> bodyCaptor = ArgumentCaptor.captor();
        verify(response).end(bodyCaptor.capture());
        return bodyCaptor.getValue();
    }

    private JsonNode sentJson() throws IOException {
        return ProxyUtil.MAPPER.readTree(sentBody().getBytes());
    }

    private static Future<?> complete(VertxTestContext testContext) {
        testContext.completeNow();
        return Future.succeededFuture();
    }

    private static void await(VertxTestContext testContext) throws Throwable {
        testContext.awaitCompletion(1, TimeUnit.SECONDS);
        if (testContext.failed()) {
            throw testContext.causeOfFailure();
        }
    }

    private static AsyncTaskExecutor taskExecutor(Vertx vertx) {
        return new AsyncTaskExecutor(vertx, new JsonObject(Map.of("useVirtualThreads", false)));
    }
}
