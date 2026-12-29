package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.DeploymentInterface;
import com.epam.aidial.core.config.Features;
import com.epam.aidial.core.config.InterfaceMode;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.Upstream;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.cache.CacheBreakpointContext;
import com.epam.aidial.core.server.limiter.RateLimitResult;
import com.epam.aidial.core.server.limiter.RateLimiter;
import com.epam.aidial.core.server.log.AnalyticsLogContext;
import com.epam.aidial.core.server.log.LogStore;
import com.epam.aidial.core.server.log.StreamAssemblyExecutor;
import com.epam.aidial.core.server.proxy.ProxyClient;
import com.epam.aidial.core.server.proxy.ProxyRequest;
import com.epam.aidial.core.server.proxy.ProxyResponse;
import com.epam.aidial.core.server.security.ApiKeyStore;
import com.epam.aidial.core.server.service.ApplicationSchemaService;
import com.epam.aidial.core.server.token.TokenStatsTracker;
import com.epam.aidial.core.server.token.TokenUsage;
import com.epam.aidial.core.server.tracing.TracingSettings;
import com.epam.aidial.core.server.upstream.UpstreamRoute;
import com.epam.aidial.core.server.upstream.UpstreamRouteProvider;
import com.epam.aidial.core.server.util.JsonUtil;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.server.vertx.stream.BufferingReadStream;
import com.epam.aidial.core.storage.exception.ResourceNotFoundException;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.tracing.BlockingCallTracer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.opentelemetry.api.trace.Span;
import io.vertx.core.Context;
import io.vertx.core.Future;
import io.vertx.core.MultiMap;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientOptions;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.http.HttpVersion;
import io.vertx.core.http.RequestOptions;
import io.vertx.core.http.impl.headers.HeadersMultiMap;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Answers;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static com.epam.aidial.core.server.Proxy.HEADER_API_KEY;
import static com.epam.aidial.core.server.Proxy.HEADER_APPLICATION_ID;
import static com.epam.aidial.core.server.Proxy.HEADER_APPLICATION_PROPERTIES;
import static com.epam.aidial.core.server.Proxy.HEADER_CONTENT_TYPE_APPLICATION_JSON;
import static com.epam.aidial.core.storage.http.HttpStatus.BAD_GATEWAY;
import static com.epam.aidial.core.storage.http.HttpStatus.BAD_REQUEST;
import static com.epam.aidial.core.storage.http.HttpStatus.FORBIDDEN;
import static com.epam.aidial.core.storage.http.HttpStatus.NOT_FOUND;
import static com.epam.aidial.core.storage.http.HttpStatus.UNSUPPORTED_MEDIA_TYPE;
import static io.vertx.core.http.HttpHeaders.AUTHORIZATION;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
public class DeploymentPostControllerTest {

    @Mock
    private ProxyContext context;
    @Mock(answer = Answers.RETURNS_DEEP_STUBS)
    private Proxy proxy;

    @Mock
    private HttpServerRequest request;

    @Mock
    private RateLimiter rateLimiter;

    @Mock
    private LogStore logStore;

    @Mock(answer = Answers.RETURNS_DEEP_STUBS)
    private TokenStatsTracker tokenStatsTracker;

    @Mock
    private AsyncTaskExecutor taskExecutor;

    @Mock
    private StreamAssemblyExecutor streamAssemblyExecutor;

    @Mock
    private ApplicationSchemaService applicationSchemaService;

    @InjectMocks
    private DeploymentPostController controller;

    @BeforeEach
    void stubConfig() {
        // the controller resolves translator references against the request's config on every routing step
        lenient().when(context.getConfig()).thenReturn(new Config());
        // a real context always has the key it was called with; the analytics row reads its root from it
        lenient().when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        lenient().when(proxy.getProxyClient()).thenAnswer(invocation -> new ProxyClient(proxy.getClient(), null, null));
        lenient().when(proxy.getBlockingCallTracer()).thenReturn(BlockingCallTracer.NOOP);
    }

    @SuppressWarnings("checkstyle:LineLength")
    @Test
    public void testAssembleStreamingResponse() {
        String streamingResponse = """
                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"role":"assistant"}}],"usage":null}
                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":"As", "custom_content": {"attachments": [{"index": 1, "url": "url1"}]}}}],"usage":null}
                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":" an", "custom_content": {"attachments": [{"index": 0, "url": "url2"}]}}}],"usage":null}

                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":" AI"}}],"usage":null}

                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":" language"}}],"usage":null}

                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":" model", "custom_content": {"stages": [{"index": 0, "name": "stage1", "status": "completed"}]}}}],"usage":null}

                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":","}}],"usage":null}

                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":" I", "custom_content": {"stages": [{"index": 1, "name": "stage2", "status": "completed"}]}}}],"usage":null}

                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":" don"}}],"usage":null}

                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":"'t"}}],"usage":null}

                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":" have", "custom_content": {"controls": [{"index": 0, "label": "label1"}]}}}],"usage":null}

                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":" emotions"}}],"usage":null}

                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":","}}],"usage":null}

                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":" but", "custom_content": {"controls": [{"index": 1, "label": "label2"}]}}}],"usage":null}

                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":" I", "custom_content": {"state": {"p1": 1}}}}],"usage":null}

                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":"'m"}}],"usage":null}

                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":" functioning"}}],"usage":null}

                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":" perfectly"}}],"usage":null}

                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":" well","custom_content": {"state": {"p2": 1}}}}],"usage":null}

                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":"."}}],"usage":null}

                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":" How"}}],"usage":null}

                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":" can"}}],"usage":null}

                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":" I"}}],"usage":null}

                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":" assist"}}],"usage":null}

                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":" you"}}],"usage":null}

                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":" today"}}],"usage":null}

                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":"?"}}],"usage":null}

                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":"stop","delta":{}}],
                         "usage" \n\t\r : \n\t\r {
                             "junk_string": "junk",
                             "junk_integer" : 1,
                             "junk_float" : 1.0,
                             "junk_null" : null,
                             "junk_true" : true,
                             "junk_false" : false,
                             "completion_tokens": 10,
                             "prompt_tokens": 20,
                             "total_tokens": 30
                           }
                       }
                data:
                       {
                        "id": "1d84aa54-e476-405d-9713-386bdfc85993",
                        "object": "chat.completion.chunk",
                        "created": "1687222196",
                        "statistics": {
                          "usage_per_model": [
                            {
                              "index": 0,
                              "name": "text-embedding-ada-002",
                              "prompt_tokens": 23,
                              "total_tokens": 23
                            },
                            {
                              "index": 1,
                              "name": "gpt-4",
                              "prompt_tokens": 123,
                              "completion_tokens": 17,
                              "total_tokens": 140
                            }
                          ]
                        }
                       }

                data: [DONE]

                """;
        String res = AnalyticsLogContext.assembleStreamingChatCompletionsResponse(Buffer.buffer(streamingResponse));
        assertNotNull(res);
        String expected = """
                {"id":"1d84aa54-e476-405d-9713-386bdfc85993","object":"chat.completion","created":"1687222196","model":"gpt-35-turbo","usage":{"junk_string":"junk","junk_integer":1,"junk_float":1.0,"junk_null":null,"junk_true":true,"junk_false":false,"completion_tokens":10,"prompt_tokens":20,"total_tokens":30},"statistics":{"usage_per_model":[{"name":"text-embedding-ada-002","prompt_tokens":23,"total_tokens":23},{"name":"gpt-4","prompt_tokens":123,"completion_tokens":17,"total_tokens":140}]},"choices":[{"index":0,"finish_reason":"stop","message":{"role":"assistant","content":"As an AI language model, I don't have emotions, but I'm functioning perfectly well. How can I assist you today?","custom_content":{"attachments":[{"url":"url2"},{"url":"url1"}],"stages":[{"name":"stage1","status":"completed"},{"name":"stage2","status":"completed"}],"controls":[{"label":"label1"},{"label":"label2"}],"state":{"p1":1,"p2":1}}}}]}""";
        assertEquals(expected, res);
    }

    @SuppressWarnings("checkstyle:LineLength")
    @Test
    public void testAssembleStreamingResponse2() {
        String streamingResponse = """
                data: {"choices":[{"index":0,"finish_reason":null,"delta":{"role":"assistant"}}],"usage":null,"id":"3c9c699a-d1ef-4ec2-82ff-47a07206fa99","created":1724242846,"object":"chat.completion.chunk"}
                data: {"choices":[{"index":0,"finish_reason":null,"delta":{"custom_content":{"attachments":[{"index":0,"type":"text/markdown","title":"[0] 'Architecture'", "data":"data", "reference_url":"url1"}]}}}],"usage":null,"id":"3c9c699a-d1ef-4ec2-82ff-47a07206fa99","created":1724242846,"object":"chat.completion.chunk"}
                data: {"choices":[{"index":0,"finish_reason":null,"delta":{"custom_content":{"attachments":[{"index":1,"type":"text/markdown","title":"[1] 'User Guide'", "data":"data", "reference_url":"url2"}]}}}],"usage":null,"id":"3c9c699a-d1ef-4ec2-82ff-47a07206fa99","created":1724242846,"object":"chat.completion.chunk"}

                data: {"choices":[{"index":0,"finish_reason":null,"delta":{"custom_content":{"attachments":[{"index":2,"type":"text/markdown","title":"[2] 'Knowledge Base'","data":"data","reference_url":"url3"}]}}}],"usage":null,"id":"3c9c699a-d1ef-4ec2-82ff-47a07206fa99","created":1724242846,"object":"chat.completion.chunk"}

                data: {"choices":[{"index":0,"finish_reason":null,"delta":{"custom_content":{"attachments":[{"index":3,"type":"text/markdown","title":"[3] 'Documentation'","data":"you can pick one of three formats to copy its data: CSV, Markdown or Text.\\n\\n","reference_url":"url4"}]}}}],"usage":null,"id":"3c9c699a-d1ef-4ec2-82ff-47a07206fa99","created":1724242846,"object":"chat.completion.chunk"}

                data: {"choices":[{"index":0,"finish_reason":null,"delta":{"content":"A"}}],"usage":null,"id":"3c9c699a-d1ef-4ec2-82ff-47a07206fa99","created":1724242846,"object":"chat.completion.chunk"}

                data: {"choices":[{"index":0,"finish_reason":null,"delta":{"content":" B"}}],"usage":null,"id":"3c9c699a-d1ef-4ec2-82ff-47a07206fa99","created":1724242846,"object":"chat.completion.chunk"}

                data: {"choices":[{"index":0,"finish_reason":null,"delta":{"content":" C"}}],"usage":null,"id":"3c9c699a-d1ef-4ec2-82ff-47a07206fa99","created":1724242846,"object":"chat.completion.chunk"}
                data: [DONE]
                """;

        String res = AnalyticsLogContext.assembleStreamingChatCompletionsResponse(Buffer.buffer(streamingResponse));
        assertNotNull(res);
        String expected = """
                {"id":"3c9c699a-d1ef-4ec2-82ff-47a07206fa99","object":"chat.completion","created":1724242846,"model":null,"choices":[{"index":0,"finish_reason":null,"message":{"role":"assistant","custom_content":{"attachments":[{"type":"text/markdown","title":"[0] 'Architecture'","data":"data","reference_url":"url1"},{"type":"text/markdown","title":"[1] 'User Guide'","data":"data","reference_url":"url2"},{"type":"text/markdown","title":"[2] 'Knowledge Base'","data":"data","reference_url":"url3"},{"type":"text/markdown","title":"[3] 'Documentation'","data":"you can pick one of three formats to copy its data: CSV, Markdown or Text.\\n\\n","reference_url":"url4"}]},"content":"A B C"}}]}""";
        assertEquals(expected, res);
    }

    @SuppressWarnings("checkstyle:LineLength")
    @Test
    public void testAssembleStreamingResponseWithComments() {
        String streamingResponse = """
                : heartbeat

                data: {"choices":[{"index":0,"finish_reason":null,"delta":{"role":"assistant","content":"A"}}],"id":"chatcmpl-1","created":1724242846,"object":"chat.completion.chunk"}

                : heartbeat

                data: {"choices":[{"index":0,"finish_reason":"stop","delta":{"content":" B"}}],"id":"chatcmpl-1","created":1724242846,"object":"chat.completion.chunk"}

                data: [DONE]

                """;

        String res = AnalyticsLogContext.assembleStreamingChatCompletionsResponse(Buffer.buffer(streamingResponse));
        String withoutComments = AnalyticsLogContext.assembleStreamingChatCompletionsResponse(Buffer.buffer(streamingResponse.replace(": heartbeat\n\n", "")));
        String expected = """
                {"id":"chatcmpl-1","object":"chat.completion","created":1724242846,"model":null,"choices":[{"index":0,"finish_reason":"stop","message":{"role":"assistant","content":"A B"}}]}""";
        assertEquals(expected, withoutComments);
        assertEquals(withoutComments, res);
    }

    @Test
    public void testUnsupportedContentType() {
        when(context.getRequest()).thenReturn(request);
        when(request.getHeader(eq(HttpHeaders.CONTENT_TYPE))).thenReturn("unsupported");
        when(proxy.getTokenStatsTracker()).thenReturn(tokenStatsTracker);

        controller.handle("app1");

        verify(context).respond(eq(UNSUPPORTED_MEDIA_TYPE), anyString());
    }

    @Test
    public void testDeploymentNotFound() {
        when(context.getRequest()).thenReturn(request);
        when(request.getHeader(eq(HttpHeaders.CONTENT_TYPE))).thenReturn(HEADER_CONTENT_TYPE_APPLICATION_JSON);
        Config config = new Config();
        config.setApplications(new HashMap<>());
        Application app = new Application();
        config.getApplications().put("app1", app);
        when(proxy.getTaskExecutor()).thenReturn(taskExecutor);
        when(proxy.getTokenStatsTracker()).thenReturn(tokenStatsTracker);
        when(taskExecutor.submit(any(Callable.class)))
                .thenReturn(Future.failedFuture(new ResourceNotFoundException("Not found")));

        controller.handle("unknown-app");

        verify(context).respond(eq(NOT_FOUND), anyString());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void testDeploymentIsNotAccessible(boolean interfaceOverride) {
        when(context.getRequest()).thenReturn(request);
        when(request.path()).thenReturn("/openai/deployments/app1/chat/completions");
        when(request.getHeader(eq(HttpHeaders.CONTENT_TYPE))).thenReturn(HEADER_CONTENT_TYPE_APPLICATION_JSON);
        Config config = new Config();
        config.setApplications(new HashMap<>());
        Application app = new Application();
        app.setEndpoint("http://fake-endpoint.com");
        Features features = new Features();
        features.setAccessibleByPerRequestKey(false);
        if (interfaceOverride) {
            DeploymentInterface declared = new DeploymentInterface();
            declared.setFeatures(features);
            app.setInterfaces(Map.of(InterfaceType.OPENAI_CHAT_COMPLETIONS.getValue(), declared));
            Features inherited = new Features();
            inherited.setAccessibleByPerRequestKey(true);
            app.setFeatures(inherited);
        } else {
            app.setFeatures(features);
        }
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("perRequestKey");
        when(context.getApiKeyData()).thenReturn(apiKeyData);
        config.getApplications().put("app1", app);
        when(proxy.getTaskExecutor()).thenReturn(taskExecutor);
        when(proxy.getTokenStatsTracker()).thenReturn(tokenStatsTracker);
        when(taskExecutor.submit(any(Callable.class)))
                .thenReturn(Future.succeededFuture(app));

        controller.handle("unknown-app");

        verify(context).respond(eq(FORBIDDEN), anyString());
    }

    @Disabled
    @Test
    public void testNoRoute() {
        //TODO It looks like test doesnt reflect the actual code. It should be rewritten
        when(context.getRequest()).thenReturn(request);
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        when(request.getHeader(eq(HttpHeaders.CONTENT_TYPE))).thenReturn(HEADER_CONTENT_TYPE_APPLICATION_JSON);
        Config config = new Config();
        config.setApplications(new HashMap<>());
        Application application = new Application();
        application.setName("app1");
        application.setEndpoint("http://fake.com");
        config.getApplications().put("app1", application);
        when(context.getConfig()).thenReturn(config);
        UpstreamRouteProvider balancerProvider = mock(UpstreamRouteProvider.class);
        when(proxy.getUpstreamRouteProvider()).thenReturn(balancerProvider);
        UpstreamRoute endpointRoute = mock(UpstreamRoute.class);
        when(balancerProvider.get(any(Deployment.class), any(CacheBreakpointContext.class))).thenReturn(endpointRoute);
        when(endpointRoute.next()).thenThrow(new HttpException(BAD_GATEWAY, "no route"));
        MultiMap headers = mock(MultiMap.class);
        when(request.headers()).thenReturn(headers);
        when(context.getDeployment()).thenReturn(application);
        when(proxy.getTokenStatsTracker()).thenReturn(tokenStatsTracker);

        controller.handle("app1");

        verify(context).respond(any(HttpException.class));
    }


    @Disabled
    @Test
    public void testHandler_Ok() {
        //TODO It looks like test doesnt reflect the actual code. It should be rewritten
        when(context.getRequest()).thenReturn(request);
        request = mock(HttpServerRequest.class, RETURNS_DEEP_STUBS);
        when(context.getRequest()).thenReturn(request);
        when(request.getHeader(eq(HttpHeaders.CONTENT_TYPE))).thenReturn(HEADER_CONTENT_TYPE_APPLICATION_JSON);
        Config config = new Config();
        config.setApplications(new HashMap<>());
        Application application = new Application();
        application.setName("app1");
        application.setEndpoint("http://fake.com");
        config.getApplications().put("app1", application);
        when(context.getConfig()).thenReturn(config);
        UpstreamRouteProvider balancerProvider = mock(UpstreamRouteProvider.class);
        when(proxy.getUpstreamRouteProvider()).thenReturn(balancerProvider);
        UpstreamRoute endpointRoute = mock(UpstreamRoute.class);
        when(balancerProvider.get(any(Deployment.class), any(CacheBreakpointContext.class))).thenReturn(endpointRoute);
        when(endpointRoute.next()).thenReturn(new Upstream());
        MultiMap headers = mock(MultiMap.class);
        when(request.headers()).thenReturn(headers);
        when(context.getDeployment()).thenReturn(application);
        when(proxy.getTokenStatsTracker()).thenReturn(tokenStatsTracker);
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());

        controller.handle("app1");

        verify(tokenStatsTracker).startSpan(eq(context));
    }

    @Test
    public void testHandleProxyRequest_NotPropagateAuthHeader() {
        when(context.getRequest()).thenReturn(request);

        Config config = new Config();
        config.setApplications(new HashMap<>());
        Application application = new Application();
        application.setName("app1");
        application.setForwardAuthToken(false);
        application.setEndpoint("http://app1/chat");
        config.getApplications().put("app1", application);

        MultiMap headers = new HeadersMultiMap();
        headers.add(AUTHORIZATION, "token");
        when(request.headers()).thenReturn(headers);
        when(context.getDeployment()).thenReturn(application);

        ProxyRequest proxyRequest = mock(ProxyRequest.class, RETURNS_DEEP_STUBS);
        MultiMap proxyHeaders = new HeadersMultiMap();
        when(proxyRequest.headers()).thenReturn(proxyHeaders);

        ApiKeyData proxyApiKeyData = new ApiKeyData();
        proxyApiKeyData.setPerRequestKey("key1");
        when(context.getProxyApiKeyData()).thenReturn(proxyApiKeyData);

        Buffer requestBody = Buffer.buffer();
        when(context.getRequestBody()).thenReturn(requestBody);

        when(request.path()).thenReturn("/openai/deployments/app1/chat/completions");
        controller.handleProxyRequest(proxyRequest);

        assertNull(proxyHeaders.get(AUTHORIZATION));
        assertEquals("key1", proxyHeaders.get(HEADER_API_KEY));
    }

    @ParameterizedTest
    @NullSource
    @EnumSource(value = InterfaceMode.class, names = {"PASSTHROUGH", "TRANSLATOR"})
    public void testHandleProxyRequest_NamesTheDeploymentInEveryMode(InterfaceMode mode) {
        when(context.getRequest()).thenReturn(request);

        Model model = new Model();
        model.setName("openai-gpt-5.4-mini");
        model.setOverrideName("gpt-5.4-mini");
        DeploymentInterface chatCompletions = new DeploymentInterface("http://adapter");
        chatCompletions.setMode(mode);
        model.setInterfaces(Map.of(InterfaceType.OPENAI_CHAT_COMPLETIONS.getValue(), chatCompletions));
        when(context.getDeployment()).thenReturn(model);
        when(request.headers()).thenReturn(new HeadersMultiMap());

        ProxyRequest proxyRequest = mock(ProxyRequest.class, RETURNS_DEEP_STUBS);
        MultiMap proxyHeaders = new HeadersMultiMap();
        when(proxyRequest.headers()).thenReturn(proxyHeaders);
        ApiKeyData proxyApiKeyData = new ApiKeyData();
        proxyApiKeyData.setPerRequestKey("key1");
        when(context.getProxyApiKeyData()).thenReturn(proxyApiKeyData);
        when(context.getRequestBody()).thenReturn(Buffer.buffer());
        when(request.path()).thenReturn("/openai/deployments/openai-gpt-5.4-mini/chat/completions");

        controller.handleProxyRequest(proxyRequest);

        // the deployment id, not overrideName: the path and the body's model carry overrideName
        verify(proxyRequest).putHeader(eq(Proxy.HEADER_DEPLOYMENT_ID), eq("openai-gpt-5.4-mini"));
    }

    @Test
    public void testHandleRequestBody_OverrideModelName() throws IOException {
        when(context.getRequest()).thenReturn(request);
        UpstreamRoute upstreamRoute = mock(UpstreamRoute.class, RETURNS_DEEP_STUBS);
        when(upstreamRoute.next()).thenReturn(new Upstream("endpoint", null, null, null, null, 0, 0, null, null, null, null));
        when(context.getUpstreamRoute()).thenReturn(upstreamRoute);
        HttpServerRequest request = mock(HttpServerRequest.class, RETURNS_DEEP_STUBS);
        when(context.getRequest()).thenReturn(request);
        when(request.path()).thenReturn("/openai/deployments/name/chat/completions");
        when(proxy.getClient()).thenReturn(mock(HttpClient.class, RETURNS_DEEP_STUBS));
        when(proxy.getApiKeyStore()).thenReturn(mock(ApiKeyStore.class));
        when(proxy.getClientOptions()).thenReturn(new HttpClientOptions());
        ApiKeyData proxyApiKeyData = new ApiKeyData();
        proxyApiKeyData.setInterceptorIndex(0);
        when(context.getProxyApiKeyData()).thenReturn(proxyApiKeyData);

        Model model = new Model();
        model.setName("name");
        model.setEndpoint("http://host/model");
        model.setOverrideName("overrideName");
        when(context.getDeployment()).thenReturn(model);
        String body = """
                {
                    "model": "name",
                    "messages": [],
                    "stream": false
                }
                """;
        Buffer requestBody = Buffer.buffer(body);
        when(context.getRequestBody()).thenCallRealMethod();
        doCallRealMethod().when(context).setRequestBody(any());

        controller.handleRequestBody(requestBody);

        Buffer updatedBody = context.getRequestBody();
        assertNotNull(updatedBody);

        byte[] content = updatedBody.getBytes();
        ObjectNode tree = (ObjectNode) ProxyUtil.MAPPER.readTree(content);
        assertEquals(tree.get("model").asText(), "overrideName");

    }

    @Test
    public void testHandleRequestBody_NotOverrideModelName() throws IOException {
        when(context.getRequest()).thenReturn(request);
        UpstreamRoute upstreamRoute = mock(UpstreamRoute.class, RETURNS_DEEP_STUBS);
        when(upstreamRoute.next()).thenReturn(new Upstream("endpoint", null, null, null, null, 0, 0, null, null, null, null));
        when(context.getUpstreamRoute()).thenReturn(upstreamRoute);
        HttpServerRequest request = mock(HttpServerRequest.class, RETURNS_DEEP_STUBS);
        when(context.getRequest()).thenReturn(request);
        when(request.path()).thenReturn("/openai/deployments/name/chat/completions");
        when(proxy.getClient()).thenReturn(mock(HttpClient.class, RETURNS_DEEP_STUBS));
        when(proxy.getApiKeyStore()).thenReturn(mock(ApiKeyStore.class));
        when(proxy.getClientOptions()).thenReturn(new HttpClientOptions());
        ApiKeyData proxyApiKeyData = new ApiKeyData();
        proxyApiKeyData.setInterceptorIndex(0);
        when(context.getProxyApiKeyData()).thenReturn(proxyApiKeyData);

        Model model = new Model();
        model.setName("name");
        model.setEndpoint("http://host/model");
        when(context.getDeployment()).thenReturn(model);
        String body = """
                {
                    "model": "name",
                    "messages": [],
                    "stream": false
                }
                """;
        Buffer requestBody = Buffer.buffer(body);
        when(context.getRequestBody()).thenCallRealMethod();
        doCallRealMethod().when(context).setRequestBody(any());

        controller.handleRequestBody(requestBody);

        Buffer updatedBody = context.getRequestBody();
        assertNotNull(updatedBody);

        byte[] content = updatedBody.getBytes();
        ObjectNode tree = (ObjectNode) ProxyUtil.MAPPER.readTree(content);
        assertEquals("name", tree.get("model").asText());

    }

    @Test
    public void testHandleRequestBody_OverrideModelName_Application() throws IOException {
        when(context.getRequest()).thenReturn(request);
        UpstreamRoute upstreamRoute = mock(UpstreamRoute.class, RETURNS_DEEP_STUBS);
        when(upstreamRoute.next()).thenReturn(new Upstream("endpoint", null, null, null, null, 0, 0, null, null, null, null));
        when(context.getUpstreamRoute()).thenReturn(upstreamRoute);
        HttpServerRequest request = mock(HttpServerRequest.class, RETURNS_DEEP_STUBS);
        when(context.getRequest()).thenReturn(request);
        when(request.path()).thenReturn("/openai/deployments/app1/chat/completions");
        when(proxy.getClient()).thenReturn(mock(HttpClient.class, RETURNS_DEEP_STUBS));
        when(proxy.getApiKeyStore()).thenReturn(mock(ApiKeyStore.class));
        when(proxy.getClientOptions()).thenReturn(new HttpClientOptions());
        ApiKeyData proxyApiKeyData = new ApiKeyData();
        proxyApiKeyData.setInterceptorIndex(0);
        when(context.getProxyApiKeyData()).thenReturn(proxyApiKeyData);

        Application application = new Application();
        application.setName("name");
        application.setEndpoint("http://host/app");
        application.setOverrideName("overrideName");
        when(context.getDeployment()).thenReturn(application);
        String body = """
                {
                    "model": "name",
                    "messages": [],
                    "stream": false
                }
                """;
        Buffer requestBody = Buffer.buffer(body);
        when(context.getRequestBody()).thenCallRealMethod();
        doCallRealMethod().when(context).setRequestBody(any());

        controller.handleRequestBody(requestBody);

        Buffer updatedBody = context.getRequestBody();
        assertNotNull(updatedBody);

        byte[] content = updatedBody.getBytes();
        ObjectNode tree = (ObjectNode) ProxyUtil.MAPPER.readTree(content);
        assertEquals(tree.get("model").asText(), "overrideName");
    }

    @Test
    public void testHandleRequestBody_SkillAutoShared_WhenReadable() {
        when(context.getRequest()).thenReturn(request);
        UpstreamRoute upstreamRoute = mock(UpstreamRoute.class, RETURNS_DEEP_STUBS);
        when(upstreamRoute.next()).thenReturn(new Upstream("endpoint", null, null, null, null, 0, 0, null, null, null, null));
        when(context.getUpstreamRoute()).thenReturn(upstreamRoute);
        HttpServerRequest request = mock(HttpServerRequest.class, RETURNS_DEEP_STUBS);
        when(context.getRequest()).thenReturn(request);
        when(request.path()).thenReturn("/openai/deployments/name/chat/completions");
        when(proxy.getClient()).thenReturn(mock(HttpClient.class, RETURNS_DEEP_STUBS));
        when(proxy.getApiKeyStore()).thenReturn(mock(ApiKeyStore.class));
        when(proxy.getClientOptions()).thenReturn(new HttpClientOptions());
        ApiKeyData proxyApiKeyData = new ApiKeyData();
        proxyApiKeyData.setInterceptorIndex(0);
        when(context.getProxyApiKeyData()).thenReturn(proxyApiKeyData);
        when(proxy.getEncryptionService().decrypt("bucket")).thenReturn("location/");
        when(proxy.getAccessService().hasReadAccess(any(), any())).thenReturn(true);

        Model model = new Model();
        model.setName("name");
        model.setEndpoint("http://host/model");
        when(context.getDeployment()).thenReturn(model);
        String body = """
                {
                    "model": "name",
                    "messages": [
                        {
                            "role": "user",
                            "content": "use the summarizer skill",
                            "custom_content": {
                                "skills": [
                                    {"url": "skills/bucket/summarizer"}
                                ]
                            }
                        }
                    ],
                    "stream": false
                }
                """;
        Buffer requestBody = Buffer.buffer(body);

        controller.handleRequestBody(requestBody);

        assertNotNull(proxyApiKeyData.getAttachedSkills().get("skills/bucket/summarizer"));
    }

    @Test
    public void testHandleRequestBody_SkillAccessDenied() {
        when(context.getRequest()).thenReturn(request);
        HttpServerRequest request = mock(HttpServerRequest.class, RETURNS_DEEP_STUBS);
        when(context.getRequest()).thenReturn(request);
        when(request.path()).thenReturn("/openai/deployments/name/chat/completions");
        ApiKeyData proxyApiKeyData = new ApiKeyData();
        when(context.getProxyApiKeyData()).thenReturn(proxyApiKeyData);
        when(proxy.getEncryptionService().decrypt("bucket")).thenReturn("location/");
        // proxy.getAccessService().hasReadAccess(...) defaults to false (deep stub)

        Model model = new Model();
        model.setName("name");
        model.setEndpoint("http://host/model");
        when(context.getDeployment()).thenReturn(model);
        String body = """
                {
                    "model": "name",
                    "messages": [
                        {
                            "role": "user",
                            "content": "use the summarizer skill",
                            "custom_content": {
                                "skills": [
                                    {"url": "skills/bucket/summarizer"}
                                ]
                            }
                        }
                    ],
                    "stream": false
                }
                """;
        Buffer requestBody = Buffer.buffer(body);

        controller.handleRequestBody(requestBody);

        verify(context).respond(eq(FORBIDDEN), anyString());
    }

    @Test
    public void testHandleRequestBody_SkillUrlIsNotSkillResource() {
        when(context.getRequest()).thenReturn(request);
        HttpServerRequest request = mock(HttpServerRequest.class, RETURNS_DEEP_STUBS);
        when(context.getRequest()).thenReturn(request);
        when(request.path()).thenReturn("/openai/deployments/name/chat/completions");
        ApiKeyData proxyApiKeyData = new ApiKeyData();
        when(context.getProxyApiKeyData()).thenReturn(proxyApiKeyData);

        Model model = new Model();
        model.setName("name");
        model.setEndpoint("http://host/model");
        when(context.getDeployment()).thenReturn(model);
        String body = """
                {
                    "model": "name",
                    "messages": [
                        {
                            "role": "user",
                            "content": "use the summarizer skill",
                            "custom_content": {
                                "skills": [
                                    {"url": "files/public/readme.md"}
                                ]
                            }
                        }
                    ],
                    "stream": false
                }
                """;
        Buffer requestBody = Buffer.buffer(body);

        controller.handleRequestBody(requestBody);

        verify(context).respond(eq(BAD_REQUEST), eq("Url must reference a skill resource: files/public/readme.md"));
    }

    @Test
    public void testHandleRequestBody_UseUpstreamWithoutEndpoint() {
        when(context.getRequest()).thenReturn(request);
        UpstreamRoute upstreamRoute = mock(UpstreamRoute.class, RETURNS_DEEP_STUBS);
        when(upstreamRoute.next()).thenReturn(new Upstream());
        when(context.getUpstreamRoute()).thenReturn(upstreamRoute);
        HttpServerRequest request = mock(HttpServerRequest.class, RETURNS_DEEP_STUBS);
        when(context.getRequest()).thenReturn(request);
        when(request.path()).thenReturn("/openai/deployments/name/chat/completions");
        when(proxy.getClient()).thenReturn(mock(HttpClient.class, RETURNS_DEEP_STUBS));
        when(proxy.getApiKeyStore()).thenReturn(mock(ApiKeyStore.class));
        when(proxy.getClientOptions()).thenReturn(new HttpClientOptions());
        ApiKeyData proxyApiKeyData = new ApiKeyData();
        proxyApiKeyData.setInterceptorIndex(0);
        when(context.getProxyApiKeyData()).thenReturn(proxyApiKeyData);

        Model model = new Model();
        model.setName("name");
        model.setEndpoint("http://host/model");
        when(context.getDeployment()).thenReturn(model);
        String body = """
                {
                    "model": "name",
                    "messages": [],
                    "stream": false
                }
                """;
        Buffer requestBody = Buffer.buffer(body);

        controller.handleRequestBody(requestBody);

        verify(proxy.getClient()).request(any());
    }

    @Test
    public void testHandleRequestBody_RejectsInvalidJson() {
        when(context.getDeployment()).thenReturn(chainModel());

        controller.handleRequestBody(Buffer.buffer("{not json"));

        verify(context).respond(BAD_REQUEST);
    }

    @Test
    public void testHandleRequestBody_KeepsTheChainRejectionStatus() {
        stubChatCompletionRequest();
        ApiKeyStore apiKeyStore = mock(ApiKeyStore.class);
        when(proxy.getApiKeyStore()).thenReturn(apiKeyStore);
        doThrow(new HttpException(FORBIDDEN, "Required resource dependencies are not accessible"))
                .when(apiKeyStore).assignPerRequestApiKey(any());
        when(apiKeyStore.invalidatePerRequestApiKey(any())).thenReturn(Future.succeededFuture(true));

        controller.handleRequestBody(Buffer.buffer(CHAIN_BODY));

        verify(context).respond(FORBIDDEN, "Required resource dependencies are not accessible");
        verify(proxy, never()).getClient();
    }

    @Test
    public void testHandleRequestBody_RespondsBadRequestWhenTheChainThrowsAnyOtherException() {
        // development's behaviour, unchanged: only an HttpException carries its own status
        stubChatCompletionRequest();
        ApiKeyStore apiKeyStore = mock(ApiKeyStore.class);
        when(proxy.getApiKeyStore()).thenReturn(apiKeyStore);
        doThrow(new IllegalStateException("unexpected")).when(apiKeyStore).assignPerRequestApiKey(any());
        when(apiKeyStore.invalidatePerRequestApiKey(any())).thenReturn(Future.succeededFuture(true));

        controller.handleRequestBody(Buffer.buffer(CHAIN_BODY));

        verify(context).respond(BAD_REQUEST);
        verify(proxy, never()).getClient();
    }

    private static final String CHAIN_BODY = """
            {
                "model": "name",
                "messages": [],
                "stream": false
            }
            """;

    private static Model chainModel() {
        Model model = new Model();
        model.setName("name");
        model.setEndpoint("http://host/model");
        return model;
    }

    private void stubChatCompletionRequest() {
        HttpServerRequest request = mock(HttpServerRequest.class, RETURNS_DEEP_STUBS);
        when(request.path()).thenReturn("/openai/deployments/name/chat/completions");
        when(context.getRequest()).thenReturn(request);
        when(context.getDeployment()).thenReturn(chainModel());
        ApiKeyData proxyApiKeyData = new ApiKeyData();
        proxyApiKeyData.setInterceptorIndex(0);
        when(context.getProxyApiKeyData()).thenReturn(proxyApiKeyData);
    }

    @Test
    public void testHandleRequestBody_InterfacesBaseUrl() {
        when(context.getRequest()).thenReturn(request);
        UpstreamRoute upstreamRoute = mock(UpstreamRoute.class, RETURNS_DEEP_STUBS);
        when(upstreamRoute.next()).thenReturn(new Upstream());
        when(context.getUpstreamRoute()).thenReturn(upstreamRoute);
        HttpServerRequest request = mock(HttpServerRequest.class, RETURNS_DEEP_STUBS);
        when(context.getRequest()).thenReturn(request);
        when(request.path()).thenReturn("/openai/deployments/name/chat/completions");
        HttpClient httpClient = mock(HttpClient.class, RETURNS_DEEP_STUBS);
        when(proxy.getClient()).thenReturn(httpClient);
        when(proxy.getApiKeyStore()).thenReturn(mock(ApiKeyStore.class));
        when(proxy.getClientOptions()).thenReturn(new HttpClientOptions());
        ApiKeyData proxyApiKeyData = new ApiKeyData();
        proxyApiKeyData.setInterceptorIndex(0);
        when(context.getProxyApiKeyData()).thenReturn(proxyApiKeyData);

        Model model = new Model();
        model.setName("name");
        model.setInterfaces(Map.of(
                InterfaceType.OPENAI_CHAT_COMPLETIONS.getValue(), new DeploymentInterface("http://host")));
        when(context.getDeployment()).thenReturn(model);
        String body = """
                {
                    "model": "name",
                    "messages": [],
                    "stream": false
                }
                """;
        Buffer requestBody = Buffer.buffer(body);

        controller.handleRequestBody(requestBody);

        ArgumentCaptor<RequestOptions> captor = ArgumentCaptor.forClass(RequestOptions.class);
        verify(httpClient).request(captor.capture());
        // new flow: base_url + exact ingress path
        assertEquals("/openai/deployments/name/chat/completions", captor.getValue().getURI());
        assertEquals("host", captor.getValue().getHost());
    }

    @Test
    public void testHandleRequestBody_EmbeddingsInterfaceBaseUrl() {
        HttpClient httpClient = mockEmbeddingsRequest();

        Model model = new Model();
        model.setName("name");
        model.setInterfaces(Map.of(
                InterfaceType.OPENAI_CHAT_COMPLETIONS.getValue(), new DeploymentInterface("http://chat-host"),
                InterfaceType.OPENAI_EMBEDDINGS.getValue(), new DeploymentInterface("http://embeddings-host")));
        when(context.getDeployment()).thenReturn(model);

        controller.handleRequestBody(Buffer.buffer("{\"model\": \"name\", \"input\": \"text\"}"));

        ArgumentCaptor<RequestOptions> captor = ArgumentCaptor.forClass(RequestOptions.class);
        verify(httpClient).request(captor.capture());
        assertEquals("/openai/deployments/name/embeddings", captor.getValue().getURI());
        assertEquals("embeddings-host", captor.getValue().getHost());
    }

    @Test
    public void testHandleRequestBody_EmbeddingsFallsBackToLegacyEndpoint() {
        HttpClient httpClient = mockEmbeddingsRequest();

        Model model = new Model();
        model.setName("name");
        model.setEndpoint("http://legacy-host/openai/deployments/ada/embeddings");
        when(context.getDeployment()).thenReturn(model);

        controller.handleRequestBody(Buffer.buffer("{\"model\": \"name\", \"input\": \"text\"}"));

        ArgumentCaptor<RequestOptions> captor = ArgumentCaptor.forClass(RequestOptions.class);
        verify(httpClient).request(captor.capture());
        assertEquals("/openai/deployments/ada/embeddings", captor.getValue().getURI());
        assertEquals("legacy-host", captor.getValue().getHost());
    }

    private HttpClient mockEmbeddingsRequest() {
        UpstreamRoute upstreamRoute = mock(UpstreamRoute.class, RETURNS_DEEP_STUBS);
        when(upstreamRoute.next()).thenReturn(new Upstream());
        when(context.getUpstreamRoute()).thenReturn(upstreamRoute);
        HttpServerRequest request = mock(HttpServerRequest.class, RETURNS_DEEP_STUBS);
        when(context.getRequest()).thenReturn(request);
        when(request.path()).thenReturn("/openai/deployments/name/embeddings");
        HttpClient httpClient = mock(HttpClient.class, RETURNS_DEEP_STUBS);
        when(proxy.getClient()).thenReturn(httpClient);
        when(proxy.getApiKeyStore()).thenReturn(mock(ApiKeyStore.class));
        when(proxy.getClientOptions()).thenReturn(new HttpClientOptions());
        ApiKeyData proxyApiKeyData = new ApiKeyData();
        proxyApiKeyData.setInterceptorIndex(0);
        when(context.getProxyApiKeyData()).thenReturn(proxyApiKeyData);
        return httpClient;
    }

    @Test
    public void testHandleProxyRequest_PropagateAuthHeader() {
        when(context.getRequest()).thenReturn(request);
        Application application = new Application();
        application.setName("app1");
        application.setEndpoint("http://app1/chat");
        application.setForwardAuthToken(true);

        when(context.getDeployment()).thenReturn(application);

        MultiMap headers = new HeadersMultiMap();
        headers.add(HEADER_API_KEY, "k1");
        headers.add(AUTHORIZATION, "token");
        when(request.headers()).thenReturn(headers);
        when(context.getDeployment()).thenReturn(application);

        ProxyRequest proxyRequest = mock(ProxyRequest.class, RETURNS_DEEP_STUBS);
        MultiMap proxyHeaders = new HeadersMultiMap();
        when(proxyRequest.headers()).thenReturn(proxyHeaders);

        Buffer requestBody = Buffer.buffer();
        when(context.getRequestBody()).thenReturn(requestBody);

        ApiKeyData proxyApiKeyData = new ApiKeyData();
        proxyApiKeyData.setPerRequestKey("key1");
        when(context.getProxyApiKeyData()).thenReturn(proxyApiKeyData);

        when(request.path()).thenReturn("/openai/deployments/app1/chat/completions");
        controller.handleProxyRequest(proxyRequest);

        assertEquals("key1", proxyHeaders.get(HEADER_API_KEY));
        assertEquals("token", proxyHeaders.get(AUTHORIZATION));

    }

    @Test
    public void testHandleResponse_Model() {
        Model model = new Model();
        when(context.getDeployment()).thenReturn(model);
        when(context.getUserId()).thenReturn("test-user");
        HttpServerResponse response = mock(HttpServerResponse.class);
        when(context.getResponse()).thenReturn(response);
        when(response.getStatusCode()).thenReturn(HttpStatus.OK.getCode());
        when(proxy.getRateLimiter()).thenReturn(rateLimiter);
        when(proxy.getLogStore()).thenReturn(logStore);
        UpstreamRoute upstreamRoute = mock(UpstreamRoute.class, RETURNS_DEEP_STUBS);
        when(context.getUpstreamRoute()).thenReturn(upstreamRoute);
        when(context.getResponseBody()).thenReturn(Buffer.buffer());
        when(proxy.getTokenStatsTracker()).thenReturn(tokenStatsTracker);
        when(rateLimiter.increase(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(Future.succeededFuture());
        when(context.getRequest()).thenReturn(request);
        when(request.version()).thenReturn(HttpVersion.HTTP_1_1);
        when(request.method()).thenReturn(HttpMethod.POST);
        when(request.uri()).thenReturn("/test");
        when(request.path()).thenReturn("/openai/deployments/name/chat/completions");
        when(request.headers()).thenReturn(new HeadersMultiMap());
        when(context.getProxyResponse()).thenReturn(mock(ProxyResponse.class));
        BufferingReadStream bufferingReadStream = mock(BufferingReadStream.class);

        controller.handleResponse(bufferingReadStream);

        ArgumentCaptor<InterfaceType> interfaceTypeCaptor = ArgumentCaptor.forClass(InterfaceType.class);
        verify(rateLimiter).increase(eq(model), any(), any(), any(), any(), interfaceTypeCaptor.capture(), any(), any());
        assertEquals(InterfaceType.OPENAI_CHAT_COMPLETIONS, interfaceTypeCaptor.getValue());
        verify(context).setTokenUsage(any(TokenUsage.class));
        verify(logStore).save(any(AnalyticsLogContext.class));
        verify(tokenStatsTracker).endSpan(eq(context));
        verify(bufferingReadStream).end(response);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void testUsageNodeIsParsedOnceAndShared(boolean hasWrites) {
        Model model = new Model();
        when(context.getDeployment()).thenReturn(model);
        when(context.getUserId()).thenReturn("test-user");
        HttpServerResponse response = mock(HttpServerResponse.class);
        when(context.getResponse()).thenReturn(response);
        when(response.getStatusCode()).thenReturn(HttpStatus.OK.getCode());
        when(proxy.getRateLimiter()).thenReturn(rateLimiter);
        when(rateLimiter.increase(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(Future.succeededFuture());
        when(context.getRequest()).thenReturn(request);
        when(request.path()).thenReturn("/openai/deployments/name/chat/completions");
        when(context.getRequestBody()).thenReturn(Buffer.buffer("{}"));
        Buffer body = Buffer.buffer("{\"usage\":{\"prompt_tokens\":2,\"total_tokens\":2,\"prompt_tokens_details\":{\"cache_write_tokens\":"
                + (hasWrites ? 1 : 0) + "}}}");
        when(context.getResponseBody()).thenReturn(body);
        doCallRealMethod().when(context).setTokenUsage(any());
        doCallRealMethod().when(context).getTokenUsage();
        AtomicReference<JsonNode> parsed = new AtomicReference<>();

        try (var json = mockStatic(JsonUtil.class, CALLS_REAL_METHODS)) {
            json.when(() -> JsonUtil.tryParse(any(byte[].class))).thenAnswer(invocation -> {
                JsonNode node = (JsonNode) invocation.callRealMethod();
                parsed.set(node);
                return node;
            });
            controller.collectTokenUsage(body);
            ArgumentCaptor<JsonNode> nodeCaptor = ArgumentCaptor.forClass(JsonNode.class);
            verify(rateLimiter, times(1)).increase(eq(model), any(), any(), any(), any(), any(), nodeCaptor.capture(), any());
            assertSame(parsed.get(), nodeCaptor.getValue());
            json.verify(() -> JsonUtil.tryParse(any(byte[].class)), times(1));
        }
    }

    @Test
    public void testLiveUsageNodeIsReusedWithoutParsing() {
        Model model = new Model();
        when(context.getDeployment()).thenReturn(model);
        when(context.getUserId()).thenReturn("test-user");
        HttpServerResponse response = mock(HttpServerResponse.class);
        when(context.getResponse()).thenReturn(response);
        when(response.getStatusCode()).thenReturn(HttpStatus.OK.getCode());
        when(proxy.getRateLimiter()).thenReturn(rateLimiter);
        when(rateLimiter.increase(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(Future.succeededFuture());
        when(context.getRequest()).thenReturn(request);
        when(request.path()).thenReturn("/openai/deployments/name/chat/completions");
        Buffer body = Buffer.buffer("{\"usage\":{\"prompt_tokens\":2,\"total_tokens\":2}}");
        when(context.getRequestBody()).thenReturn(Buffer.buffer("{}"));
        when(context.getResponseBody()).thenReturn(body);
        JsonNode live = JsonUtil.tryParse(body.getBytes());
        when(context.getPricingUsageNode()).thenReturn(live);
        doCallRealMethod().when(context).setTokenUsage(any());
        doCallRealMethod().when(context).getTokenUsage();
        try (var json = mockStatic(JsonUtil.class, CALLS_REAL_METHODS)) {
            controller.collectTokenUsage(body);
            verify(rateLimiter, times(1)).increase(eq(model), any(), any(), any(), any(), any(), same(live), any());
            json.verify(() -> JsonUtil.tryParse(any(byte[].class)), never());
        }
    }

    @Test
    public void testHandleResponse_Model_Embeddings() {
        Model model = new Model();
        when(context.getDeployment()).thenReturn(model);
        when(context.getUserId()).thenReturn("test-user");
        HttpServerResponse response = mock(HttpServerResponse.class);
        when(context.getResponse()).thenReturn(response);
        when(response.getStatusCode()).thenReturn(HttpStatus.OK.getCode());
        when(proxy.getRateLimiter()).thenReturn(rateLimiter);
        when(proxy.getLogStore()).thenReturn(logStore);
        UpstreamRoute upstreamRoute = mock(UpstreamRoute.class, RETURNS_DEEP_STUBS);
        when(context.getUpstreamRoute()).thenReturn(upstreamRoute);
        when(context.getResponseBody()).thenReturn(Buffer.buffer());
        when(proxy.getTokenStatsTracker()).thenReturn(tokenStatsTracker);
        when(rateLimiter.increase(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(Future.succeededFuture());
        when(context.getRequest()).thenReturn(request);
        when(request.version()).thenReturn(HttpVersion.HTTP_1_1);
        when(request.method()).thenReturn(HttpMethod.POST);
        when(request.uri()).thenReturn("/test");
        when(request.path()).thenReturn("/openai/deployments/name/embeddings");
        when(request.headers()).thenReturn(new HeadersMultiMap());
        when(context.getProxyResponse()).thenReturn(mock(ProxyResponse.class));
        BufferingReadStream bufferingReadStream = mock(BufferingReadStream.class);

        controller.handleResponse(bufferingReadStream);

        ArgumentCaptor<InterfaceType> interfaceTypeCaptor = ArgumentCaptor.forClass(InterfaceType.class);
        verify(rateLimiter).increase(eq(model), any(), any(), any(), any(), interfaceTypeCaptor.capture(), any(), any());
        assertEquals(InterfaceType.OPENAI_EMBEDDINGS, interfaceTypeCaptor.getValue());
    }

    private Map<String, Object> getTracingAttributes() {
        Map<String, Object> tracingAttributes = new ConcurrentHashMap<>();
        AtomicLong responseBodyTimestamp = new AtomicLong();
        when(context.getTracingSettings()).thenReturn(new TracingSettings(true, false, List.of()));
        when(context.getTracingAttributes()).thenReturn(tracingAttributes);
        when(context.getRequestTimestamp()).thenReturn(1000L);
        when(context.getRequestBodyTimestamp()).thenReturn(1010L);
        when(context.getProxyConnectTimestamp()).thenReturn(1020L);
        when(context.getProxyResponseTimestamp()).thenReturn(1030L);
        doAnswer(inv -> {
            responseBodyTimestamp.set(inv.getArgument(0));
            return null;
        }).when(context).setResponseBodyTimestamp(anyLong());
        when(context.getResponseBodyTimestamp()).thenAnswer(inv -> responseBodyTimestamp.get());
        return tracingAttributes;
    }

    @Test
    public void testHandleResponse_Model_Embeddings_PublishesEmbeddingsResponseAttributes() {
        Model model = new Model();
        when(context.getDeployment()).thenReturn(model);
        when(context.getUserId()).thenReturn("test-user");
        HttpServerResponse response = mock(HttpServerResponse.class);
        when(context.getResponse()).thenReturn(response);
        when(response.getStatusCode()).thenReturn(HttpStatus.OK.getCode());
        when(proxy.getRateLimiter()).thenReturn(rateLimiter);
        when(proxy.getLogStore()).thenReturn(logStore);
        UpstreamRoute upstreamRoute = mock(UpstreamRoute.class, RETURNS_DEEP_STUBS);
        when(context.getUpstreamRoute()).thenReturn(upstreamRoute);
        when(context.getResponseBody()).thenReturn(Buffer.buffer("{}"));
        when(proxy.getTokenStatsTracker()).thenReturn(tokenStatsTracker);
        when(rateLimiter.increase(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(Future.succeededFuture());
        when(context.getRequest()).thenReturn(request);
        when(request.version()).thenReturn(HttpVersion.HTTP_1_1);
        when(request.method()).thenReturn(HttpMethod.POST);
        when(request.uri()).thenReturn("/test");
        when(request.path()).thenReturn("/openai/deployments/name/embeddings");
        when(request.headers()).thenReturn(new HeadersMultiMap());
        when(context.getProxyResponse()).thenReturn(mock(ProxyResponse.class));
        BufferingReadStream bufferingReadStream = mock(BufferingReadStream.class);
        when(bufferingReadStream.getContent()).thenReturn(Buffer.buffer("{}"));
        Map<String, Object> tracingAttributes = getTracingAttributes();

        try (var ignored = mockStatic(Span.class)) {
            Span span = mock(Span.class);
            when(span.isRecording()).thenReturn(true);
            when(Span.current()).thenReturn(span);

            controller.handleResponse(bufferingReadStream);

            assertEquals("embeddings", tracingAttributes.get("gen_ai.operation.name"));
            assertEquals("openai_embeddings", tracingAttributes.get("dial.api"));
        }
    }

    @ParameterizedTest
    @NullSource
    @EnumSource(value = InterfaceMode.class, names = "PASSTHROUGH")
    public void testHandleResponse_Model_PassthroughInterfaceIsCharged(InterfaceMode mode) {
        Model model = new Model();
        DeploymentInterface chatCompletions = new DeploymentInterface("http://adapter");
        chatCompletions.setMode(mode);
        model.setInterfaces(Map.of(InterfaceType.OPENAI_CHAT_COMPLETIONS.getValue(), chatCompletions));
        when(context.getDeployment()).thenReturn(model);
        when(context.getUserId()).thenReturn("test-user");
        HttpServerResponse response = mock(HttpServerResponse.class);
        when(context.getResponse()).thenReturn(response);
        when(response.getStatusCode()).thenReturn(HttpStatus.OK.getCode());
        when(proxy.getRateLimiter()).thenReturn(rateLimiter);
        when(proxy.getLogStore()).thenReturn(logStore);
        UpstreamRoute upstreamRoute = mock(UpstreamRoute.class, RETURNS_DEEP_STUBS);
        when(context.getUpstreamRoute()).thenReturn(upstreamRoute);
        when(context.getResponseBody()).thenReturn(Buffer.buffer());
        when(proxy.getTokenStatsTracker()).thenReturn(tokenStatsTracker);
        when(rateLimiter.increase(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(Future.succeededFuture());
        when(context.getRequest()).thenReturn(request);
        when(request.version()).thenReturn(HttpVersion.HTTP_1_1);
        when(request.method()).thenReturn(HttpMethod.POST);
        when(request.uri()).thenReturn("/test");
        when(request.path()).thenReturn("/openai/deployments/name/chat/completions");
        when(request.headers()).thenReturn(new HeadersMultiMap());
        when(context.getProxyResponse()).thenReturn(mock(ProxyResponse.class));
        BufferingReadStream bufferingReadStream = mock(BufferingReadStream.class);

        controller.handleResponse(bufferingReadStream);

        // an interface declaring no mode is what every config written before mode existed is: still charged
        verify(rateLimiter).increase(
                eq(model), any(), any(), any(), any(), eq(InterfaceType.OPENAI_CHAT_COMPLETIONS), any(), any());
    }

    @ParameterizedTest
    @NullSource
    @EnumSource(value = InterfaceMode.class, names = {"PASSTHROUGH", "TRANSLATOR"})
    public void testCheckLimits_LeavesTranslatedRequestsToTheCallback(InterfaceMode mode) {
        Model model = new Model();
        DeploymentInterface chatCompletions = new DeploymentInterface("http://adapter");
        chatCompletions.setMode(mode);
        model.setInterfaces(Map.of(InterfaceType.OPENAI_CHAT_COMPLETIONS.getValue(), chatCompletions));
        when(proxy.getRateLimiter()).thenReturn(rateLimiter);
        when(context.getRequest()).thenReturn(request);
        when(request.path()).thenReturn("/openai/deployments/name/chat/completions");
        lenient().when(rateLimiter.limit(any(), any())).thenReturn(Future.succeededFuture(RateLimitResult.SUCCESS));

        Future<RateLimitResult> result = controller.checkLimits(model);

        if (mode == InterfaceMode.TRANSLATOR) {
            // the call the translator makes back to Core is the real request: it is what the limits are
            // checked and charged against, so a caller over quota is rejected there rather than here
            verify(rateLimiter, never()).limit(any(), any());
            assertEquals(HttpStatus.OK, result.result().status());
        } else {
            verify(rateLimiter).limit(eq(context), eq(model));
        }
    }

    @Test
    public void testHandleResponse_Model_TranslatedInterfaceIsNotCharged() {
        Model model = new Model();
        DeploymentInterface translated = new DeploymentInterface("http://translator");
        translated.setMode(InterfaceMode.TRANSLATOR);
        model.setInterfaces(Map.of(InterfaceType.OPENAI_CHAT_COMPLETIONS.getValue(), translated));
        when(context.getDeployment()).thenReturn(model);
        when(context.getUserId()).thenReturn("test-user");
        HttpServerResponse response = mock(HttpServerResponse.class);
        when(context.getResponse()).thenReturn(response);
        when(response.getStatusCode()).thenReturn(HttpStatus.OK.getCode());
        when(proxy.getLogStore()).thenReturn(logStore);
        UpstreamRoute upstreamRoute = mock(UpstreamRoute.class, RETURNS_DEEP_STUBS);
        when(context.getUpstreamRoute()).thenReturn(upstreamRoute);
        when(context.getResponseBody()).thenReturn(Buffer.buffer());
        when(proxy.getTokenStatsTracker()).thenReturn(tokenStatsTracker);
        when(context.getRequest()).thenReturn(request);
        when(request.version()).thenReturn(HttpVersion.HTTP_1_1);
        when(request.method()).thenReturn(HttpMethod.POST);
        when(request.uri()).thenReturn("/test");
        when(request.path()).thenReturn("/openai/deployments/name/chat/completions");
        when(request.headers()).thenReturn(new HeadersMultiMap());
        when(context.getProxyResponse()).thenReturn(mock(ProxyResponse.class));
        BufferingReadStream bufferingReadStream = mock(BufferingReadStream.class);

        controller.handleResponse(bufferingReadStream);

        // the translator calls Core back for the completion; that inner request carries the usage to limits
        verify(rateLimiter, never()).increase(any(), any(), any(), any(), any(), any(), any(), any());
        verify(context).setTokenUsage(any(TokenUsage.class));
        verify(logStore).save(any(AnalyticsLogContext.class));
        verify(bufferingReadStream).end(response);
    }

    @Test
    public void testHandleResponse_App() {
        Application app = new Application();
        when(context.getDeployment()).thenReturn(app);

        when(proxy.getLogStore()).thenReturn(logStore);
        UpstreamRoute upstreamRoute = mock(UpstreamRoute.class, RETURNS_DEEP_STUBS);
        when(context.getUpstreamRoute()).thenReturn(upstreamRoute);
        HttpServerResponse response = mock(HttpServerResponse.class);
        when(context.getResponse()).thenReturn(response);
        when(response.getStatusCode()).thenReturn(HttpStatus.OK.getCode());
        when(context.getResponseBody()).thenReturn(Buffer.buffer());
        when(proxy.getTokenStatsTracker()).thenReturn(tokenStatsTracker);
        when(tokenStatsTracker.getUsageStats(eq(context)))
                .thenReturn(Future.succeededFuture(new TokenStatsTracker.UsageStats(new TokenUsage(), List.of(), List.of())));
        when(context.getRequest()).thenReturn(request);
        when(request.version()).thenReturn(HttpVersion.HTTP_1_1);
        when(request.method()).thenReturn(HttpMethod.POST);
        when(request.uri()).thenReturn("/test");
        when(request.headers()).thenReturn(new HeadersMultiMap());
        when(context.getProxyResponse()).thenReturn(mock(ProxyResponse.class));
        BufferingReadStream bufferingReadStream = mock(BufferingReadStream.class);

        controller.handleResponse(bufferingReadStream);

        verify(rateLimiter, never()).increase(any(), any(), any(), any(), any(), any(), any(), any());
        verify(tokenStatsTracker).getUsageStats(eq(context));
        verify(context).setTokenUsage(any(TokenUsage.class));
        verify(context).setUsagePerModel(any());
        verify(logStore).save(any(AnalyticsLogContext.class));
        verify(tokenStatsTracker).endSpan(eq(context));
        verify(bufferingReadStream).end(response);
    }

    @Test
    public void testStreamingAssemblyRunsOnceOffEventLoop() throws Exception {
        Vertx vertx = Vertx.vertx();
        StreamAssemblyExecutor executor = new StreamAssemblyExecutor(vertx, new JsonObject());
        CountDownLatch workerStarted = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        AtomicBoolean onEventLoopThread = new AtomicBoolean(true);
        AtomicBoolean virtualThread = new AtomicBoolean(true);
        try {
            when(proxy.getStreamAssemblyExecutor()).thenReturn(executor);
            Buffer body = mock(Buffer.class);
            Buffer actualBody = Buffer.buffer("data: " + ProxyUtil.MAPPER.createObjectNode().put("id", "one") + "\n\ndata: [DONE]\n\n");
            doAnswer(invocation -> {
                onEventLoopThread.set(Context.isOnEventLoopThread());
                virtualThread.set(Thread.currentThread().isVirtual());
                workerStarted.countDown();
                if (!releaseWorker.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("worker was not released");
                }
                return actualBody.getByteBuf();
            }).when(body).getByteBuf();
            when(context.getResponseBody()).thenReturn(body);

            CompletableFuture<Future<String>> submitted = new CompletableFuture<>();
            CompletableFuture<Boolean> eventLoopProgress = new CompletableFuture<>();
            vertx.runOnContext(ignore -> {
                Future<String> first = controller.assembledChatCompletionsResponse();
                Future<String> second = controller.assembledChatCompletionsResponse();
                submitted.complete(first == second ? first : null);
                vertx.runOnContext(ignored -> eventLoopProgress.complete(true));
            });

            Future<String> future = submitted.get(10, TimeUnit.SECONDS);
            assertNotNull(future, "the pending result must be shared");
            assertTrue(workerStarted.await(10, TimeUnit.SECONDS));
            assertFalse(onEventLoopThread.get());
            assertFalse(virtualThread.get());
            assertTrue(eventLoopProgress.get(10, TimeUnit.SECONDS));
            assertFalse(future.isComplete());
            assertTrue(new AsyncTaskExecutor(vertx, new JsonObject()).submit(() -> Thread.currentThread().isVirtual())
                    .toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS));
            releaseWorker.countDown();
            String assembled = future.toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
            assertEquals("one", ProxyUtil.MAPPER.readTree(assembled).get("id").asText());
            CompletableFuture<Future<String>> cached = new CompletableFuture<>();
            vertx.runOnContext(ignore -> cached.complete(controller.assembledChatCompletionsResponse()));
            assertSame(future, cached.get(10, TimeUnit.SECONDS));
            verify(body).getByteBuf();
            verify(context).setAssembledStreamingResponse(assembled);
        } finally {
            releaseWorker.countDown();
            executor.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
            vertx.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
        }
    }

    @Test
    public void testStreamingAssemblySchedulingFailureIsShared() {
        when(proxy.getStreamAssemblyExecutor()).thenReturn(streamAssemblyExecutor);
        when(streamAssemblyExecutor.submit(any(Buffer.class), nullable(Buffer.class))).thenThrow(new IllegalStateException("worker unavailable"));
        when(context.getResponseBody()).thenReturn(Buffer.buffer("data: [DONE]"));

        Future<String> first = controller.assembledChatCompletionsResponse();
        assertTrue(first.failed());
        assertSame(first, controller.assembledChatCompletionsResponse());
        verify(streamAssemblyExecutor).submit(any(Buffer.class), nullable(Buffer.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"success", "failure", "rejected"})
    public void testStreamingFinalizesBeforeAssemblyAndSavesAnalyticsAfter(String outcome) {
        Application app = new Application();
        when(context.getDeployment()).thenReturn(app);
        when(proxy.getLogStore()).thenReturn(logStore);
        when(context.getUpstreamRoute()).thenReturn(mock(UpstreamRoute.class, RETURNS_DEEP_STUBS));
        HttpServerResponse response = mock(HttpServerResponse.class);
        when(context.getResponse()).thenReturn(response);
        when(response.getStatusCode()).thenReturn(HttpStatus.OK.getCode());
        Buffer body = Buffer.buffer("data: [DONE]\n\n");
        when(context.getResponseBody()).thenReturn(body);
        Buffer requestBody = Buffer.buffer("request");
        when(context.getRequestBody()).thenReturn(requestBody);
        AtomicBoolean secured = new AtomicBoolean(true);
        AtomicLong duration = new AtomicLong(123L);
        when(context.isAnalyticsSecured()).thenAnswer(ignored -> secured.get());
        when(context.calculateOperationDurationMs()).thenAnswer(ignored -> duration.get());
        ApiKeyData proxyKey = new ApiKeyData();
        when(context.getProxyApiKeyData()).thenReturn(proxyKey);
        when(proxy.getApiKeyStore().invalidatePerRequestApiKey(proxyKey)).thenReturn(Future.succeededFuture(true));
        when(proxy.getTokenStatsTracker()).thenReturn(tokenStatsTracker);
        when(tokenStatsTracker.getUsageStats(eq(context)))
                .thenReturn(Future.succeededFuture(new TokenStatsTracker.UsageStats(new TokenUsage(), List.of(), List.of())));
        when(context.getRequest()).thenReturn(request);
        when(request.version()).thenReturn(HttpVersion.HTTP_1_1);
        when(request.method()).thenReturn(HttpMethod.POST);
        when(request.uri()).thenReturn("/openai/deployments/app/chat/completions");
        when(request.headers()).thenReturn(new HeadersMultiMap());
        ProxyResponse proxyResponse = mock(ProxyResponse.class);
        when(proxyResponse.getHeader(HttpHeaders.CONTENT_TYPE)).thenReturn("text/event-stream");
        when(context.getProxyResponse()).thenReturn(proxyResponse);
        when(context.isStreamingRequest()).thenReturn(true);
        BufferingReadStream stream = mock(BufferingReadStream.class);
        when(stream.getContent()).thenReturn(body);
        Promise<String> assembly = Promise.promise();
        when(proxy.getStreamAssemblyExecutor()).thenReturn(streamAssemblyExecutor);
        doReturn(assembly.future()).when(streamAssemblyExecutor).submit(any(Buffer.class), nullable(Buffer.class));

        controller.handleResponse(stream);

        verify(stream).end(response);
        verify(streamAssemblyExecutor).submit(same(body), same(requestBody));
        verify(logStore, never()).save(any());
        verify(context).closeHostDelegates();
        verify(proxy.getApiKeyStore()).invalidatePerRequestApiKey(proxyKey);
        verify(tokenStatsTracker).endSpan(context);

        secured.set(false);
        duration.set(456L);

        if ("success".equals(outcome)) {
            assembly.complete("assembled");
        } else if ("rejected".equals(outcome)) {
            assembly.fail(new RejectedExecutionException("capacity exceeded"));
        } else {
            assembly.fail("worker unavailable");
        }

        ArgumentCaptor<AnalyticsLogContext> row = ArgumentCaptor.forClass(AnalyticsLogContext.class);
        verify(logStore).save(row.capture());
        assertEquals("success".equals(outcome) ? "assembled" : null, row.getValue().getAssembledStreamingResponse());
        assertTrue(row.getValue().isSecuredDeployment());
        assertEquals(123L, row.getValue().getOperationDurationMs());
    }

    /**
     * Every {@link TokenStatsTracker.AggregatedCost} collected for the current span's ancestors gets its
     * own {@code recordAggregatedCost} write, kind-agnostic - it never branches on what kind of
     * deployment an ancestor is, and it never touches {@code increase} (the caller's global/direct-cost
     * path), since the two ledgers are entirely separate.
     */
    @Test
    public void testHandleResponse_App_RecordsAggregatedCostPerAncestor() {
        Application app = new Application();
        when(context.getDeployment()).thenReturn(app);
        when(context.getUserId()).thenReturn("test-user");

        when(proxy.getRateLimiter()).thenReturn(rateLimiter);
        when(proxy.getLogStore()).thenReturn(logStore);
        UpstreamRoute upstreamRoute = mock(UpstreamRoute.class, RETURNS_DEEP_STUBS);
        when(context.getUpstreamRoute()).thenReturn(upstreamRoute);
        HttpServerResponse response = mock(HttpServerResponse.class);
        when(context.getResponse()).thenReturn(response);
        when(response.getStatusCode()).thenReturn(HttpStatus.OK.getCode());
        when(context.getResponseBody()).thenReturn(Buffer.buffer());
        when(proxy.getTokenStatsTracker()).thenReturn(tokenStatsTracker);
        List<TokenStatsTracker.AggregatedCost> aggregatedCosts = List.of(
                new TokenStatsTracker.AggregatedCost("inner-app", new BigDecimal("0.40")),
                new TokenStatsTracker.AggregatedCost("router-app", new BigDecimal("0.40")));
        when(tokenStatsTracker.getUsageStats(eq(context)))
                .thenReturn(Future.succeededFuture(new TokenStatsTracker.UsageStats(new TokenUsage(), List.of(), aggregatedCosts)));
        when(rateLimiter.recordAggregatedCost(any(), any(), any())).thenReturn(Future.succeededFuture());
        when(context.getRequest()).thenReturn(request);
        when(request.version()).thenReturn(HttpVersion.HTTP_1_1);
        when(request.method()).thenReturn(HttpMethod.POST);
        when(request.uri()).thenReturn("/test");
        when(request.headers()).thenReturn(new HeadersMultiMap());
        when(context.getProxyResponse()).thenReturn(mock(ProxyResponse.class));
        BufferingReadStream bufferingReadStream = mock(BufferingReadStream.class);

        controller.handleResponse(bufferingReadStream);

        verify(rateLimiter, never()).increase(any(), any(), any(), any(), any(), any(), any(), any());
        verify(rateLimiter).recordAggregatedCost(eq("inner-app"), any(), eq(new BigDecimal("0.40")));
        verify(rateLimiter).recordAggregatedCost(eq("router-app"), any(), eq(new BigDecimal("0.40")));
        verify(bufferingReadStream).end(response);
    }

    @Test
    public void testCustomApplication() {
        when(context.getRequest()).thenReturn(request);
        request = mock(HttpServerRequest.class, RETURNS_DEEP_STUBS);
        when(context.getRequest()).thenReturn(request);
        when(request.path()).thenReturn("/openai/deployments/applications%2Fbucket%2Fapp1/chat/completions");
        when(request.getHeader(eq(HttpHeaders.CONTENT_TYPE))).thenReturn(HEADER_CONTENT_TYPE_APPLICATION_JSON);
        Application application = new Application();
        application.setName("applications/bucket/app1");
        application.setEndpoint("http://fake.com");
        when(proxy.getTaskExecutor()).thenReturn(taskExecutor);
        when(taskExecutor.submit(any(Callable.class))).thenReturn(Future.succeededFuture(application));
        MultiMap headers = mock(MultiMap.class);
        when(request.headers()).thenReturn(headers);
        when(context.getDeployment()).thenReturn(application);
        when(proxy.getTokenStatsTracker()).thenReturn(tokenStatsTracker);
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        when(applicationSchemaService.modifyEndpointsForCustomApplication(eq(application))).thenReturn(application);
        when(proxy.getApplicationSchemaService()).thenReturn(applicationSchemaService);
        when(tokenStatsTracker.startSpan(any())).thenReturn(Future.succeededFuture());

        controller.handle("applications/bucket/app1");

        verify(tokenStatsTracker).startSpan(eq(context));
    }

    @Test
    public void testHandleProxyRequest_SetsApplicationHeaders_WhenCustomApplication() {
        Application application = new Application();
        application.setName("customApp");
        application.setApplicationTypeSchemaId(URI.create("customSchemaId"));

        Map<String, Object> customProps = new HashMap<>();
        customProps.put("serverFile", "files/public/some-path/server-file.ext");
        customProps.put("clientFile", "files/public/some-path/client-file.ext");
        application.setApplicationProperties(customProps);

        when(context.getDeployment()).thenReturn(application);

        HttpServerRequest request = mock(HttpServerRequest.class);
        when(context.getRequest()).thenReturn(request);
        when(request.headers()).thenReturn(new HeadersMultiMap());

        ProxyRequest proxyRequest = mock(ProxyRequest.class, RETURNS_DEEP_STUBS);
        MultiMap proxyHeaders = new HeadersMultiMap();
        when(proxyRequest.headers()).thenReturn(proxyHeaders);

        ApiKeyData proxyApiKeyData = new ApiKeyData();
        proxyApiKeyData.setPerRequestKey("test-key");
        when(context.getProxyApiKeyData()).thenReturn(proxyApiKeyData);

        Buffer requestBody = Buffer.buffer("{}");
        when(context.getRequestBody()).thenReturn(requestBody);
        when(proxy.getApplicationSchemaService()).thenReturn(applicationSchemaService);
        doAnswer(ans -> {
            ApplicationSchemaService.MetadataPropertiesConsumer consumer = ans.getArgument(1);
            Map<String, Object> props = Map.of("serverFile", "files/public/some-path/server-file.ext");
            consumer.accept(props, true);
            return null;
        }).when(applicationSchemaService).consumeMetadataProperties(eq(application), any(ApplicationSchemaService.MetadataPropertiesConsumer.class));

        when(request.path()).thenReturn("/openai/deployments/app1/chat/completions");
        controller.handleProxyRequest(proxyRequest);

        verify(proxyRequest).putHeader(eq(HEADER_APPLICATION_ID), eq("customApp"));

        verify(proxyRequest).putHeader(eq(HEADER_APPLICATION_PROPERTIES), eq("{\"serverFile\":\"files/public/some-path/server-file.ext\"}"));
    }

    @Test
    public void testHandleProxyRequest_DoesNotSetApplicationHeaders_WhenNotCustomApplication() {
        Model model = new Model();
        model.setName("modelName");

        when(context.getDeployment()).thenReturn(model);

        HttpServerRequest request = mock(HttpServerRequest.class);
        when(context.getRequest()).thenReturn(request);
        when(request.headers()).thenReturn(new HeadersMultiMap());

        ProxyRequest proxyRequest = mock(ProxyRequest.class, RETURNS_DEEP_STUBS);
        MultiMap proxyHeaders = new HeadersMultiMap();
        when(proxyRequest.headers()).thenReturn(proxyHeaders);

        ApiKeyData proxyApiKeyData = new ApiKeyData();
        proxyApiKeyData.setPerRequestKey("test-key");
        when(context.getProxyApiKeyData()).thenReturn(proxyApiKeyData);

        Buffer requestBody = Buffer.buffer("{}");
        when(context.getRequestBody()).thenReturn(requestBody);

        when(request.path()).thenReturn("/openai/deployments/app1/chat/completions");
        controller.handleProxyRequest(proxyRequest);

        verify(proxyRequest, never()).putHeader(eq(HEADER_APPLICATION_ID), anyString());
        verify(proxyRequest, never()).putHeader(eq(HEADER_APPLICATION_PROPERTIES), anyString());
    }

    @Test
    public void testHandleProxyRequest_SetsApplicationPropertiesHeader_WhenApplicationHasCustomSchemaIdAndCustomFields() {
        Application application = new Application();
        application.setName("customApp");
        application.setApplicationTypeSchemaId(URI.create("customSchemaId"));

        Map<String, Object> customProps = new HashMap<>();
        customProps.put("serverFile", "files/public/some-path/server-file.ext");
        customProps.put("clientFile", "files/public/some-path/client-file.ext");
        application.setApplicationProperties(customProps);

        when(context.getDeployment()).thenReturn(application);

        HttpServerRequest request = mock(HttpServerRequest.class);
        when(context.getRequest()).thenReturn(request);
        when(request.headers()).thenReturn(new HeadersMultiMap());

        ProxyRequest proxyRequest = mock(ProxyRequest.class, RETURNS_DEEP_STUBS);
        MultiMap proxyHeaders = new HeadersMultiMap();
        when(proxyRequest.headers()).thenReturn(proxyHeaders);

        ApiKeyData proxyApiKeyData = new ApiKeyData();
        proxyApiKeyData.setPerRequestKey("test-key");
        when(context.getProxyApiKeyData()).thenReturn(proxyApiKeyData);

        Buffer requestBody = Buffer.buffer("{\"custom_fields\":{\"foo\":\"bar\"}}");
        when(context.getRequestBody()).thenReturn(requestBody);
        when(proxy.getApplicationSchemaService()).thenReturn(applicationSchemaService);
        doAnswer(ans -> {
            ApplicationSchemaService.MetadataPropertiesConsumer consumer = ans.getArgument(1);
            Map<String, Object> props = Map.of("serverFile", "files/public/some-path/server-file.ext");
            consumer.accept(props, true);
            return null;
        }).when(applicationSchemaService).consumeMetadataProperties(eq(application), any(ApplicationSchemaService.MetadataPropertiesConsumer.class));

        when(request.path()).thenReturn("/openai/deployments/app1/chat/completions");
        controller.handleProxyRequest(proxyRequest);

        verify(proxyRequest).putHeader(eq(HEADER_APPLICATION_ID), eq("customApp"));

        verify(proxyRequest).putHeader(eq(HEADER_APPLICATION_PROPERTIES),
                argThat((String jsonStr) ->
                        jsonStr.contains("\"serverFile\":\"files/public/some-path/server-file.ext\"")));
    }

    @Test
    public void testHandleProxyRequest_DoesNotSetApplicationPropertiesHeader_WhenFlagIsFalse() {
        Application application = new Application();
        application.setName("customApp");
        application.setApplicationTypeSchemaId(URI.create("customSchemaId"));

        Map<String, Object> customProps = new HashMap<>();
        customProps.put("serverFile", "files/public/some-path/server-file.ext");
        customProps.put("clientFile", "files/public/some-path/client-file.ext");
        application.setApplicationProperties(customProps);

        when(context.getDeployment()).thenReturn(application);

        HttpServerRequest request = mock(HttpServerRequest.class);
        when(context.getRequest()).thenReturn(request);
        when(request.headers()).thenReturn(new HeadersMultiMap());

        ProxyRequest proxyRequest = mock(ProxyRequest.class, RETURNS_DEEP_STUBS);
        MultiMap proxyHeaders = new HeadersMultiMap();
        when(proxyRequest.headers()).thenReturn(proxyHeaders);

        ApiKeyData proxyApiKeyData = new ApiKeyData();
        proxyApiKeyData.setPerRequestKey("test-key");
        when(context.getProxyApiKeyData()).thenReturn(proxyApiKeyData);

        Buffer requestBody = Buffer.buffer("{}");
        when(context.getRequestBody()).thenReturn(requestBody);

        when(request.path()).thenReturn("/openai/deployments/app1/chat/completions");
        controller.handleProxyRequest(proxyRequest);

        verify(proxyRequest).putHeader(eq(HEADER_APPLICATION_ID), eq("customApp"));

        verify(proxyRequest, never()).putHeader(eq(HEADER_APPLICATION_PROPERTIES), anyString());
    }

    @Test
    public void testInterceptorReentryDispatchesToNextInterceptorWithoutReadingBody() throws Exception {
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setInterceptors(List.of("interceptor1", "interceptor2"));
        apiKeyData.setInterceptorIndex(0);

        when(context.getRequest()).thenReturn(request);
        when(request.getHeader(eq(HttpHeaders.CONTENT_TYPE))).thenReturn(HEADER_CONTENT_TYPE_APPLICATION_JSON);
        when(request.path()).thenReturn("/openai/deployments/interceptor/chat/completions");
        when(context.getApiKeyData()).thenReturn(apiKeyData);
        when(context.getInterceptors()).thenReturn(apiKeyData.getInterceptors());
        when(context.respond(NOT_FOUND, "Interceptor is not found")).thenReturn(Future.succeededFuture());

        controller.handle("interceptor");

        // the body is read by the interceptor controller itself, not on reentry
        verify(request, never()).body();
        // interceptor2 is not declared in the config, so reaching this response proves it was dispatched to
        verify(context).respond(NOT_FOUND, "Interceptor is not found");
    }
}
