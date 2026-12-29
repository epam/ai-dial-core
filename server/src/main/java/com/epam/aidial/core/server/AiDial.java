package com.epam.aidial.core.server;

import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.credentials.data.configuration.EncryptionSettings;
import com.epam.aidial.core.credentials.data.configuration.KmsSettings;
import com.epam.aidial.core.credentials.data.credentials.BucketInfo;
import com.epam.aidial.core.credentials.encryption.ContentEncryptionKeyGenerator;
import com.epam.aidial.core.credentials.encryption.ContentEncryptionKeyManager;
import com.epam.aidial.core.credentials.encryption.ContentEncryptionKeyManagerFactory;
import com.epam.aidial.core.credentials.encryption.ContentEncryptionKeyService;
import com.epam.aidial.core.credentials.encryption.CredentialEncryptionService;
import com.epam.aidial.core.credentials.encryption.DataEncryptionService;
import com.epam.aidial.core.credentials.factory.ResourceCredentialsFactoryProvider;
import com.epam.aidial.core.credentials.keymanagement.KeyManagementService;
import com.epam.aidial.core.credentials.keymanagement.KeyManagementServiceFactory;
import com.epam.aidial.core.credentials.service.AuthorizationHeaderProvider;
import com.epam.aidial.core.credentials.service.ResourceAuthSettingsEncryptionService;
import com.epam.aidial.core.credentials.service.ResourceAuthSettingsService;
import com.epam.aidial.core.credentials.service.ResourceAuthorizationClient;
import com.epam.aidial.core.credentials.service.ResourceCredentialsService;
import com.epam.aidial.core.credentials.service.TokenService;
import com.epam.aidial.core.credentials.service.metadata.AuthorizationChallengeProvider;
import com.epam.aidial.core.credentials.service.metadata.AuthorizationServerMetadataService;
import com.epam.aidial.core.credentials.service.metadata.HttpHeadersHandler;
import com.epam.aidial.core.credentials.service.metadata.ProtectedResourceMetadataService;
import com.epam.aidial.core.credentials.service.registration.ResourceRegistrationService;
import com.epam.aidial.core.credentials.service.token.TokenRefreshStrategyFactory;
import com.epam.aidial.core.credentials.util.TimeProvider;
import com.epam.aidial.core.credentials.validation.AuthSettingsValidatorFactory;
import com.epam.aidial.core.credentials.validation.AuthorizationServerMetadataValidator;
import com.epam.aidial.core.credentials.validation.ProtectedResourceMetadataValidator;
import com.epam.aidial.core.server.alias.AliasService;
import com.epam.aidial.core.server.config.FileConfigStore;
import com.epam.aidial.core.server.config.MergedConfigStore;
import com.epam.aidial.core.server.config.PathNormalizerSpanProcessor;
import com.epam.aidial.core.server.config.PlatformEntityLocationStrategy;
import com.epam.aidial.core.server.config.RouteNormalizingMeterFilter;
import com.epam.aidial.core.server.config.SecretFieldProcessor;
import com.epam.aidial.core.server.controller.HealthCheckController;
import com.epam.aidial.core.server.controller.WellKnownResourceMetadataController;
import com.epam.aidial.core.server.data.ApiKeyValidation;
import com.epam.aidial.core.server.http.HttpProxySelector;
import com.epam.aidial.core.server.limiter.RateLimiter;
import com.epam.aidial.core.server.limiter.budget.BudgetCounterSweepService;
import com.epam.aidial.core.server.limiter.budget.DefaultBudgetService;
import com.epam.aidial.core.server.log.AnalyticsSettings;
import com.epam.aidial.core.server.log.GfLogStore;
import com.epam.aidial.core.server.log.LogStore;
import com.epam.aidial.core.server.log.RequestLogRecordProcessor;
import com.epam.aidial.core.server.log.StreamAssemblyExecutor;
import com.epam.aidial.core.server.mcp.McpAuthorizationChallengeProvider;
import com.epam.aidial.core.server.mcp.McpHttpClientBuilder;
import com.epam.aidial.core.server.plugin.PluginManager;
import com.epam.aidial.core.server.plugin.PluginRegistry;
import com.epam.aidial.core.server.proxy.ProxyClient;
import com.epam.aidial.core.server.security.AccessService;
import com.epam.aidial.core.server.security.AccessTokenValidator;
import com.epam.aidial.core.server.security.AdminRoleAuthorizationService;
import com.epam.aidial.core.server.security.ApiKeyStore;
import com.epam.aidial.core.server.security.ConfigAuthorizationService;
import com.epam.aidial.core.server.security.EncryptionService;
import com.epam.aidial.core.server.service.AdminConsentService;
import com.epam.aidial.core.server.service.AdminSystemExportService;
import com.epam.aidial.core.server.service.AdminSystemImportService;
import com.epam.aidial.core.server.service.AdminSystemImportValidationService;
import com.epam.aidial.core.server.service.ApplicationOperatorService;
import com.epam.aidial.core.server.service.ApplicationSchemaService;
import com.epam.aidial.core.server.service.ApplicationService;
import com.epam.aidial.core.server.service.BackgroundJobService;
import com.epam.aidial.core.server.service.BackgroundJobService.Settings;
import com.epam.aidial.core.server.service.CatalogSchemaService;
import com.epam.aidial.core.server.service.ConsentService;
import com.epam.aidial.core.server.service.DeploymentService;
import com.epam.aidial.core.server.service.ExternalServiceService;
import com.epam.aidial.core.server.service.HeartbeatService;
import com.epam.aidial.core.server.service.InvitationService;
import com.epam.aidial.core.server.service.NotificationService;
import com.epam.aidial.core.server.service.OrgUnitApprovals;
import com.epam.aidial.core.server.service.OrgUnitGrants;
import com.epam.aidial.core.server.service.OrgUnitLookup;
import com.epam.aidial.core.server.service.OrgUnitService;
import com.epam.aidial.core.server.service.OrgUnitSettings;
import com.epam.aidial.core.server.service.PerRequestPermissionService;
import com.epam.aidial.core.server.service.PublicationService;
import com.epam.aidial.core.server.service.PublicationUtil;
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
import com.epam.aidial.core.server.service.UserResourceConsentService;
import com.epam.aidial.core.server.service.VertxTimerService;
import com.epam.aidial.core.server.service.WellKnownResourceMetadataService;
import com.epam.aidial.core.server.service.clientchannel.ClientChannelService;
import com.epam.aidial.core.server.service.codeinterpreter.CodeInterpreterService;
import com.epam.aidial.core.server.service.config.ConfigApplyService;
import com.epam.aidial.core.server.service.config.ConfigValidationService;
import com.epam.aidial.core.server.service.dependency.DependencyListSettings;
import com.epam.aidial.core.server.service.resource.ComplexResourceService;
import com.epam.aidial.core.server.service.resource.ComplexResourceSweepService;
import com.epam.aidial.core.server.token.TokenStatsTracker;
import com.epam.aidial.core.server.tracing.BackgroundOperationTracer;
import com.epam.aidial.core.server.tracing.DialTracingFactory;
import com.epam.aidial.core.server.tracing.TracingSettings;
import com.epam.aidial.core.server.upstream.UpstreamRouteProvider;
import com.epam.aidial.core.server.util.AuthSettingsResolver;
import com.epam.aidial.core.server.util.CoreVersion;
import com.epam.aidial.core.server.util.ProxySettings;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.blobstore.BlobStorage;
import com.epam.aidial.core.storage.blobstore.Storage;
import com.epam.aidial.core.storage.cache.CacheClientFactory;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.LockService;
import com.epam.aidial.core.storage.service.ResourceService;
import com.epam.aidial.core.storage.service.TempFolderCleaner;
import com.epam.aidial.core.storage.service.TimerService;
import com.epam.aidial.core.storage.tracing.BlockingCallTracer;
import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.annotations.VisibleForTesting;
import io.micrometer.core.instrument.Clock;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.binder.netty4.NettyEventExecutorMetrics;
import io.micrometer.prometheus.PrometheusConfig;
import io.micrometer.prometheus.PrometheusMeterRegistry;
import io.micrometer.registry.otlp.OtlpMeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender;
import io.opentelemetry.sdk.autoconfigure.AutoConfiguredOpenTelemetrySdk;
import io.vertx.config.spi.utils.JsonObjectHelper;
import io.vertx.core.AbstractVerticle;
import io.vertx.core.DeploymentOptions;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.VertxOptions;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientOptions;
import io.vertx.core.http.HttpServerOptions;
import io.vertx.core.http.WebSocketClient;
import io.vertx.core.http.WebSocketClientOptions;
import io.vertx.core.json.Json;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.core.metrics.MetricsOptions;
import io.vertx.core.net.ProxyOptions;
import io.vertx.micrometer.MicrometerMetricsOptions;
import io.vertx.tracing.opentelemetry.OpenTelemetryOptions;
import lombok.Getter;
import lombok.Setter;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RedissonClient;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

@Slf4j
@Setter
@Getter
public class AiDial {

    private static final Set<String> NON_PRINTABLE_SETTINGS = Set.of("secret", "password", "key", "credential", "identity");
    private JsonObject settings;
    private Vertx vertx;
    private String serverDeploymentId;
    // written by every instance from its own event loop (the same value: the port is fixed or shared), read after open() returns
    private volatile int serverPort;
    private HttpClient client;
    private WebSocketClient webSocketClient;
    private PluginManager pluginManager;
    private StreamAssemblyExecutor streamAssemblyExecutor;

    private RedissonClient redis;
    private Proxy proxy;

    private PrometheusMeterRegistry prometheusRegistry;
    private OtlpMeterRegistry otlpRegistry;

    private AccessTokenValidator accessTokenValidator;

    private BlobStorage storage;
    private ResourceService resourceService;
    private ComplexResourceSweepService complexResourceSweepService;
    private BudgetCounterSweepService budgetCounterSweepService;
    private TimerService.Timer systemImportStagingCleanupTimer;
    private McpHttpClientBuilder mcpHttpClientBuilder;
    private McpHttpClientBuilder discoveryMcpHttpClientBuilder;
    private EncryptionService encryptionService;

    private LongSupplier clock = System::currentTimeMillis;
    private Supplier<String> generator = () -> UUID.randomUUID().toString().replace("-", "");

    @VisibleForTesting
    void start() throws Exception {
        System.setProperty("io.opentelemetry.context.contextStorageProvider", "io.vertx.tracing.opentelemetry.VertxContextStorageProvider");
        try {
            settings = (settings == null) ? settings() : settings;
            printSettings(settings);
            JsonObject serverSettings = settings("server");
            int serverInstances = serverSettings.getInteger("instances", 1);
            if (serverInstances < 1) {
                throw new IllegalArgumentException("server.instances must be positive, but got: " + serverInstances);
            }
            if (serverInstances > 1 && serverSettings.getInteger("port", HttpServerOptions.DEFAULT_PORT) == 0) {
                throw new IllegalArgumentException("server.port 0 gives each of the " + serverInstances
                        + " server instances its own random port; use a fixed port, or -1 for one random port shared by all instances");
            }
            ProxyUtil.init(ProxySettings.from(settings("proxy")));
            VertxOptions vertxOptions = new VertxOptions(settings("vertx"));
            if (serverInstances > vertxOptions.getEventLoopPoolSize()) {
                log.warn("server.instances {} exceeds vertx.eventLoopPoolSize {}: instances share event loops",
                        serverInstances, vertxOptions.getEventLoopPoolSize());
            }
            setupMetrics(vertxOptions);
            BlockingCallTracer blockingCallTracer = new BlockingCallTracer(setupTracing(vertxOptions));

            vertx = Vertx.vertx(vertxOptions);
            vertx.exceptionHandler(new UnhandledExceptionHandler());
            BackgroundOperationTracer backgroundTracer = new BackgroundOperationTracer(vertx);
            // bound to the registries, not the global composite: it would keep the gauges of the first vertx after a restart
            NettyEventExecutorMetrics eventLoopMetrics = new NettyEventExecutorMetrics(vertx.nettyEventLoopGroup());
            if (prometheusRegistry != null) {
                eventLoopMetrics.bindTo(prometheusRegistry);
            }
            if (otlpRegistry != null) {
                eventLoopMetrics.bindTo(otlpRegistry);
            }
            HttpClientOptions clientOptions = new HttpClientOptions(settings("client"));
            // upstream bodies (including SSE streams) are parsed/proxied, so they must be decoded
            clientOptions.setDecompressionSupported(true);
            HttpProxySelector httpProxySelector = createHttpProxySelector(clientOptions);
            client = vertx.createHttpClient(clientOptions);
            WebSocketClientOptions webSocketClientOptions = new WebSocketClientOptions(settings("webSocketClient"));
            webSocketClient = vertx.createWebSocketClient(webSocketClientOptions);

            AsyncTaskExecutor taskExecutor = new AsyncTaskExecutor(vertx, settings("asyncTaskExecutor"));
            streamAssemblyExecutor = new StreamAssemblyExecutor(vertx, settings("streamAssembly"));

            if (accessTokenValidator == null) {
                String claimsLogLevel = settings.getString("claimsLogLevel", "DEBUG");
                accessTokenValidator = new AccessTokenValidator(settings("identityProviders"), vertx, taskExecutor, client, clientOptions, claimsLogLevel, blockingCallTracer);
            }

            if (storage == null) {
                Storage storageConfig = Json.decodeValue(settings("storage").toBuffer(), Storage.class);
                storage = new BlobStorage(storageConfig, blockingCallTracer);
            }
            encryptionService = new EncryptionService(settings("encryption"));

            redis = CacheClientFactory.create(toJsonNode(settings("redis")));

            LockService lockService = new LockService(redis, storage.getPrefix());
            TimerService timerService = new VertxTimerService(vertx, taskExecutor);
            ResourceService.Settings resourceServiceSettings = getResourceSettings();
            String podId = UUID.randomUUID().toString();
            resourceService = new ResourceService(
                    timerService, redis, storage, lockService, resourceServiceSettings, storage.getPrefix(), () -> podId, blockingCallTracer);
            InvitationService invitationService = new InvitationService(resourceService, encryptionService, settings("invitations"));
            ApiKeyStore apiKeyStore = new ApiKeyStore(taskExecutor, redis, storage.getPrefix(), settings("perRequestApiKey"), blockingCallTracer);
            KmsSettings kmsSettings = readKmsSettings();
            KeyManagementService keyManagementService = KeyManagementServiceFactory.create(kmsSettings, blockingCallTracer);
            ContentEncryptionKeyService contentEncryptionKeyService = getContentEncryptionKeyService(keyManagementService, kmsSettings);
            CredentialEncryptionService credentialEncryptionService = getCredentialEncryptionService(contentEncryptionKeyService);
            SecretFieldProcessor secretFieldProcessor = new SecretFieldProcessor(
                    credentialEncryptionService,
                    new BucketInfo(ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION));

            // Hoisted ahead of MergedConfigStore construction: platform-bucket application/toolset
            // materialization (MergedConfigStore.rebuild's MANAGED_TYPES loop) needs
            // externalServiceService/resourceAuthSettingsEncryptionService to decrypt secrets read
            // from blob storage. Neither this block nor its transitive dependencies reference
            // configStore/mergedConfigStore, so hoisting is safe; ApplicationSchemaService/
            // CatalogSchemaService below (which DO depend on configStore) stay after it.
            TimeProvider timeProvider = new TimeProvider();
            TokenRefreshStrategyFactory tokenRefreshStrategyFactory = new TokenRefreshStrategyFactory(timeProvider);
            ResourceAuthorizationClient resourceAuthorizationClient = new ResourceAuthorizationClient(httpProxySelector, blockingCallTracer);
            List<String> allowedRedirectUris = getAllowedRedirectUris();
            TokenService tokenService = new TokenService(resourceAuthorizationClient, allowedRedirectUris);
            McpHttpClientBuilder.Settings mcpHttpClientBuilderSettings = Json.decodeValue(
                    settings("mcpHttpClient").toBuffer(), McpHttpClientBuilder.Settings.class);
            // Discovery reaches MCP servers the way its other OAuth calls reach authorization servers:
            // through the outbound proxy, which the shared MCP client used for tool calls does not apply
            discoveryMcpHttpClientBuilder = new McpHttpClientBuilder(mcpHttpClientBuilderSettings, httpProxySelector);
            ResourceRegistrationService resourceRegistrationService = getResourceRegistrationService(resourceAuthorizationClient,
                    new McpAuthorizationChallengeProvider(discoveryMcpHttpClientBuilder), allowedRedirectUris);
            ResourceCredentialsService resourceCredentialsService = getResourceCredentialsService(
                    tokenRefreshStrategyFactory, credentialEncryptionService, timeProvider, tokenService);
            ResourceAuthSettingsEncryptionService resourceAuthSettingsEncryptionService = new ResourceAuthSettingsEncryptionService(
                    credentialEncryptionService);
            ResourceAuthSettingsService resourceAuthSettingsService = getResourceAuthSettingsService(
                    resourceCredentialsService, tokenRefreshStrategyFactory, resourceRegistrationService);
            ExternalServiceService externalServiceService = new ExternalServiceService(resourceService,
                    resourceAuthSettingsEncryptionService, resourceCredentialsService, secretFieldProcessor, resourceAuthSettingsService);

            // Before the config stores: they validate every plugins entry against the provider its pluginId names.
            // A plugin's blocking tasks run as Core's own: on the same threads, measured by the same meters
            PluginRegistry pluginRegistry = PluginRegistry.load(settings("plugins"), taskExecutor.workerPool());
            String onInvalidEntity = settings("config").getString("onInvalidEntity", MergedConfigStore.MODE_ABORT);
            boolean softValidation = settings("config").getJsonObject("write", new JsonObject())
                    .getBoolean("softValidation", false);
            MergedConfigStore mergedConfigStore = new MergedConfigStore(
                    vertx, taskExecutor, resourceService, apiKeyStore, new PlatformEntityLocationStrategy(),
                    secretFieldProcessor, lockService, onInvalidEntity, softValidation, podId, pluginRegistry,
                    externalServiceService, resourceAuthSettingsEncryptionService, backgroundTracer);
            FileConfigStore fileConfigStore = new FileConfigStore(
                    vertx, settings("config"), null, pluginRegistry,
                    List.of(cfg -> mergedConfigStore.requestRebuild()));
            mergedConfigStore.init(fileConfigStore);
            LogStore logStore = createLogStore(AnalyticsSettings.from(settings("analytics")), mergedConfigStore::get);
            ApplicationOperatorService operatorService = new ApplicationOperatorService(client, settings("applications"));

            // Hoisted ahead of ApplicationSchemaService construction: SKILL resource existence
            // checks in ApplicationSchemaService.getApplicationResources need ComplexResourceService
            // (skills are complex/versioned resources, not single-blob resources). storage and
            // lockService are already available above, so hoisting this construction earlier is safe.
            ComplexResourceService.Settings complexResourceSettings = Json.decodeValue(
                    settings("complexResource").toBuffer(), ComplexResourceService.Settings.class);
            RuleService ruleService = new RuleService(resourceService);
            OrgUnitLookup orgUnitLookup = new OrgUnitLookup(resourceService, OrgUnitSettings.from(settings("orgUnits")));
            orgUnitLookup.checkOnStartup();
            ComplexResourceService complexResourceService = new ComplexResourceService(
                    resourceService, lockService, storage, complexResourceSettings, orgUnitLookup::requireNoUnitFolder);
            OrgUnitService orgUnitService = new OrgUnitService(orgUnitLookup, resourceService, complexResourceService,
                    ruleService, lockService, generator, clock);

            ApplicationSchemaService applicationSchemaService = new ApplicationSchemaService(
                    resourceService, mergedConfigStore, complexResourceService, encryptionService, httpProxySelector);
            CatalogSchemaService catalogSchemaService = new CatalogSchemaService(resourceService, mergedConfigStore, encryptionService);

            AuthorizationHeaderProvider authorizationHeaderProvider = new AuthorizationHeaderProvider(resourceCredentialsService);
            AuthSettingsResolver authSettingsResolver = new AuthSettingsResolver(
                    encryptionService, resourceAuthSettingsEncryptionService);
            ToolSetService toolSetService = new ToolSetService(resourceService, resourceAuthSettingsService,
                    resourceAuthSettingsEncryptionService, resourceCredentialsService, catalogSchemaService);
            mcpHttpClientBuilder = new McpHttpClientBuilder(mcpHttpClientBuilderSettings);
            SecuredResourceService securedResourceService = new SecuredResourceService(resourceCredentialsService, mcpHttpClientBuilder);
            ToolSetRepairService toolSetRepairService = new ToolSetRepairService(resourceService,
                    resourceAuthSettingsEncryptionService, resourceCredentialsService,
                    resourceRegistrationService, resourceAuthSettingsService);

            UserExternalServiceService userExternalServiceService = new UserExternalServiceService(
                    resourceService, resourceAuthSettingsEncryptionService, encryptionService, externalServiceService);
            ApplicationService applicationService = new ApplicationService(vertx, taskExecutor, redis, apiKeyStore, encryptionService,
                    secretFieldProcessor, externalServiceService, resourceService, lockService, operatorService, applicationSchemaService,
                    catalogSchemaService, mergedConfigStore, generator, settings("applications"));
            ShareService shareService = new ShareService(resourceService, invitationService, encryptionService, applicationService,
                    lockService, applicationSchemaService, clock, resourceCredentialsService, complexResourceService);
            OrgUnitApprovals orgUnitApprovals = new OrgUnitApprovals(orgUnitService, encryptionService, resourceService);
            AccessService accessService = new AccessService(encryptionService, shareService, ruleService, orgUnitApprovals,
                    new OrgUnitGrants(orgUnitService), applicationSchemaService, settings("access"));
            NotificationService notificationService = new NotificationService(resourceService, encryptionService);
            RateLimiter rateLimiter = new RateLimiter(taskExecutor, resourceService, mergedConfigStore, blockingCallTracer);
            CodeInterpreterService codeInterpreterService = new CodeInterpreterService(vertx, taskExecutor, redis, resourceService,
                    accessService, encryptionService, operatorService, backgroundTracer, generator, settings("codeInterpreter"));

            ConfigAuthorizationService configAuthService = new AdminRoleAuthorizationService(accessService);

            ConfigApplyService configApplyService = new ConfigApplyService(
                    mergedConfigStore, resourceService, secretFieldProcessor, mergedConfigStore.isSoftValidation(),
                    apiKeyStore, applicationService, toolSetService, catalogSchemaService, applicationSchemaService);
            ConfigValidationService configValidationService = new ConfigValidationService(
                    resourceService, mergedConfigStore.isSoftValidation(), catalogSchemaService, pluginRegistry, applicationSchemaService);

            Settings backgroundJobSettings =
                    Json.decodeValue(settings("backgroundJob").toBuffer(), Settings.class);
            long deploymentStatsTtlMs = settings("deploymentStats").getLong("ttlMs", TimeUnit.HOURS.toMillis(1));
            if (deploymentStatsTtlMs <= 0) {
                throw new IllegalArgumentException("deploymentStats.ttlMs must be positive, but got: " + deploymentStatsTtlMs);
            }
            // a background job's record lives until the job ends or the scheduler expires it, and never shorter than any other record
            long backgroundDeploymentStatsTtlMs = Math.max(deploymentStatsTtlMs, backgroundJobSettings.getJobTtlMs() + backgroundJobSettings.getScanIntervalMs());
            TokenStatsTracker tokenStatsTracker = new TokenStatsTracker(taskExecutor, redis, lockService, storage.getPrefix(), blockingCallTracer,
                    Duration.ofMillis(deploymentStatsTtlMs), Duration.ofMillis(backgroundDeploymentStatsTtlMs));

            HeartbeatService heartbeatService = new HeartbeatService(
                    vertx, taskExecutor, settings("resources").getLong("heartbeatPeriod"));

            UpstreamCacheService upstreamCacheService = new UpstreamCacheService(redis, lockService, clock, storage.getPrefix());
            UpstreamRouteProvider upstreamRouteProvider = new UpstreamRouteProvider(vertx, taskExecutor, Random::new, upstreamCacheService);

            ResourceOperationService resourceOperationService = new ResourceOperationService(applicationService,
                    toolSetService, resourceService, invitationService, shareService, lockService, complexResourceService);
            PublicationService publicationService = new PublicationService(encryptionService, resourceService, accessService,
                    ruleService, notificationService, applicationService, toolSetService, resourceOperationService,
                    complexResourceService, orgUnitService, orgUnitApprovals, generator, clock);

            AliasService aliasService = new AliasService(applicationService, toolSetService, applicationSchemaService,
                    encryptionService, resourceService, accessService);
            DeploymentService deploymentService = new DeploymentService(encryptionService, applicationService, accessService,
                    toolSetService, resourceService, applicationSchemaService, aliasService);

            AdminConsentService adminConsentService = new AdminConsentService(deploymentService, resourceService, clock);
            UserResourceConsentService userResourceConsentService = new UserResourceConsentService(resourceService, deploymentService);
            ConsentService consentService = new ConsentService(deploymentService, resourceService, userResourceConsentService, adminConsentService,
                    applicationSchemaService);
            applicationService.setAdminConsentService(adminConsentService);

            HealthCheckController healthCheckController = new HealthCheckController(redis, taskExecutor);

            WellKnownResourceMetadataService wellKnownResourceMetadataService = new WellKnownResourceMetadataService(settings("toolsets"));
            WellKnownResourceMetadataController resourceMetadataController = new WellKnownResourceMetadataController(wellKnownResourceMetadataService);
            PerRequestPermissionService perRequestPermissionService = new PerRequestPermissionService(apiKeyStore, accessService, encryptionService);
            ApiKeyValidation apiKeyValidation = Json.decodeValue(settings("apiKeyValidation").toBuffer(), ApiKeyValidation.class);
            boolean printAuthorizationHeader = settings.getBoolean("printAuthorizationHeader", false);

            Duration clientChannelTtl = Duration.ofMillis(resourceServiceSettings.getResourceTypesExpiration().get(ResourceTypes.CLIENT_CHANNEL.name()));
            long clientChannelWatchdogPeriod = settings("clientChannel")
                    .getJsonObject("watchdog", new JsonObject()).getLong("period", 10_000L);
            ClientChannelService clientChannelService = new ClientChannelService(lockService, redis, taskExecutor, clock,
                    storage.getPrefix(), clientChannelTtl, timerService, clientChannelWatchdogPeriod);

            ResponseMappingService responseMappingService = new ResponseMappingService(vertx, generator, resourceService);
            responseMappingService.init(taskExecutor);

            ComplexResourceSweepService.Settings complexResourceSweepSettings = Json.decodeValue(
                    settings("complexResourceSweep").toBuffer(), ComplexResourceSweepService.Settings.class);
            complexResourceSweepService = new ComplexResourceSweepService(timerService, storage, redis, lockService,
                    complexResourceService, encryptionService, complexResourceSweepSettings, backgroundTracer);

            BudgetCounterSweepService.Settings budgetCounterSweepSettings = Json.decodeValue(
                    settings("budgetCounterSweep").toBuffer(), BudgetCounterSweepService.Settings.class);
            budgetCounterSweepService = new BudgetCounterSweepService(timerService, resourceService, lockService, redis,
                    mergedConfigStore, budgetCounterSweepSettings, backgroundTracer);

            pluginManager = new PluginManager(pluginRegistry, vertx, taskExecutor);
            ProxyClient proxyClient = new ProxyClient(client, vertx, pluginManager);
            ResponsesApiClient responsesApiClient = new ResponsesApiClient(proxyClient, clientOptions);
            BackgroundJobService backgroundJobService = new BackgroundJobService(
                    vertx, redis, storage.getPrefix(),
                    responseMappingService, resourceService, taskExecutor, mergedConfigStore, apiKeyStore, rateLimiter, tokenStatsTracker,
                    client, logStore, credentialEncryptionService, backgroundJobSettings, backgroundTracer);

            AdminSystemExportService adminSystemExportService = new AdminSystemExportService(storage, lockService, clock, version(), kmsSettings.isEnabled(),
                    readEncryptionSettings().getKeySize() / Byte.SIZE);
            AdminSystemExportService.Settings adminSystemExportSettings = Json.decodeValue(settings("adminSystemExport").toBuffer(), AdminSystemExportService.Settings.class);
            adminSystemExportSettings.validate();

            AdminSystemImportService.Settings adminSystemImportSettings = Json.decodeValue(
                    settings("adminSystemImport").toBuffer(), AdminSystemImportService.Settings.class);
            adminSystemImportSettings.validate();
            AdminSystemImportValidationService adminSystemImportValidationService = new AdminSystemImportValidationService(
                    CoreVersion.parse(version()), kmsSettings.isEnabled(), keyManagementService);
            AdminSystemImportService adminSystemImportService = new AdminSystemImportService(storage, lockService, resourceService,
                    mergedConfigStore, adminSystemImportValidationService, contentEncryptionKeyService, command -> taskExecutor.submit(() -> {
                        command.run();
                        return null;
                    }), adminSystemImportSettings, clock, generator);
            TempFolderCleaner systemImportStagingCleaner = new TempFolderCleaner(
                    storage, AdminSystemImportService.STAGING_FOLDER, Duration.ofHours(24));
            long systemImportStagingCleanupPeriodMs = Duration.ofHours(24).toMillis();
            systemImportStagingCleanupTimer = timerService.scheduleWithFixedDelay(
                    systemImportStagingCleanupPeriodMs, systemImportStagingCleanupPeriodMs, systemImportStagingCleaner::cleanup);

            proxy = new Proxy(vertx, clientOptions, apiKeyValidation, client, webSocketClient, mergedConfigStore, logStore,
                    rateLimiter, upstreamRouteProvider, accessTokenValidator,
                    storage, encryptionService, apiKeyStore, tokenStatsTracker, resourceService, invitationService,
                    shareService, publicationService, accessService, lockService, resourceOperationService, ruleService,
                    notificationService, applicationService, externalServiceService, userExternalServiceService, codeInterpreterService, heartbeatService, upstreamCacheService,
                    consentService, adminConsentService, userResourceConsentService, deploymentService, healthCheckController,
                    wellKnownResourceMetadataService, resourceMetadataController,
                    toolSetService, securedResourceService, mcpHttpClientBuilder, toolSetRepairService, applicationSchemaService,
                    catalogSchemaService, authorizationHeaderProvider,
                    resourceAuthSettingsService, resourceCredentialsService,
                    perRequestPermissionService, resourceAuthSettingsEncryptionService,
                    authSettingsResolver, clientChannelService, taskExecutor, streamAssemblyExecutor, version(),
                    printAuthorizationHeader,
                    responseMappingService, complexResourceService, backgroundJobService, responsesApiClient, generator,
                    configAuthService, configApplyService, configValidationService,
                    TracingSettings.from(settings("tracing")), blockingCallTracer,
                    adminSystemExportService, adminSystemExportSettings, orgUnitService,
                    adminSystemImportService, adminSystemImportSettings, proxyClient,
                    new DefaultBudgetService(resourceService), DependencyListSettings.from(settings("dependencyList")));

            HttpServerOptions serverOptions = new HttpServerOptions(serverSettings);
            // each instance listens on the same port from its own event loop; Vert.x hands new connections to them in turn
            serverDeploymentId = open(vertx, v -> v.deployVerticle(() -> new AbstractVerticle() {
                @Override
                public void start(Promise<Void> startPromise) {
                    vertx.createHttpServer(serverOptions).requestHandler(proxy).listen()
                            .onSuccess(server -> serverPort = server.actualPort())
                            .<Void>mapEmpty()
                            .onComplete(startPromise);
                }
            }, new DeploymentOptions().setInstances(serverInstances)));
            String localBaseUrl = backgroundJobSettings.getLocalBaseUrl();
            String resolvedLocalBaseUrl = localBaseUrl != null ? localBaseUrl : "http://localhost:" + serverPort;
            backgroundJobService.setLocalBaseUrl(resolvedLocalBaseUrl);
            deploymentService.getAliasService().setLocalBaseUrl(resolvedLocalBaseUrl);
            backgroundJobService.init();
            log.info("Proxy started on {} with {} server instance(s)", serverPort, serverInstances);
        } catch (Throwable e) {
            log.error("Proxy failed to start:", e);
            stop();
            throw e;
        }
    }

    private ResourceService.Settings getResourceSettings() {
        ResourceService.Settings resourceServiceSettings = Json.decodeValue(settings("resources").toBuffer(), ResourceService.Settings.class);
        Map<String, Long> resourceTypeExpiration = resourceServiceSettings.getResourceTypesExpiration();
        for (ResourceTypes resourceType : ResourceTypes.values()) {
            if (!resourceTypeExpiration.containsKey(resourceType.name())) {
                resourceTypeExpiration.put(resourceType.name(), resourceType.ttl());
            }
        }
        return resourceServiceSettings;
    }

    private static HttpProxySelector createHttpProxySelector(HttpClientOptions options) {
        ProxyOptions proxyOptions = options.getProxyOptions();
        if (proxyOptions == null) {
            return null;
        }
        return new HttpProxySelector(proxyOptions, options.getNonProxyHosts());
    }

    private static ResourceRegistrationService getResourceRegistrationService(ResourceAuthorizationClient resourceAuthorizationClient,
                                                                                AuthorizationChallengeProvider authorizationChallengeProvider,
                                                                                List<String> allowedRedirectUris) {
        ProtectedResourceMetadataValidator protectedResourceMetadataValidator = new ProtectedResourceMetadataValidator();
        HttpHeadersHandler httpHeadersHandler = new HttpHeadersHandler();
        ProtectedResourceMetadataService protectedResourceMetadataService = new ProtectedResourceMetadataService(
                resourceAuthorizationClient, protectedResourceMetadataValidator, httpHeadersHandler, authorizationChallengeProvider);

        AuthorizationServerMetadataValidator authorizationServerMetadataValidator = new AuthorizationServerMetadataValidator();
        AuthorizationServerMetadataService authorizationServerMetadataService = new AuthorizationServerMetadataService(
                resourceAuthorizationClient, authorizationServerMetadataValidator);
        return new ResourceRegistrationService(authorizationServerMetadataService, resourceAuthorizationClient, protectedResourceMetadataService, allowedRedirectUris);
    }

    private KmsSettings readKmsSettings() {
        JsonObject toolsetSecurity = settings("toolsets").getJsonObject("security", new JsonObject());
        return Json.decodeValue(toolsetSecurity.getJsonObject("kms", new JsonObject()).toBuffer(), KmsSettings.class);
    }

    private EncryptionSettings readEncryptionSettings() {
        JsonObject toolsetSecurity = settings("toolsets").getJsonObject("security", new JsonObject());
        return Json.decodeValue(toolsetSecurity.getJsonObject("encryption", new JsonObject()).toBuffer(), EncryptionSettings.class);
    }

    private CredentialEncryptionService getCredentialEncryptionService(ContentEncryptionKeyService contentEncryptionKeyService) {
        DataEncryptionService dataEncryptionService = new DataEncryptionService(readEncryptionSettings(), new SecureRandom());
        return new CredentialEncryptionService(contentEncryptionKeyService, dataEncryptionService);
    }

    private ContentEncryptionKeyService getContentEncryptionKeyService(KeyManagementService keyManagementService, KmsSettings kmsSettings) {
        ContentEncryptionKeyGenerator contentEncryptionKeyGenerator = new ContentEncryptionKeyGenerator(readEncryptionSettings());
        ContentEncryptionKeyManager contentEncryptionKeyManager = ContentEncryptionKeyManagerFactory.create(
                resourceService, contentEncryptionKeyGenerator, keyManagementService, kmsSettings.getCache());
        Function<BucketInfo, BucketInfo> rootBucketExtractor = bucketInfo -> {
            String rootLocation = PublicationUtil.getRootLocation(bucketInfo.location());
            if (bucketInfo.location().equals(rootLocation)) {
                return bucketInfo;
            }
            String rootName = encryptionService.encrypt(rootLocation);
            return new BucketInfo(rootName, rootLocation);
        };
        return new ContentEncryptionKeyService(contentEncryptionKeyManager, rootBucketExtractor);
    }

    private ResourceCredentialsService getResourceCredentialsService(TokenRefreshStrategyFactory tokenRefreshStrategyFactory,
                                                                     CredentialEncryptionService credentialEncryptionService,
                                                                     TimeProvider timeProvider,
                                                                     TokenService tokenService) {
        ResourceCredentialsFactoryProvider resourceCredentialsFactoryProvider = new ResourceCredentialsFactoryProvider(tokenService);
        return new ResourceCredentialsService(resourceService, credentialEncryptionService, resourceCredentialsFactoryProvider,
                tokenService, tokenRefreshStrategyFactory, timeProvider);
    }

    private ResourceAuthSettingsService getResourceAuthSettingsService(ResourceCredentialsService resourceCredentialsService,
                                                                       TokenRefreshStrategyFactory tokenRefreshStrategyFactory,
                                                                       ResourceRegistrationService resourceRegistrationService) {
        AuthSettingsValidatorFactory authSettingsValidatorFactory = new AuthSettingsValidatorFactory();
        return new ResourceAuthSettingsService(resourceRegistrationService, resourceCredentialsService,
                tokenRefreshStrategyFactory, authSettingsValidatorFactory);
    }

    @VisibleForTesting
    void stop() throws Exception {
        stop(15_000);
    }

    @VisibleForTesting
    void stop(long streamAssemblyDrainTimeoutMillis) throws Exception {
        try {
            if (serverDeploymentId != null) {
                // closes the server of every instance
                close(vertx, v -> v.undeploy(serverDeploymentId));
            }
            close(client, HttpClient::close);
            // no request arrives now, and the plugins close their own Vert.x clients before Vert.x closes
            try {
                close(pluginManager, PluginManager::close);
            } catch (TimeoutException e) {
                // plugin code: one that hangs in close() does not keep the rest from closing
                log.warn("Plugins did not close in time");
            }
            close(resourceService);
            close(complexResourceSweepService);
            close(budgetCounterSweepService);
            close(systemImportStagingCleanupTimer);
            close(mcpHttpClientBuilder);
            close(discoveryMcpHttpClientBuilder);
            try {
                close(streamAssemblyExecutor, StreamAssemblyExecutor::close, streamAssemblyDrainTimeoutMillis);
            } catch (TimeoutException e) {
                log.warn("Stream assemblies did not finish in time; saving their rows without assembled responses");
                try {
                    close(streamAssemblyExecutor, StreamAssemblyExecutor::abort);
                } catch (TimeoutException timeout) {
                    log.warn("Stream assembly fallback did not complete before shutdown");
                }
            }
            // Unhook from the global composite before vertx.close() so its shutdown metrics
            // stop flowing here; close the registries only after vertx has flushed its own.
            if (prometheusRegistry != null) {
                Metrics.removeRegistry(prometheusRegistry);
            }
            if (otlpRegistry != null) {
                Metrics.removeRegistry(otlpRegistry);
            }
            close(vertx, Vertx::close);
            if (prometheusRegistry != null) {
                prometheusRegistry.close();
            }
            if (otlpRegistry != null) {
                otlpRegistry.close();
            }
            close(storage);
            close(redis);
            log.info("Proxy stopped");
        } catch (Throwable e) {
            log.warn("Proxy failed to stop:", e);
            throw e;
        }
    }

    @SneakyThrows
    private static JsonNode toJsonNode(JsonObject jsonObject) {
        return ProxyUtil.MAPPER.readTree(jsonObject.encode());
    }

    public static JsonObject settings() throws Exception {
        return defaultSettings()
                .mergeIn(fileSettings(), true)
                .mergeIn(envSettings(), true);
    }

    private JsonObject settings(String key) {
        return settings.getJsonObject(key, new JsonObject());
    }

    private List<String> getAllowedRedirectUris() {
        return settings("toolsets")
                .getJsonObject("security", new JsonObject())
                .getJsonArray("allowedRedirectUris", new JsonArray())
                .stream()
                .map(Object::toString)
                .toList();
    }

    private static JsonObject defaultSettings() throws IOException {
        String file = "aidial.settings.json";

        try (InputStream stream = AiDial.class.getClassLoader().getResourceAsStream(file)) {
            Objects.requireNonNull(stream, "Default resource file with settings is not found");
            String json = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            return new JsonObject(json);
        }
    }

    /**
     * The store analytics rows are written to. Integration tests override it to read the rows.
     */
    protected LogStore createLogStore(AnalyticsSettings settings, Supplier<Config> config) {
        return new GfLogStore(settings, config);
    }

    private static String version() {
        String filename = "version";
        String version = "undefined";

        try (InputStream stream = AiDial.class.getClassLoader().getResourceAsStream(filename)) {
            Objects.requireNonNull(stream, "Version file not found");
            version = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.warn("Failed to load version", e);
        }
        return version;
    }

    public static String getVersion() {
        return version();
    }

    private static JsonObject fileSettings() throws IOException {
        String file = System.getenv().get("AIDIAL_SETTINGS");
        if (file == null) {
            return new JsonObject();
        }

        try (InputStream stream = new FileInputStream(file)) {
            String json = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            return new JsonObject(json);
        }
    }

    private static JsonObject envSettings() {
        String[] prefixes = {"aidial.", "proxy."}; // "proxy." is deprecated
        Properties properties = new Properties();

        for (Map.Entry<String, String> entry : System.getenv().entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();

            for (String prefix : prefixes) {
                if (key.startsWith(prefix)) {
                    String suffix = key.substring(prefix.length());
                    properties.put(suffix, value);
                    break;
                }
            }
        }

        return JsonObjectHelper.from(properties, false, true);
    }

    private static <R, T> T open(R resource, AsyncOpener<R, T> opener) throws Exception {
        CompletableFuture<T> startup = new CompletableFuture<>();
        opener.open(resource).onSuccess(startup::complete).onFailure(startup::completeExceptionally);
        return startup.get(15, TimeUnit.SECONDS);
    }

    private static <R> void close(R resource, AsyncCloser<R> closer) throws Exception {
        close(resource, closer, 15_000);
    }

    private static <R> void close(R resource, AsyncCloser<R> closer, long timeoutMillis) throws Exception {
        if (resource != null) {
            CompletableFuture<Void> shutdown = new CompletableFuture<>();
            closer.close(resource).onSuccess(shutdown::complete).onFailure(shutdown::completeExceptionally);
            shutdown.get(timeoutMillis, TimeUnit.MILLISECONDS);
        }
    }

    private static void close(AutoCloseable resource) throws Exception {
        if (resource != null) {
            resource.close();
        }
    }

    private static void close(RedissonClient resource) {
        if (resource != null) {
            resource.shutdown();
        }
    }

    private interface AsyncOpener<R, T> {
        Future<T> open(R resource);
    }

    private interface AsyncCloser<R> {
        Future<Void> close(R resource);
    }

    public static void main(String[] args) {
        AiDial dial = new AiDial();
        try {
            dial.start();
        } catch (Throwable e) {
            System.exit(-1);
        }

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                dial.stop();
            } catch (Throwable e) {
                System.exit(-1);
            }
        }, "shutdown-hook"));
    }

    private void setupMetrics(VertxOptions options) {
        MetricsOptions metrics = options.getMetricsOptions();
        if (metrics == null || !metrics.isEnabled()) {
            return;
        }

        MicrometerMetricsOptions micrometer = new MicrometerMetricsOptions(metrics.toJson());

        JsonObject prometheus = metrics.toJson().getJsonObject("prometheusOptions", new JsonObject());
        if (prometheus != null && prometheus.getBoolean("enabled", false)) {
            var prometheusReg = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
            prometheusReg.config().meterFilter(new RouteNormalizingMeterFilter());
            micrometer.setMicrometerRegistry(prometheusReg);
            Metrics.addRegistry(prometheusReg);
            this.prometheusRegistry = prometheusReg;
        }

        JsonObject oltp = metrics.toJson().getJsonObject("oltpOptions", new JsonObject());
        if (oltp != null && oltp.getBoolean("enabled", false)) {
            var otlpReg = new OtlpMeterRegistry(oltp::getString, Clock.SYSTEM);
            otlpReg.config().meterFilter(new RouteNormalizingMeterFilter());
            micrometer.setMicrometerRegistry(otlpReg);
            Metrics.addRegistry(otlpReg);
            this.otlpRegistry = otlpReg;
        }

        options.setMetricsOptions(micrometer);
    }

    private static OpenTelemetry setupTracing(VertxOptions vertxOptions) {
        String otlMetricExporter = getOtlSetting("OTEL_METRICS_EXPORTER", "otel.metrics.exporter");
        if (otlMetricExporter == null) {
            System.setProperty("otel.metrics.exporter", "none");
        }
        String otlLogsExporter = getOtlSetting("OTEL_LOGS_EXPORTER", "otel.logs.exporter");
        if (otlLogsExporter == null) {
            System.setProperty("otel.logs.exporter", "none");
        }
        // disable trace exporter if the endpoint is not provided explicitly
        String otlExporterEndpoint = getOtlSetting("OTEL_EXPORTER_OTLP_TRACES_ENDPOINT", "otel.exporter.otlp.traces.endpoint");
        if (otlExporterEndpoint == null) {
            System.setProperty("otel.traces.exporter", "none");
        }

        // added to the provider rather than around the exporter's processor: without an exporter there is none, and from
        // OpenTelemetry 1.67 a provider without a processor hands out no-op tracers, so no request would get a trace id
        OpenTelemetry openTelemetry = AutoConfiguredOpenTelemetrySdk.builder()
                .addTracerProviderCustomizer((tracerProvider, configProperties) ->
                        tracerProvider.addSpanProcessor(new PathNormalizerSpanProcessor()))
                .addLoggerProviderCustomizer(RequestLogRecordProcessor::addTo)
                .build()
                .getOpenTelemetrySdk();

        OpenTelemetryAppender.install(openTelemetry);

        OpenTelemetryOptions otelOpts = new OpenTelemetryOptions(openTelemetry);
        otelOpts.setFactory(new DialTracingFactory(otelOpts.getFactory()));
        vertxOptions.setTracingOptions(otelOpts);
        return openTelemetry;
    }

    private static String getOtlSetting(String envVar, String systemProperty) {
        String val = System.getenv(envVar);
        if (val != null) {
            return val;
        }
        return System.getProperty(systemProperty);
    }

    private static void printSettings(Object settings) {
        log.debug("AI DIAL Core settings");
        log.debug("--------------- start --------------- ");
        printSettings(settings, new StringBuilder());
        log.debug("--------------- end --------------- ");
    }

    private static void printSettings(Object settings, StringBuilder path) {
        if (settings instanceof JsonObject jsonObject) {
            for (var entry : jsonObject.getMap().entrySet()) {
                printSettings(entry.getKey(), entry.getValue(), path);
            }
        } else if (settings instanceof Map<?, ?> map) {
            for (var entry : map.entrySet()) {
                printSettings((String) entry.getKey(), entry.getValue(), path);
            }
        } else if (settings instanceof JsonArray array) {
            for (int i = 0; i < array.size(); i++) {
                printSettings("[" + i + "]", array.getValue(i), path);
            }
        } else if (settings instanceof List<?> list) {
            for (int i = 0; i < list.size(); i++) {
                printSettings("[" + i + "]", list.get(i), path);
            }
        } else {
            log.debug("Core setting: key -> {}, value -> {}", path, settings);
        }
    }

    private static void printSettings(String key, Object value, StringBuilder path) {
        if (NON_PRINTABLE_SETTINGS.contains(key)) {
            return;
        }
        int len = path.length();
        if (!path.isEmpty()) {
            path.append('.');
        }
        path.append(key);
        printSettings(value, path);
        path.setLength(len);
    }
}
