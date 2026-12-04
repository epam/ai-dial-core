package com.epam.aidial.core.server;

import com.epam.aidial.core.credentials.service.AuthorizationHeaderProvider;
import com.epam.aidial.core.credentials.service.ResourceAuthSettingsEncryptionService;
import com.epam.aidial.core.credentials.service.ResourceAuthSettingsService;
import com.epam.aidial.core.credentials.service.ResourceCredentialsService;
import com.epam.aidial.core.server.config.ConfigStore;
import com.epam.aidial.core.server.controller.Controller;
import com.epam.aidial.core.server.controller.ControllerSelector;
import com.epam.aidial.core.server.controller.ControllerTemplate;
import com.epam.aidial.core.server.controller.HealthCheckController;
import com.epam.aidial.core.server.controller.WellKnownResourceMetadataController;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.ApiKeyValidation;
import com.epam.aidial.core.server.data.RouteTemplate;
import com.epam.aidial.core.server.limiter.RateLimiter;
import com.epam.aidial.core.server.limiter.budget.DefaultBudgetService;
import com.epam.aidial.core.server.log.LogStore;
import com.epam.aidial.core.server.mcp.McpHttpClientBuilder;
import com.epam.aidial.core.server.proxy.ProxyClient;
import com.epam.aidial.core.server.security.AccessService;
import com.epam.aidial.core.server.security.AccessTokenValidator;
import com.epam.aidial.core.server.security.ApiKeyStore;
import com.epam.aidial.core.server.security.ConfigAuthorizationService;
import com.epam.aidial.core.server.security.EncryptionService;
import com.epam.aidial.core.server.security.ExtractedClaims;
import com.epam.aidial.core.server.security.IdpNotFoundException;
import com.epam.aidial.core.server.service.AdminConsentService;
import com.epam.aidial.core.server.service.AdminSystemExportService;
import com.epam.aidial.core.server.service.AdminSystemImportService;
import com.epam.aidial.core.server.service.ApplicationSchemaService;
import com.epam.aidial.core.server.service.ApplicationService;
import com.epam.aidial.core.server.service.BackgroundJobService;
import com.epam.aidial.core.server.service.CatalogSchemaService;
import com.epam.aidial.core.server.service.ConsentService;
import com.epam.aidial.core.server.service.DeploymentService;
import com.epam.aidial.core.server.service.ExternalServiceService;
import com.epam.aidial.core.server.service.HeartbeatService;
import com.epam.aidial.core.server.service.InvitationService;
import com.epam.aidial.core.server.service.NotificationService;
import com.epam.aidial.core.server.service.OrgUnitService;
import com.epam.aidial.core.server.service.PerRequestPermissionService;
import com.epam.aidial.core.server.service.PublicationService;
import com.epam.aidial.core.server.service.ResourceOperationService;
import com.epam.aidial.core.server.service.ResponseMappingService;
import com.epam.aidial.core.server.service.ResponsesApiClient;
import com.epam.aidial.core.server.service.RuleService;
import com.epam.aidial.core.server.service.SecuredResourceService;
import com.epam.aidial.core.server.service.ShareService;
import com.epam.aidial.core.server.service.ToolSetRepairService;
import com.epam.aidial.core.server.service.ToolSetService;
import com.epam.aidial.core.server.service.UpstreamCacheService;
import com.epam.aidial.core.server.service.UserExternalServiceService;
import com.epam.aidial.core.server.service.WellKnownResourceMetadataService;
import com.epam.aidial.core.server.service.clientchannel.ClientChannelService;
import com.epam.aidial.core.server.service.codeinterpreter.CodeInterpreterService;
import com.epam.aidial.core.server.service.config.ConfigApplyService;
import com.epam.aidial.core.server.service.config.ConfigValidationService;
import com.epam.aidial.core.server.service.resource.ComplexResourceService;
import com.epam.aidial.core.server.token.TokenStatsTracker;
import com.epam.aidial.core.server.tracing.GenAiTraceAttributes;
import com.epam.aidial.core.server.tracing.TracingSettings;
import com.epam.aidial.core.server.upstream.UpstreamRouteProvider;
import com.epam.aidial.core.server.util.AuthSettingsResolver;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.blobstore.BlobStorage;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.service.LockService;
import com.epam.aidial.core.storage.service.ResourceService;
import com.epam.aidial.core.storage.tracing.BlockingCallTracer;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientOptions;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.http.HttpVersion;
import io.vertx.core.http.WebSocketClient;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.Strings;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import javax.annotation.Nullable;

@Slf4j
@Getter
@RequiredArgsConstructor
public class Proxy implements Handler<HttpServerRequest> {

    public static final String HEALTH_CHECK_PATH = "/health";
    public static final String VERSION_PATH = "/version";
    public static final String OPENAPI_PATH = "/openapi.yaml";
    public static final String HEADER_DIAL_TRACE_ID = "X-DIAL-TRACE-ID";
    public static final String HEADER_DIAL_SPAN_ID = "X-DIAL-SPAN-ID";
    /**
     * Not {@code X-DIAL-} prefixed on purpose: this is the W3C Trace Context name and renaming it would
     * make it unreadable to every standard client.
     */
    public static final String HEADER_TRACEPARENT = "traceparent";
    private static final String EXPOSED_TRACE_HEADERS =
            HEADER_TRACEPARENT + ", " + HEADER_DIAL_TRACE_ID + ", " + HEADER_DIAL_SPAN_ID;

    public static final Pattern TOOLSET_PROXY_PATTERN = RouteTemplate.TOOL_SET_MCP_PROXY.getPattern();
    public static final Pattern TOOLSET_PROXY_METADATA_PATTERN = RouteTemplate.TOOL_SET_PROXY_METADATA.getPattern();
    public static final Pattern APPLICATION_MCP_PROXY_PATTERN = RouteTemplate.APPLICATION_MCP_PROXY.getPattern();
    public static final Pattern APPLICATION_MCP_PROXY_METADATA_PATTERN = RouteTemplate.APPLICATION_MCP_PROXY_METADATA.getPattern();
    // the prefix of every Anthropic route in RouteTemplate
    private static final Pattern ANTHROPIC_PATH = Pattern.compile("^/+anthropic/");

    // All new headers should start with X-DIAL- while existing may stay untouched

    public static final String HEADER_API_KEY = "API-KEY";
    /**
     * Authentication header of the <a href="https://platform.claude.com/docs/en/api/overview#authentication">Anthropic API</a>.
     * Native Anthropic SDK clients pointed at {@code /anthropic/v1/messages} send the DIAL API key in this header
     * and cannot set {@link #HEADER_API_KEY} or {@code Authorization}. It is accepted as the DIAL key only when
     * neither of those headers is present (see {@link #extractApiKey}) and is stripped before forwarding upstream.
     */
    public static final String HEADER_X_API_KEY = "x-api-key";
    public static final String HEADER_JOB_TITLE = "X-JOB-TITLE";
    public static final String HEADER_CONVERSATION_ID = "X-CONVERSATION-ID";
    public static final String HEADER_UPSTREAM_ID = "X-UPSTREAM-ID";
    public static final String HEADER_UPSTREAM_ENDPOINT = "X-UPSTREAM-ENDPOINT";
    public static final String HEADER_UPSTREAM_KEY = "X-UPSTREAM-KEY";
    public static final String HEADER_UPSTREAM_EXTRA_DATA = "X-UPSTREAM-EXTRA-DATA";
    public static final String HEADER_UPSTREAM_ATTEMPTS = "X-UPSTREAM-ATTEMPTS";
    public static final String HEADER_CACHE_POLICY = "X-DIAL-CACHE-POLICY";
    public static final String HEADER_CACHE_BREAKPOINT_PATH = "X-DIAL-CACHE-BREAKPOINT-PATH";
    public static final String HEADER_CACHE_EXPIRE_AT = "X-DIAL-CACHE-EXPIRE-AT";
    public static final String HEADER_CACHE_EXTRA_METADATA = "X-DIAL-CACHE-EXTRA-METADATA";
    public static final String HEADER_CONTENT_TYPE_APPLICATION_JSON = "application/json";
    public static final String HEADER_CONTENT_TYPE_TEXT_EVENT_STREAM = "text/event-stream";
    public static final String HEADER_APPLICATION_PROPERTIES = "X-DIAL-APPLICATION-PROPERTIES";
    public static final String HEADER_APPLICATION_ID = "X-DIAL-APPLICATION-ID";
    public static final String HEADER_OVERRIDE_NAME = "X-DIAL-OVERRIDE-NAME";
    public static final String HEADER_CLIENT_CHANNEL_ID = "X-DIAL-CLIENT-CHANNEL-ID";
    public static final String HEADER_DEPLOYMENT_ID = "X-DIAL-DEPLOYMENT-ID";
    public static final String HEADER_DEPLOYMENT_FEATURES = "X-DIAL-DEPLOYMENT-FEATURES";
    public static final String HEADER_ROUTER = "X-DIAL-ROUTER";
    public static final String HEADER_API = "X-DIAL-API";
    public static final String HEADER_ROUTER_ATTEMPTS = "X-DIAL-ROUTER-ATTEMPTS";
    public static final String HEADER_ROUTER_NOTICE = "X-DIAL-ROUTER-NOTICE";
    // Core's own mark of a refusal, from an alias's target pass to its alias pass; on the Responses routes never relayed
    // from outside Core
    public static final String HEADER_DIAL_REFUSAL = "X-DIAL-REFUSAL";
    // the budget instance that pays a JWT caller's calls, <costObject>/<id>, and the cost object that scopes them where
    // the identity provider has no costObjectPath; read on the root request only
    public static final String HEADER_DIAL_BUDGET = "X-DIAL-BUDGET";
    public static final String HEADER_DIAL_COST_OBJECT = "X-DIAL-COST-OBJECT";

    public static final Set<HttpMethod> ALLOWED_HTTP_METHODS = Set.of(HttpMethod.GET, HttpMethod.POST, HttpMethod.PUT,
            HttpMethod.DELETE, HttpMethod.HEAD, HttpMethod.PATCH);

    private final Vertx vertx;
    private final HttpClientOptions clientOptions;
    private final ApiKeyValidation apiKeyValidation;
    private final HttpClient client;
    private final WebSocketClient webSocketClient;
    private final ConfigStore configStore;
    private final LogStore logStore;
    private final RateLimiter rateLimiter;
    private final UpstreamRouteProvider upstreamRouteProvider;
    private final AccessTokenValidator tokenValidator;
    private final BlobStorage storage;
    private final EncryptionService encryptionService;
    private final ApiKeyStore apiKeyStore;
    private final TokenStatsTracker tokenStatsTracker;
    private final ResourceService resourceService;
    private final InvitationService invitationService;
    private final ShareService shareService;
    private final PublicationService publicationService;
    private final AccessService accessService;
    private final LockService lockService;
    private final ResourceOperationService resourceOperationService;
    private final RuleService ruleService;
    private final NotificationService notificationService;
    private final ApplicationService applicationService;
    private final ExternalServiceService externalServiceService;
    private final UserExternalServiceService userExternalServiceService;
    private final CodeInterpreterService codeInterpreterService;
    private final HeartbeatService heartbeatService;
    private final UpstreamCacheService upstreamCacheService;
    private final ConsentService consentService;
    private final AdminConsentService adminConsentService;
    private final DeploymentService deploymentService;
    private final HealthCheckController healthCheckController;
    private final WellKnownResourceMetadataService resourceMetadataService;
    private final WellKnownResourceMetadataController resourceMetadataController;
    private final ToolSetService toolSetService;
    private final SecuredResourceService securedResourceService;
    private final McpHttpClientBuilder mcpHttpClientBuilder;
    private final ToolSetRepairService toolSetRepairService;
    private final ApplicationSchemaService applicationSchemaService;
    private final CatalogSchemaService catalogSchemaService;
    private final AuthorizationHeaderProvider authorizationHeaderProvider;
    private final ResourceAuthSettingsService resourceAuthSettingsService;
    private final ResourceCredentialsService resourceCredentialsService;
    private final PerRequestPermissionService perRequestPermissionService;
    private final ResourceAuthSettingsEncryptionService resourceAuthSettingsEncryptionService;
    private final AuthSettingsResolver authSettingsResolver;
    private final ClientChannelService clientChannelService;
    private final AsyncTaskExecutor taskExecutor;
    private final String version;
    private final Boolean printAuthorizationHeader;
    private final ResponseMappingService responseMappingService;
    private final ComplexResourceService complexResourceService;
    private final BackgroundJobService backgroundJobService;
    private final ResponsesApiClient responsesApiClient;
    // Generates the unique portion of a DIAL response ID
    private final Supplier<String> generator;
    private final ConfigAuthorizationService configAuthService;
    private final ConfigApplyService configApplyService;
    private final ConfigValidationService configValidationService;
    private final TracingSettings tracingSettings;
    private final BlockingCallTracer blockingCallTracer;
    private final AdminSystemExportService adminSystemExportService;
    private final AdminSystemExportService.Settings adminSystemExportSettings;
    private final OrgUnitService orgUnitService;
    private final AdminSystemImportService adminSystemImportService;
    private final AdminSystemImportService.Settings adminSystemImportSettings;
    private final ProxyClient proxyClient;
    private final DefaultBudgetService defaultBudgetService;
    // null, 0 or less: no limit; boxed, so Mockito's @InjectMocks in ProxyTest can pass null
    private final Integer maxInFlightRequests;
    @Getter(AccessLevel.NONE)
    private final AtomicInteger inFlightRequests = new AtomicInteger();
    private static final Runnable NOT_COUNTED = () -> { };

    @Override
    public void handle(HttpServerRequest request) {
        try {
            handleRequest(request);
        } catch (Throwable e) {
            handleError(e, request);
        }
    }

    public void handleError(Throwable error, HttpServerRequest request) {
        if (!request.response().ended()) {
            HttpStatus status;
            String message;
            Map<String, String> headers;

            if (error instanceof HttpException e) {
                status = e.getStatus();
                message = e.getMessage();
                headers = e.getHeaders();
            } else {
                status = HttpStatus.INTERNAL_SERVER_ERROR;
                message = null;
                headers = Map.of();
            }

            respond(request, status, message, headers);

            if (!(error instanceof HttpException)) {
                log.error("Can't handle request", error);
            }
        }
    }

    /**
     * Called when proxy received the request headers from a client.
     */
    private void handleRequest(HttpServerRequest request) {
        enableCors(request);
        // before the short-circuits below: /health, /version, MCP metadata, OPTIONS and the early
        // rejections are responses too, and the error ones are exactly where a client needs the id
        SpanContext spanContext = Span.current().getSpanContext();
        if (tracingSettings.responseTraceHeaders()) {
            putTraceHeaders(request.response(), spanContext);
        }

        if (request.version() != HttpVersion.HTTP_1_1) {
            respond(request, HttpStatus.HTTP_VERSION_NOT_SUPPORTED);
            return;
        }

        HttpMethod requestMethod = request.method();
        if (requestMethod == HttpMethod.OPTIONS) {
            // Allow OPTIONS request caching by browser
            request.response().putHeader(HttpHeaders.ACCESS_CONTROL_MAX_AGE, "86400");
            respond(request, HttpStatus.OK);
            return;
        }

        if (!ALLOWED_HTTP_METHODS.contains(requestMethod)) {
            respond(request, HttpStatus.METHOD_NOT_ALLOWED);
            return;
        }

        String contentType = request.getHeader(HttpHeaders.CONTENT_TYPE);
        int contentLength = ProxyUtil.contentLength(request, 1024);
        if (contentType != null && contentType.startsWith("multipart/form-data")) {
            if (contentLength > storage.getMaxUploadedFileSize()) {
                rejectTooLarge(request, spanContext, contentLength, storage.getMaxUploadedFileSize());
                return;
            }
        } else if (!isSystemImport(request)) {
            // not only the case, Content-Length can be missing when Transfer-Encoding: chunked
            if (contentLength > resourceService.getMaxSize()) {
                rejectTooLarge(request, spanContext, contentLength, resourceService.getMaxSize());
                return;
            }
        }

        String path = URLDecoder.decode(request.path(), StandardCharsets.UTF_8);
        if (request.method() == HttpMethod.GET && path.equals(HEALTH_CHECK_PATH)) {
            healthCheckController.handle(request);
            return;
        }

        if (request.method() == HttpMethod.GET && path.equals(VERSION_PATH)) {
            respond(request, HttpStatus.OK, version);
            return;
        }

        if (request.method() == HttpMethod.GET && path.equals(OPENAPI_PATH)) {
            String spec = OpenApiSpec.get();
            if (spec == null) {
                respond(request, HttpStatus.NOT_FOUND, "OpenAPI specification is not available");
            } else {
                respond(request, HttpStatus.OK, spec, Map.of(
                        HttpHeaders.CONTENT_TYPE.toString(), "application/yaml; charset=utf-8",
                        HttpHeaders.CACHE_CONTROL.toString(), "public, max-age=300"));
            }
            return;
        }

        if (request.method() == HttpMethod.GET && isMcpResourceMetadataPath(request.path())) {
            resourceMetadataController.handle(request);
            return;
        }

        String traceId = spanContext.getTraceId();
        String spanId = spanContext.getSpanId();
        String traceFlags = spanContext.getTraceFlags().asHex();

        request.pause();
        Future<AuthorizationResult> authorizationResultFuture = authorizeRequest(request);
        authorizationResultFuture.compose(result -> processAuthorizationResult(result.extractedClaims, request, result.apiKeyData, traceId, spanId, traceFlags))
                .onFailure(error -> handleError(error, request))
                .onComplete(ignore -> request.resume());
    }

    /**
     * Counts the request against {@code maxInFlightRequests} until its response ends or its connection closes,
     * so a pod past its limit rejects new work before reading its body instead of queueing it in heap.
     * A per-request key belongs to a request admitted earlier (an interceptor, application or background poll
     * calling back), so its calls are not counted: rejecting them would fail work already in progress.
     * An upgraded WebSocket and an open subscription never end their response, so their handlers give the slot back.
     *
     * @return what gives the slot back, which runs at most once; {@code null} when the request is over the limit
     */
    @Nullable
    private Runnable admit(HttpServerRequest request, ApiKeyData apiKeyData) {
        if (maxInFlightRequests == null || maxInFlightRequests <= 0 || apiKeyData.getPerRequestKey() != null) {
            return NOT_COUNTED;
        }
        if (inFlightRequests.getAndUpdate(count -> count < maxInFlightRequests ? count + 1 : count) >= maxInFlightRequests) {
            return null;
        }
        AtomicBoolean released = new AtomicBoolean();
        Runnable release = () -> {
            if (released.compareAndSet(false, true)) {
                inFlightRequests.decrementAndGet();
            }
        };
        request.response().endHandler(ignore -> release.run());
        // reset() and close() skip the endHandler but close the connection, which on HTTP/1.1 serves one request at a time
        request.connection().closeHandler(ignore -> release.run());
        // the client may have left during authorization, and neither handler fires after a close
        if (request.response().closed()) {
            release.run();
        }
        return release;
    }

    /**
     * The method authorizes HTTP request by user access token or (and) API key.
     *
     * <p>
     * There are four possible use cases:
     *     <ol>
     *     <li>Both API key and access token are missed</li>
     *     <li>Both API key and access token are provided</li>
     *     <li>Just API key is provided</li>
     *     <li>Just access token is provided</li>
     *     </ol>
     *     The 1st use case has two sub-cases:
     *     <ol>
     *     <li>Path matches {@link Proxy#TOOLSET_PROXY_PATTERN} and request method is GET or POST.
     *     The response includes {@code WWW-Authenticate} header with resource metadata</li>
     *     <li>Other cases. The request is rejected with 401</li>
     *     </ol>
     *     The 2nd use case has two sub-cases:
     *     <ol>
     *     <li>API key is equal to access token. The credentials could be either access token or API key</li>
     *     <li>API key is not equal to access token. It could be per-request API key sent by an interceptor</li>
     *     </ol>
     * </p>
     *
     * @param request HTTP request
     * @return the future of {@link AuthorizationResult}
     */
    private Future<AuthorizationResult> authorizeRequest(HttpServerRequest request) {
        String apiKey = extractApiKey(request);
        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (Boolean.TRUE.equals(printAuthorizationHeader)) {
            log.debug("Authorization header: {}", authorization);
        }

        String clientIpAddress = ProxyUtil.getClientIpAddress(request, apiKeyValidation.getProxyCount());
        if (apiKey == null && authorization == null) {
            Map<String, String> headers = Map.of();
            if ((request.method() == HttpMethod.GET || request.method() == HttpMethod.POST) && isMcpResourcePath(request.path())) {
                headers = resourceMetadataService.resolveResourceMetadataPath(request)
                        .map(path -> Map.of("WWW-Authenticate", "Bearer resource_metadata=\"" + path + "\""))
                        .orElse(Map.of());
            }
            return Future.failedFuture(new HttpException(HttpStatus.UNAUTHORIZED, "At least API-KEY or Authorization header must be provided", headers));
        }

        if (apiKey != null && authorization == null) {
            return apiKeyStore.getApiKeyData(apiKey, clientIpAddress)
                    .map(apiKeyData -> new AuthorizationResult(apiKeyData, null));
        }

        if (apiKey == null) {
            return tokenValidator.extractClaims(authorization)
                    .compose(extractedClaims -> Future.succeededFuture(new AuthorizationResult(new ApiKeyData(), extractedClaims)))
                    .transform(result -> {
                        if (result.failed()) {
                            if (Strings.CI.startsWith(authorization, "bearer ")
                                    && result.cause() instanceof IdpNotFoundException) {
                                // IdpNotFoundException indicates that JWT parsing failed and none of the IdP checks succeeded.
                                // OpenAI's Responses API uses the Authorization header to send the API key.
                                String token = AccessTokenValidator.extractTokenFromHeader(authorization);
                                return apiKeyStore.getApiKeyData(token, clientIpAddress)
                                        .map(apiKeyData -> new AuthorizationResult(apiKeyData, null))
                                        .onFailure(error -> log.debug("Fallback to api key verification failed", error));
                            }
                            log.debug("Can't extract claims from authorization header", result.cause());
                            return Future.failedFuture(result.cause());
                        }
                        return Future.succeededFuture(result.result());
                    })
                    .recover(ignore -> Future.failedFuture(new HttpException(HttpStatus.UNAUTHORIZED, "Bad Authorization header")));
        }

        // see https://github.com/epam/ai-dial-core/issues/675
        if ("Bearer".equalsIgnoreCase(authorization.trim())) {
            return apiKeyStore.getApiKeyData(apiKey, clientIpAddress)
                    .map(apiKeyData -> new AuthorizationResult(apiKeyData, null));
        }

        if (apiKey.equals(AccessTokenValidator.extractTokenFromHeader(authorization))) {
            // we don't know exactly what kind of credentials a client provided to us.
            // we try if it's access token the first and then API key
            return tokenValidator.extractClaims(authorization)
                    .compose(claims -> Future.succeededFuture(new AuthorizationResult(new ApiKeyData(), claims)),
                            error -> apiKeyStore.getApiKeyData(apiKey, clientIpAddress)
                                    .map(apiKeyData -> new AuthorizationResult(apiKeyData, null)));
        }
        // assume authentication is done by per-request key
        return apiKeyStore.getApiKeyData(apiKey, clientIpAddress)
                .compose(apiKeyData -> {
                    // allow authentication by per-request key and accept authorization header
                    if (apiKeyData.getPerRequestKey() != null) {
                        return Future.succeededFuture(new AuthorizationResult(apiKeyData, null));
                    } else {
                        return Future.failedFuture(new HttpException(HttpStatus.BAD_REQUEST, "Provided API key is not per request key"));
                    }
                });

    }

    /**
     * Extracts the DIAL API key from the request. The key is taken from the {@link #HEADER_API_KEY} header;
     * when neither it nor {@code Authorization} is present, falls back to {@link #HEADER_X_API_KEY} — the header
     * native Anthropic SDK clients send their credentials in — so existing authentication flows are unaffected.
     *
     * @param request HTTP request
     * @return the API key or {@code null} if the request carries none
     */
    @Nullable
    private static String extractApiKey(HttpServerRequest request) {
        String apiKey = request.headers().get(HEADER_API_KEY);
        if (apiKey == null && request.getHeader(HttpHeaders.AUTHORIZATION) == null) {
            return request.headers().get(HEADER_X_API_KEY);
        }
        return apiKey;
    }

    /**
     * Core's own trace ids, as the W3C {@code traceparent} plus the DIAL-specific pair kept for existing
     * consumers. Exposed through CORS, or a browser client - the reason issue #1253 exists - cannot read them.
     */
    private static void putTraceHeaders(HttpServerResponse response, SpanContext spanContext) {
        if (!spanContext.isValid()) {
            // no SDK attached: the ids are all-zeros, and a traceparent built from them is malformed
            return;
        }
        response.putHeader(HEADER_TRACEPARENT, "00-%s-%s-%s".formatted(
                spanContext.getTraceId(), spanContext.getSpanId(), spanContext.getTraceFlags().asHex()));
        response.putHeader(HEADER_DIAL_TRACE_ID, spanContext.getTraceId());
        response.putHeader(HEADER_DIAL_SPAN_ID, spanContext.getSpanId());
        response.putHeader(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, EXPOSED_TRACE_HEADERS);
    }

    private static void enableCors(HttpServerRequest request) {
        HttpServerResponse response = request.response();
        response.putHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "*");

        String requestMethod = request.getHeader(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD);
        if (requestMethod != null) {
            response.putHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, requestMethod);
        }
        String requestHeaders = request.getHeader(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS);
        if (requestHeaders != null) {
            response.putHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, requestHeaders);
        }
    }

    private record AuthorizationResult(ApiKeyData apiKeyData, ExtractedClaims extractedClaims) {

    }

    @SneakyThrows
    private Future<?> processAuthorizationResult(ExtractedClaims extractedClaims,
                                                 HttpServerRequest request, ApiKeyData apiKeyData,
                                                 String traceId, String spanId, String traceFlags) {
        Runnable releaseInFlightSlot = admit(request, apiKeyData);
        if (releaseInFlightSlot == null) {
            return Future.failedFuture(new HttpException(HttpStatus.SERVICE_UNAVAILABLE, "Too many requests in progress, retry later",
                    Map.of(HttpHeaders.RETRY_AFTER.toString(), "1")));
        }
        Future<?> future;
        try {
            ProxyContext context = new ProxyContext(this, request, apiKeyData, extractedClaims, traceId, spanId, traceFlags);
            context.setReleaseInFlightSlot(releaseInFlightSlot);
            future = dispatch(context);
        } catch (Exception t) {
            future = Future.failedFuture(t);
        }
        return future;
    }

    /**
     * Serves an authenticated pass: the controller of the request's method and path handles it. A child pass of an
     * origin plugin's in-process call, or the in-process target pass of an alias call, starts here too.
     */
    @SneakyThrows
    public Future<?> dispatch(ProxyContext context) {
        GenAiTraceAttributes.initialize(context);
        ContextManager.setProxyContext(context);
        ControllerTemplate controllerTemplate = ControllerSelector.select(context.getRequest());
        Controller controller = controllerTemplate.build(this, context);
        return controller.handle();
    }

    /**
     * Answers a body over the size limit. No ProxyContext exists yet, so the log line carries the trace id itself. On
     * the Anthropic routes the body starts with "prompt is too long", the phrase on which Claude Code compacts the
     * conversation and sends the turn again.
     */
    private void rejectTooLarge(HttpServerRequest request, SpanContext spanContext, int contentLength, long limit) {
        String path = request.path();
        log.warn("Request body is too large: {} {}, Content-Length {} > {} maximum{}", request.method(), path, contentLength, limit,
                spanContext.isValid() ? ", trace id " + spanContext.getTraceId() : "");
        String body = path != null && ANTHROPIC_PATH.matcher(path).lookingAt()
                ? "prompt is too long: request body %d bytes > %d maximum".formatted(contentLength, limit)
                : "Request body is too large";
        respond(request, HttpStatus.REQUEST_ENTITY_TOO_LARGE, body);
    }

    private void respond(HttpServerRequest request, HttpStatus status) {
        respond(request, status, null);
    }

    private void respond(HttpServerRequest request, HttpStatus status, String body) {
        request.response().setStatusCode(status.getCode()).end(body == null ? "" : body);
    }

    private void respond(HttpServerRequest request, HttpStatus status, String body, Map<String, String> headers) {
        headers.forEach(request.response()::putHeader);
        respond(request, status, body);
    }

    private static boolean isMcpResourcePath(String path) {
        return TOOLSET_PROXY_PATTERN.matcher(path).matches()
                || APPLICATION_MCP_PROXY_PATTERN.matcher(path).matches();
    }

    private static boolean isMcpResourceMetadataPath(String path) {
        return TOOLSET_PROXY_METADATA_PATTERN.matcher(path).matches()
                || APPLICATION_MCP_PROXY_METADATA_PATTERN.matcher(path).matches();
    }

    private static boolean isSystemImport(HttpServerRequest request) {
        String path = request.path();
        return request.method() == HttpMethod.POST && path != null && RouteTemplate.ADMIN_SYSTEM_IMPORT.matches(path);
    }
}
