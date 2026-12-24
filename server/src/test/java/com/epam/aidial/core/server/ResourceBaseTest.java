package com.epam.aidial.core.server;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Rule;
import com.epam.aidial.core.plugin.Call;
import com.epam.aidial.core.server.config.TestOriginPluginProvider;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.AutoSharedData;
import com.epam.aidial.core.server.data.InvitationLink;
import com.epam.aidial.core.server.log.AnalyticsLogContext;
import com.epam.aidial.core.server.log.AnalyticsSettings;
import com.epam.aidial.core.server.log.GfLogStore;
import com.epam.aidial.core.server.log.LogStore;
import com.epam.aidial.core.server.security.AccessTokenValidator;
import com.epam.aidial.core.server.security.ApiKeyStore;
import com.epam.aidial.core.server.security.EncryptionService;
import com.epam.aidial.core.server.security.ExtractedClaims;
import com.epam.aidial.core.server.security.IdpNotFoundException;
import com.epam.aidial.core.server.service.NotificationService;
import com.epam.aidial.core.server.service.resource.ComplexResourceService;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.blobstore.BlobStorage;
import com.epam.aidial.core.storage.data.ResourceFolderMetadata;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.service.ResourceService;
import com.epam.aidial.core.storage.util.EtagHeader;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.Future;
import io.vertx.core.MultiMap;
import io.vertx.core.http.HttpClientRequest;
import io.vertx.core.http.HttpClientResponse;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.RequestOptions;
import io.vertx.core.json.Json;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import lombok.SneakyThrows;
import org.apache.hc.client5.http.classic.methods.HttpUriRequest;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.entity.mime.HttpMultipartMode;
import org.apache.hc.client5.http.entity.mime.MultipartEntityBuilder;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestInfo;
import org.mockito.Mockito;
import org.mockito.invocation.InvocationOnMock;
import org.slf4j.LoggerFactory;
import redis.embedded.RedisServer;

import java.io.File;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.Socket;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

public class ResourceBaseTest {

    public static final String CONVERSATION_BODY_1 = """
            {
            "id": "conversation_id",
            "name": "display_name",
            "model": {"id": "model_id"},
            "prompt": "system prompt",
            "temperature": 1,
            "folderId": "folder1",
            "messages": [],
            "assistantModelId": "assistantId",
            "lastActivityDate": 4848683153
            }
            """;

    public static final String CONVERSATION_BODY_2 = """
            {
            "id": "conversation_id2",
            "name": "display_name2",
            "model": {"id": "model_id2"},
            "prompt": "system prompt2",
            "temperature": 0,
            "folderId": "folder1",
            "messages": [],
            "assistantModelId": "assistantId2",
            "lastActivityDate": 98746886446
            }
            """;

    public static final String PROMPT_BODY = """
                        {
            "id": "prompt_id",
            "name": "prompt",
            "folderId": "folder",
            "content": "content"
            }
            """;

    public static final String TOOLSET_CREATE_REQEUST_BODY = """
            {
                "endpoint": "http://localhost:9876",
                "transport": "HTTP",
                "allowedTools": [],
                "auth_settings": {
                    "authentication_type": "API_KEY",
                    "api_key_header": "Authorization"
                }
            }
            """;

    RedisServer redis;
    AiDial dial;
    Path testDir;
    CloseableHttpClient client;
    String bucket;
    long time = 0;
    // every analytics row this test's Core wrote, in order
    final List<AnalyticsLogContext> analyticsRows = new CopyOnWriteArrayList<>();
    // the store the rows go on to; it decides whether a row is written without bodies
    GfLogStore analyticsStore;
    long id = 123;

    int serverPort;
    ApiKeyStore apiKeyStore;
    NotificationService notificationService;
    EncryptionService encryptionService;

    AccessTokenValidator validator = Mockito.mock(AccessTokenValidator.class);
    private BlobStorage providerStorage;

    @BeforeEach
    void init(TestInfo info) throws Exception {
        try {
            testDir = FileUtil.baseTestPath(ResourceApiTest.class);
            FileUtil.createDir(testDir.resolve("test"));

            redis = RedisServer.newRedisServer()
                    .port(16370)
                    .bind("127.0.0.1")
                    .onShutdownForceStop(true) // redis on windows does not stop gracefully. So tests takes 6h to complete otherwise.
                    .setting("maxmemory 16M")
                    .setting("maxmemory-policy volatile-lfu")
                    .build();
            redis.start();

            // create HTTP client with disabled retries
            // e.g. don't retry if response contains the header `retry-after`
            client = HttpClientBuilder.create().disableAutomaticRetries().build();

            String overrides = """
                    {
                      "client": {
                        "connectTimeout": 5000
                      },
                      "storage": {
                        "bucket": "test",
                        "provider": "filesystem",
                        "identity": "access-key",
                        "credential": "secret-key",
                        "prefix": "test-2",
                        "overrides": {
                          "jclouds.filesystem.basedir": %s
                        }
                      },
                      "redis": {
                        "singleServerConfig": {
                          "address": "redis://localhost:16370"
                        }
                      },
                      "resources": {
                        "syncPeriod": 1000,
                        "syncDelay": 1000,
                        "cacheExpiration": 1000,
                        "heartbeatPeriod": 1000
                      },
                      "applications": {
                        "controllerEndpoint": "http://localhost:17321",
                        "checkDelay": 1000,
                        "checkPeriod": 1000
                      },
                      "codeInterpreter" : {
                        "sessionImage": "fake.image"
                      }
                    }
                    """.formatted(Json.encode(testDir.toString()));

            JsonObject settings = AiDial.settings()
                    .mergeIn(new JsonObject(overrides), true);
            settings.mergeIn(additionalSettingsOverrides(), true);
            DialConfigLocation configLocation = (DialConfigLocation) info.getTestMethod()
                    .flatMap(method -> Arrays.stream(method.getDeclaredAnnotations())
                            .filter(an -> an instanceof DialConfigLocation).findAny()).orElse(null);
            if (configLocation != null) {
                JsonObject config = settings.getJsonObject("config");
                JsonArray files = new JsonArray();
                files.add(configLocation.value());
                config.put("files", files);
            }

            Mockito.when(validator.extractClaims(Mockito.any()))
                    .thenAnswer(invocation -> {
                        String authorization = invocation.getArgument(0);
                        if (authorization == null) {
                            return Future.succeededFuture();
                        }

                        if (authorization.equals("user") || authorization.equals("admin")) {
                            return Future.succeededFuture(createClaims(authorization));
                        }

                        if (authorization.startsWith("user@")) {
                            return Future.succeededFuture(createClaims("user", authorization.substring("user@".length())));
                        }

                        if (authorization.startsWith("claims:")) {
                            return Future.succeededFuture(createClaimsOf(authorization.substring("claims:".length())));
                        }

                        if (authorization.startsWith("email:")) {
                            return Future.succeededFuture(createEmailClaims(authorization.substring("email:".length())));
                        }

                        if (authorization.startsWith("roles:")) {
                            return Future.succeededFuture(createRolesClaims(authorization.substring("roles:".length()).split(",")));
                        }

                        if (authorization.startsWith("path:")) {
                            String[] subAndClaim = authorization.substring("path:".length()).split("@", -1);
                            return Future.succeededFuture(createSubjectClaims(subAndClaim[0], subAndClaim[1].isEmpty() ? null : subAndClaim[1], true));
                        }

                        if (authorization.startsWith("nopath:")) {
                            return Future.succeededFuture(createSubjectClaims(authorization.substring("nopath:".length()), null, false));
                        }

                        if (authorization.startsWith("azp:")) {
                            return Future.succeededFuture(createWorkloadClaims(authorization.substring("azp:".length())));
                        }

                        if (authorization.startsWith("appid:")) {
                            return Future.succeededFuture(createAppidClaims(authorization.substring("appid:".length())));
                        }

                        if (authorization.equals("no-subject")) {
                            return Future.succeededFuture(createSubjectLessClaims());
                        }

                        if (authorization.equals("Bearer proxyKey1")) {
                            return Future.failedFuture(new IdpNotFoundException("Idp not found"));
                        }

                        return Future.failedFuture("Not authorized");
                    });

            dial = new AiDial() {
                @Override
                protected LogStore createLogStore(AnalyticsSettings analyticsSettings, Supplier<Config> config) {
                    LogStore store = super.createLogStore(analyticsSettings, config);
                    analyticsStore = (GfLogStore) store;
                    return new LogStore() {
                        @Override
                        public void save(AnalyticsLogContext logContext) {
                            analyticsRows.add(logContext);
                            store.save(logContext);
                        }

                        @Override
                        public boolean isErrorRowsEnabled() {
                            return store.isErrorRowsEnabled();
                        }
                    };
                }
            };
            dial.setSettings(settings);
            dial.setGenerator(this::generate);
            dial.setClock(() -> time);
            dial.setAccessTokenValidator(validator);
            dial.start();
            serverPort = dial.getServerPort();
            apiKeyStore = dial.getProxy().getApiKeyStore();
            notificationService = dial.getProxy().getNotificationService();
            encryptionService = dial.getProxy().getEncryptionService();
            providerStorage = dial.getProxy().getStorage();

            Response response = send(HttpMethod.GET, "/v1/bucket", null, "");
            assertEquals(response.status, 200);
            bucket = new JsonObject(response.body).getString("bucket");
            assertNotNull(bucket);
        } catch (Throwable e) {
            destroy();
            throw e;
        }
    }

    static ExtractedClaims createClaims(String role) {
        return createClaims(role, null);
    }

    // The same claims as createClaims(role), with the project claim set, as a projectPath IdP would give.
    static ExtractedClaims createClaims(String role, String project) {
        ObjectNode claims = ProxyUtil.MAPPER.createObjectNode();
        claims.put("title", "Manager");
        return new ExtractedClaims(role, List.of(role), role, claims, project, role + " user", null, project != null);
    }

    // A user of role "user" with the subject sub in the token ("path:<sub>@<claim>", "nopath:<sub>"), from an IdP that
    // sets costObjectPath or not; the claim is absent for "path:<sub>@".
    static ExtractedClaims createSubjectClaims(String sub, String costObject, boolean costObjectPathSet) {
        ObjectNode claims = ProxyUtil.MAPPER.createObjectNode();
        claims.put("sub", sub);
        claims.put("title", "Manager");
        return new ExtractedClaims(sub, List.of("user"), sub, claims, costObject, sub + " user", null, costObjectPathSet);
    }

    // User "user" whose token carries the given roles ("roles:legal,dev").
    static ExtractedClaims createRolesClaims(String... roles) {
        return new ExtractedClaims("user", List.of(roles), "user", ProxyUtil.MAPPER.createObjectNode(), null, "user", null);
    }

    // User "user" with no roles whose identity provider gives the address ("email:boss@example.com").
    static ExtractedClaims createEmailClaims(String email) {
        return new ExtractedClaims("user", List.of(), "user", ProxyUtil.MAPPER.createObjectNode(), null, "user", email);
    }

    // User "user" with no roles whose token carries the given claim payload ("claims:{\"user_name\":\"test-user\"}").
    static ExtractedClaims createClaimsOf(String json) {
        ObjectNode claims = ProxyUtil.convertToObject(json, ObjectNode.class);
        return new ExtractedClaims("user", List.of(), "user", claims, null, "user", null);
    }

    // A workload (service-principal) JWT carrying an azp claim and no user roles.
    static ExtractedClaims createWorkloadClaims(String azp) {
        ObjectNode claims = ProxyUtil.MAPPER.createObjectNode();
        claims.put("azp", azp);
        return new ExtractedClaims(azp, List.of(), azp, claims, null, null, null);
    }

    // A token with neither a user id (no "sub") nor a project claim: nothing identifies the caller, so
    // features that need a per-principal bucket have nothing to work with.
    static ExtractedClaims createSubjectLessClaims() {
        return new ExtractedClaims(null, List.of(), "hash", ProxyUtil.MAPPER.createObjectNode(), null, null, null);
    }

    // Token carrying only Azure v1 appid (no azp) — used to assert the appid fallback is not honored.
    static ExtractedClaims createAppidClaims(String appid) {
        ObjectNode claims = ProxyUtil.MAPPER.createObjectNode();
        claims.put("appid", appid);
        return new ExtractedClaims(appid, List.of(), appid, claims, null, null, null);
    }

    static ApiKeyData createAdminAppKey() {
        ApiKeyData perRequestKey = new ApiKeyData();
        perRequestKey.setExtractedClaims(createClaims("admin"));
        perRequestKey.setSourceDeployment("testapp");
        perRequestKey.setTraceId("trace-id");
        return perRequestKey;
    }

    static ApiKeyData createAppKey(String user,
                                   Map<String, AutoSharedData> attachedToolSets) {
        ApiKeyData perRequestKey = new ApiKeyData();
        perRequestKey.setExtractedClaims(createClaims(user));
        perRequestKey.setSourceDeployment("testapp");
        perRequestKey.setAttachedDeployments(attachedToolSets);
        perRequestKey.setTraceId("trace-id");
        return perRequestKey;
    }

    @AfterEach
    void destroy() throws Exception {
        try {
            if (client != null) {
                client.close();
            }

            if (dial != null) {
                dial.stop();
            }
        } finally {
            if (redis != null) {
                redis.stop();
            }

            FileUtil.deleteDir(testDir);
            // the inline mock maker keeps every spy and mock, with its recorded calls, until cleared
            Mockito.framework().clearInlineMocks();
        }
    }

    /**
     * On Windows, has the proxy's storage retry the writes and deletions the JClouds filesystem provider fails while
     * it still holds a file open.
     */
    protected void installFilesystemRetries() {
        if (File.separatorChar == '\\') {
            replaceStorage(retryingStorage());
        }
    }

    /**
     * A new spy of the provider's storage that, on Windows, retries those calls.
     */
    protected BlobStorage retryingStorage() {
        BlobStorage storage = Mockito.spy(providerStorage);
        if (File.separatorChar != '\\') {
            return storage;
        }
        Mockito.doAnswer(invocation -> FileUtil.retryFilesystemCall(() -> callRealMethod(invocation))).when(storage)
                .store(Mockito.anyString(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(byte[].class));
        Mockito.doAnswer(invocation -> FileUtil.retryFilesystemCall(() -> callRealMethod(invocation))).when(storage)
                .copy(Mockito.anyString(), Mockito.anyString(), Mockito.any());
        Mockito.doAnswer(invocation -> FileUtil.retryFilesystemCall(() -> {
            callRealMethod(invocation);
            String path = invocation.getArgument(0);
            // The filesystem provider can log a failed deletion without throwing it
            if (providerStorage.exists(path)) {
                throw new FileSystemException(path, null, "Filesystem provider left the deleted blob in place");
            }
            return null;
        })).when(storage).delete(Mockito.anyString());
        return storage;
    }

    private void replaceStorage(BlobStorage storage) {
        replaceField(dial.getProxy(), Proxy.class, "storage", storage);
        replaceField(dial.getProxy().getResourceService(), ResourceService.class, "blobStore", storage);
        replaceField(dial.getProxy().getComplexResourceService(), ComplexResourceService.class, "blobStorage", storage);
    }

    @SneakyThrows
    private static void replaceField(Object owner, Class<?> type, String name, Object value) {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        field.set(owner, value);
    }

    @SneakyThrows
    private static Object callRealMethod(InvocationOnMock invocation) {
        return invocation.callRealMethod();
    }

    protected String generate() {
        return "0" + id++;
    }

    // Structurally valid Base64 that no key decrypts, standing in for a secret whose key is lost.
    protected static final String CORRUPTED_CIPHERTEXT = Base64.getEncoder().encodeToString(new byte[64]);
    private static final String CRLF = "\r\n";

    protected String userApplicationUrl(String role, String appName) throws Exception {
        Response bucket = send(HttpMethod.GET, "/v1/bucket", null, "", "authorization", role);
        assertEquals(200, bucket.status());
        return "applications/" + ProxyUtil.MAPPER.readTree(bucket.body()).get("bucket").asText() + "/" + appName;
    }

    protected String createPlainDynamicApp(String role, String appName) throws Exception {
        String appUrl = userApplicationUrl(role, appName);
        Response create = send(HttpMethod.PUT, "/v1/" + appUrl, null, """
                {"endpoint": "http://localhost:7001/v1/x", "display_name": "Mgmt App"}
                """, "authorization", role);
        assertEquals(200, create.status(), create::body);
        return appUrl;
    }

    /** The PKCE S256 challenge of {@code verifier}. */
    protected static String s256(String verifier) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
    }

    protected static Map<String, String> parseForm(String body) {
        Map<String, String> form = new HashMap<>();
        for (String pair : body.split("&")) {
            String[] parts = pair.split("=", 2);
            form.put(URLDecoder.decode(parts[0], StandardCharsets.UTF_8),
                    parts.length > 1 ? URLDecoder.decode(parts[1], StandardCharsets.UTF_8) : "");
        }
        return form;
    }

    protected String readStoredBlob(String url) {
        return dial.getProxy().getResourceService().getResource(ResourceDescriptorFactory.fromAnyUrl(url, encryptionService));
    }

    // Overwrites a stored toolset's secrets, bypassing the API's encrypt path, as a lost key or a copied blob would.
    protected void corruptStoredToolSetSecrets(String url) {
        corruptStoredAuthSettings(ResourceDescriptorFactory.fromAnyUrl(url, encryptionService), "/auth_settings");
    }

    // Replaces an encrypted field of a stored config entity (model, key, route) with an envelope no key decrypts.
    @SneakyThrows
    protected void corruptStoredEnvelope(ResourceDescriptor descriptor, String parentPointer, String fieldName) {
        ResourceService resourceService = dial.getProxy().getResourceService();
        JsonNode blob = ProxyUtil.MAPPER.readTree(resourceService.getResource(descriptor));
        ((ObjectNode) blob.at(parentPointer)).put(fieldName, "ENC[" + CORRUPTED_CIPHERTEXT + "]");
        resourceService.putResource(descriptor, blob.toString(), EtagHeader.ANY, null, false);
    }

    // The same for the auth_settings object found at authSettingsPointer (a JSON pointer) in the stored blob.
    @SneakyThrows
    protected void corruptStoredAuthSettings(ResourceDescriptor descriptor, String authSettingsPointer) {
        ResourceService resourceService = dial.getProxy().getResourceService();
        JsonNode blob = ProxyUtil.MAPPER.readTree(resourceService.getResource(descriptor));
        ObjectNode authSettings = (ObjectNode) blob.at(authSettingsPointer);
        authSettings.put("client_secret", CORRUPTED_CIPHERTEXT);
        if (authSettings.has("code_verifier")) {
            authSettings.put("code_verifier", CORRUPTED_CIPHERTEXT);
        }
        resourceService.putResource(descriptor, blob.toString(), EtagHeader.ANY, null, false);
    }

    /**
     * The listing metadata the blob store holds for the file {@code name} directly under {@code folderUrl},
     * read past the Redis cache. For a small resource it trails the cached document until the next sync.
     */
    protected ResourceItemMetadata storedBlobMetadata(String folderUrl, String name) {
        ResourceDescriptor folder = ResourceDescriptorFactory.fromAnyUrl(folderUrl, encryptionService);
        // recursive, as the metadata listing itself lists the blob store: it returns blobs only
        ResourceFolderMetadata listing = dial.getProxy().getResourceService().getFolderMetadata(folder, null, 1000, true);
        assertNotNull(listing, folderUrl);
        return listing.getItems().stream()
                .filter(item -> name.equals(item.getDescriptor().getName())
                        && folder.getUrl().equals(item.getDescriptor().getParent().getUrl()))
                .map(ResourceItemMetadata.class::cast)
                .findFirst()
                .orElseThrow(() -> new AssertionError(name + " is not stored under " + folderUrl));
    }

    /**
     * Rewrites a complex resource's marker document without {@code createdAt} / {@code updatedAt}, as markers
     * written before they carried timestamps. The write goes to the Redis cache; the marker blob is left as is.
     */
    @SneakyThrows
    protected void stripMarkerTimestamps(ResourceDescriptor marker) {
        ResourceService resourceService = dial.getProxy().getResourceService();
        ObjectNode document = (ObjectNode) ProxyUtil.MAPPER.readTree(resourceService.getResource(marker));
        document.remove(List.of("createdAt", "updatedAt"));
        resourceService.putResource(marker, document.toString(), EtagHeader.ANY, null, false);
    }

    /**
     * The item with {@code url} in a metadata listing response.
     */
    @SneakyThrows
    protected static JsonNode listedItem(Response listing, String url) {
        for (JsonNode item : ProxyUtil.MAPPER.readTree(listing.body()).get("items")) {
            if (url.equals(item.get("url").asText())) {
                return item;
            }
        }
        throw new AssertionError(url + " is not listed in " + listing.body());
    }

    /**
     * A timestamp field of a metadata JSON item, or null when the item has none.
     */
    protected static Long timestamp(JsonNode item, String field) {
        JsonNode value = item.get(field);
        return value == null || value.isNull() ? null : value.asLong();
    }

    /**
     * The {@code author} of an entity read answered with 200, or null when it has none.
     */
    protected static String authorOf(Response response) {
        verify(response, 200);
        return new JsonObject(response.body()).getString("author");
    }

    /**
     * The {@code owner} of a deployment read or listing entry answered with 200, or null when it has none.
     */
    protected static String ownerOf(Response response) {
        verify(response, 200);
        return new JsonObject(response.body()).getString("owner");
    }

    /**
     * Spins until the wall clock moves past the current millisecond, so the next write gets a later timestamp
     * than every write before it.
     */
    protected static void awaitNextMillisecond() {
        long now = System.currentTimeMillis();
        while (System.currentTimeMillis() <= now) {
            Thread.onSpinWait();
        }
    }

    /**
     * The analytics rows written so far, once there are at least {@code count}. Core writes a row after it has
     * answered, so a test that reads rows right after its request waits for them, up to five seconds.
     */
    List<AnalyticsLogContext> awaitAnalyticsRows(int count) {
        awaitCondition(() -> analyticsRows.size() >= count);
        return List.copyOf(analyticsRows);
    }

    @SneakyThrows
    ApiKeyData readKey(String key) {
        return apiKeyStore.getApiKeyData(key, null).toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    /**
     * Waits up to five seconds for {@code condition}, and fails the test when it does not hold by then.
     */
    @SneakyThrows
    static void awaitCondition(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("The condition did not hold within five seconds");
            }
            Thread.sleep(10);
        }
    }

    /**
     * The status of a chat completion to a deployment that does not exist, made through a host the test plugin recorded,
     * on the plugin's context: {@code 404} while the host's pass lasts, {@code 401} once it has ended.
     */
    @SneakyThrows
    static int callThrough(TestOriginPluginProvider.Host kept) {
        CompletableFuture<com.epam.aidial.core.plugin.Response> answer = new CompletableFuture<>();
        kept.context().runOnContext(ignored -> kept.host()
                .call(new Call("/openai/deployments/missing/chat/completions", MultiMap.caseInsensitiveMultiMap(),
                        ProxyUtil.MAPPER.createObjectNode().put("model", "m")))
                .onComplete(result -> {
                    if (result.succeeded()) {
                        result.result().cancel();
                        answer.complete(result.result());
                    } else {
                        answer.completeExceptionally(result.cause());
                    }
                }));
        return answer.get(5, TimeUnit.SECONDS).statusCode();
    }

    /**
     * A request with key {@code proxyKey1} sent over a socket of its own, so that closing the socket is a client going
     * away at once.
     */
    @SneakyThrows
    Socket openRequest(String path, String body, String... headers) {
        Socket socket = new Socket("localhost", serverPort);
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        StringBuilder head = new StringBuilder("POST " + path + " HTTP/1.1" + CRLF + "Host: localhost" + CRLF + "api-key: proxyKey1" + CRLF
                + "content-type: application/json" + CRLF + "content-length: " + bytes.length + CRLF);
        for (int i = 0; i < headers.length; i += 2) {
            head.append(headers[i]).append(": ").append(headers[i + 1]).append(CRLF);
        }
        OutputStream out = socket.getOutputStream();
        out.write(head.append(CRLF).toString().getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
        out.flush();
        return socket;
    }

    /**
     * Override in subclasses to inject additional settings overrides before {@code dial.start()}.
     * Default returns an empty JsonObject. Merged into the runtime settings via {@code mergeIn(true)}.
     */
    protected JsonObject additionalSettingsOverrides() {
        return new JsonObject();
    }

    /**
     * A rule that holds for a caller with any of the roles.
     */
    protected static List<Rule> rolesRule(String... roles) {
        Rule rule = new Rule();
        rule.setSource("roles");
        rule.setFunction(Rule.Function.EQUAL);
        rule.setTargets(List.of(roles));
        return List.of(rule);
    }

    /**
     * Sends a chat completion to {@code gpt-3-turbo} with one text attachment.
     */
    protected Response chatWithAttachment(String url, String authorization) {
        String body = new JsonObject().put("messages", new JsonArray().add(new JsonObject()
                .put("role", "user").put("content", "hi")
                .put("custom_content", new JsonObject().put("attachments", new JsonArray()
                        .add(new JsonObject().put("type", "text/plain").put("url", url)))))).encode();
        return send(HttpMethod.POST, "/openai/deployments/gpt-3-turbo/chat/completions", null, body,
                "authorization", authorization, "content-type", "application/json");
    }

    /**
     * Shares {@code url}, which "admin" owns, with "user" through an accepted invitation link.
     */
    protected void shareWithUser(String url, String permissions) {
        Response response = send(HttpMethod.POST, "/v1/ops/resource/share/create", null, """
                {"invitationType": "link", "resources": [{"url": "%s", "permissions": %s}]}
                """.formatted(url, permissions), "authorization", "admin");
        verify(response, 200);
        InvitationLink link = ProxyUtil.convertToObject(response.body(), InvitationLink.class);
        verify(send(HttpMethod.GET, link.invitationLink(), "accept=true", null, "authorization", "user"), 200);
    }

    static void verify(Response response, int status) {
        assertEquals(status, response.status(), () -> "Actual response body: " + response.body());
    }

    static void verify(Response response, int status, String body, String... headers) {
        assertEquals(status, response.status(), () -> "Actual response body: " + response.body());
        assertEquals(body, response.body());
        for (int i = 0; i < headers.length; i += 2) {
            String key = headers[i];
            String value = headers[i + 1];
            assertEquals(value, response.headers.get(key));
        }
    }

    static void verifyJson(Response response, int status, String body) {
        assertEquals(status, response.status());
        try {
            assertEquals(ProxyUtil.MAPPER.readTree(body).toPrettyString(), ProxyUtil.MAPPER.readTree(response.body()).toPrettyString());
        } catch (JsonProcessingException e) {
            throw new RuntimeException(e);
        }
    }

    static void verifyJsonNotExact(Response response, int status, String body) {
        assertEquals(status, response.status());
        verifyJsonNotExact(body, response.body);
    }

    static void verifyJsonNotExact(String expected, String actual) {
        try {
            JsonNode expectedTree = ProxyUtil.MAPPER.readTree(expected);
            JsonNode actualTree = ProxyUtil.MAPPER.readTree(actual);

            if (new NotExactComparator().compare(expectedTree, actualTree) != 0) {
                Assertions.assertEquals(expectedTree.toPrettyString(), actualTree.toPrettyString());
            }
        } catch (JsonProcessingException e) {
            throw new RuntimeException(e);
        }
    }

    static void verifyNotExact(Response response, int status, String part) {
        assertEquals(status, response.status());
        if (!response.body.contains(part)) {
            Assertions.fail("Body: " + response.body + ". Does not contains: " + part);
        }
    }

    Response resourceRequest(HttpMethod method, String resource) {
        return resourceRequest(method, resource, "");
    }

    Response resourceRequest(HttpMethod method, String resource, String body, String... headers) {
        return send(method, "/v1/conversations/" + bucket + resource, null, body, headers);
    }

    Response operationRequest(String path, String body, String... headers) {
        return send(HttpMethod.POST, path, null, body, headers);
    }

    Response metadata(String resource) {
        return send(HttpMethod.GET, "/v1/metadata/conversations/" + bucket + resource, null, "");
    }

    Response send(HttpMethod method, String path) {
        return send(method, path, null, "");
    }

    @SneakyThrows
    Response send(HttpMethod method, String path, String queryParams, String body, String... headers) {
        String uri = "http://127.0.0.1:" + serverPort + path + (queryParams != null ? "?" + queryParams : "");
        HttpUriRequest request = new HttpUriRequestBase(method.name(), URI.create(uri));

        for (int i = 0; i < headers.length; i += 2) {
            String key = headers[i];
            String value = headers[i + 1];
            request.setHeader(key, value);
        }

        if (!request.containsHeader("authorization") && !request.containsHeader("api-key")) {
            request.setHeader("api-key", "proxyKey1");
        }

        if (body != null) {
            request.setEntity(new StringEntity(body));
        }

        return client.execute(request, ResourceBaseTest::toResponse);
    }

    @SneakyThrows
    static Response toResponse(ClassicHttpResponse response) {
        int status = response.getCode();
        String answer = (response.getEntity() == null) ? null : EntityUtils.toString(response.getEntity());
        Map<String, String> responseHeaders = new HashMap<>();

        for (Header header : response.getHeaders()) {
            responseHeaders.put(header.getName(), header.getValue());
        }

        return new Response(status, answer, responseHeaders);
    }

    @SneakyThrows
    Response upload(HttpMethod method, String path, String queryParams, String body, String... headers) {
        String uri = "http://127.0.0.1:" + serverPort + path + (queryParams != null ? "?" + queryParams : "");
        HttpUriRequest request = new HttpUriRequestBase(method.name(), URI.create(uri));

        for (int i = 0; i < headers.length; i += 2) {
            String key = headers[i];
            String value = headers[i + 1];
            request.setHeader(key, value);
        }

        if (!request.containsHeader("authorization") && !request.containsHeader("api-key")) {
            request.setHeader("api-key", "proxyKey1");
        }

        if (body != null) {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            MultipartEntityBuilder builder = MultipartEntityBuilder.create();
            builder.setMode(HttpMultipartMode.LEGACY);
            builder.setCharset(StandardCharsets.UTF_8);
            builder.addBinaryBody("text", bytes, ContentType.TEXT_PLAIN, "file.txt");
            request.setEntity(builder.build());
        }

        return client.execute(request, response -> {
            int status = response.getCode();
            String answer = EntityUtils.toString(response.getEntity());
            Map<String, String> responseHeaders = new HashMap<>();

            for (Header header : response.getHeaders()) {
                responseHeaders.put(header.getName(), header.getValue());
            }

            return new Response(status, answer, responseHeaders);
        });
    }

    @SneakyThrows
    EventStream subscribe(String body, String... headers) {
        String uri = "http://127.0.0.1:" + serverPort + "/v1/ops/resource/subscribe";
        CompletableFuture<HttpClientRequest> requestFuture = new CompletableFuture<>();

        dial.getClient().request(new RequestOptions().setAbsoluteURI(uri).setMethod(HttpMethod.POST))
                .onSuccess(requestFuture::complete)
                .onFailure(requestFuture::completeExceptionally);

        HttpClientRequest request = requestFuture.get(10, TimeUnit.SECONDS);

        for (int i = 0; i < headers.length; i += 2) {
            String key = headers[i];
            String value = headers[i + 1];
            request.putHeader(key, value);
        }

        if (!request.headers().contains("authorization") && !request.headers().contains("api-key")) {
            request.putHeader("api-key", "proxyKey1");
        }

        CompletableFuture<HttpClientResponse> responseFuture = new CompletableFuture<>();
        request.send(body)
                .onSuccess(responseFuture::complete)
                .onFailure(responseFuture::completeExceptionally);

        HttpClientResponse response = responseFuture.get(10, TimeUnit.SECONDS);
        Assertions.assertEquals(200, response.statusCode());
        Assertions.assertEquals("text/event-stream", response.getHeader(HttpHeaders.CONTENT_TYPE));

        EventStream stream = new EventStream(response);
        response.handler(event -> {
            String text = event.toString(StandardCharsets.UTF_8);
            stream.add(text);
        });

        return stream;
    }

    protected record Response(int status, String body, Map<String, String> headers) {
        public boolean ok() {
            return status() == 200;
        }
    }

    static class EventStream implements AutoCloseable {
        AtomicBoolean active = new AtomicBoolean(true);
        BlockingQueue<String> events = new LinkedBlockingQueue<>();
        Semaphore heartbeats = new Semaphore(0);
        HttpClientResponse response;

        private EventStream(HttpClientResponse response) {
            this.response = response;
        }

        private void add(String event) {
            if (active.get()) {
                if (event.startsWith("data:")) {
                    Assertions.assertTrue(event.endsWith("\n\n"));
                    String message = event.substring("data:".length(), event.length() - "\n\n".length()).trim();
                    events.add(message);
                } else if (event.startsWith(":")) {
                    heartbeats.release();
                } else {
                    Assertions.fail("Expected either a data chunk or a comment, but got: " + event);
                }
            }
        }

        @SneakyThrows
        public String take() {
            String event = events.poll(10, TimeUnit.SECONDS);
            assertNotNull(event, "No event received");
            return event;
        }

        public int peekHeartbeats() {
            return heartbeats.availablePermits();
        }

        @SneakyThrows
        public boolean takeHeartbeat(long timeout, TimeUnit timeUnit) {
            return heartbeats.tryAcquire(timeout, timeUnit);
        }

        @Override
        @SneakyThrows
        public void close() {
            active.set(false);
            response.request().reset();
            Assertions.assertIterableEquals(List.of(), events);
        }
    }

    private static class NotExactComparator implements Comparator<JsonNode> {

        @Override
        public int compare(JsonNode expected, JsonNode actual) {
            if (expected == null && actual != null) {
                return -1;
            }

            if (expected != null && actual == null) {
                return -1;
            }

            if (expected.isTextual() && expected.asText().equals("@ignore")) {
                return 0;
            }

            if (expected.isObject() && actual.isObject()) {
                if (actual.size() != expected.size()) {
                    return -1;
                }

                for (Iterator<String> iterator = actual.fieldNames(); iterator.hasNext(); ) {
                    String name = iterator.next();
                    JsonNode left = expected.get(name);
                    JsonNode right = actual.get(name);

                    if (compare(left, right) != 0) {
                        return -1;
                    }
                }

                return 0;
            }

            if (expected.isArray() && actual.isArray()) {
                ArrayNode lefts = (ArrayNode) expected;
                ArrayNode rights = (ArrayNode) actual;

                if (lefts.size() != rights.size()) {
                    return -1;
                }

                for (JsonNode left : lefts) {
                    boolean equal = false;

                    for (JsonNode right : rights) {
                        if (compare(left, right) == 0) {
                            equal = true;
                            break;
                        }
                    }

                    if (!equal) {
                        return -1;
                    }
                }

                return 0;
            }

            return expected.equals(actual) ? 0 : -1;
        }
    }

    /** Runs {@code action} and returns the resource-dependency audit events it emitted for {@code appUrl}. */
    protected static List<String> captureAuditEvents(String appUrl, Runnable action) {
        Logger auditLogger = (Logger) LoggerFactory.getLogger("DIAL_RESOURCE_DEPS_AUDIT");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        auditLogger.addAppender(appender);
        try {
            action.run();
        } finally {
            auditLogger.detachAppender(appender);
        }
        return appender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .filter(message -> message.startsWith("event=resource_dependency_")
                        && message.contains("application_id=" + appUrl + " "))
                .toList();
    }

    /** The admin-consent POST body an administrator sends after reviewing {@code appUrl}'s current declaration. */
    protected String reviewedResources(String appUrl) {
        Response app = send(HttpMethod.GET, "/v1/" + appUrl, null, "", "authorization", "admin");
        verify(app, 200);
        JsonArray resources = new JsonArray();
        for (Object dependency : new JsonObject(app.body()).getJsonArray("resource_dependencies")) {
            JsonObject declared = (JsonObject) dependency;
            resources.add(new JsonObject()
                    .put("url", declared.getJsonObject("target").getString("url"))
                    .put("access", declared.getJsonArray("access")));
        }
        return new JsonObject().put("resources", resources).encode();
    }
}
