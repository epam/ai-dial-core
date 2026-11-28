package com.epam.aidial.core.server.config;

import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.DeploymentInterface;
import com.epam.aidial.core.config.GlobalSettings;
import com.epam.aidial.core.config.InterfaceMode;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.OrgUnitPermission;
import com.epam.aidial.core.config.OrgUnitRole;
import com.epam.aidial.core.config.ToolSet;
import com.epam.aidial.core.config.Translator;
import com.epam.aidial.core.config.TranslatorRef;
import com.epam.aidial.core.credentials.data.credentials.BucketInfo;
import com.epam.aidial.core.credentials.service.ResourceAuthSettingsEncryptionService;
import com.epam.aidial.core.server.plugin.PluginRegistry;
import com.epam.aidial.core.server.security.ApiKeyStore;
import com.epam.aidial.core.server.service.ExternalServiceService;
import com.epam.aidial.core.server.tracing.BackgroundOperationTracer;
import com.epam.aidial.core.server.util.DeploymentEndpointUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.data.ResourceEvent;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.LockService;
import com.epam.aidial.core.storage.service.ResourceService;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static com.epam.aidial.core.config.InterfaceType.ANTHROPIC_MESSAGES;
import static com.epam.aidial.core.config.InterfaceType.OPENAI_CHAT_COMPLETIONS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
public class MergedConfigStoreTest {

    private static final String INVALID_MODEL_NAME = "model-with-unservable-interface";

    @Mock
    private Vertx vertx;
    @Mock
    private AsyncTaskExecutor taskExecutor;
    @Mock
    private ResourceService resourceService;
    @Mock
    private ApiKeyStore apiKeyStore;
    @Mock
    private SecretFieldProcessor secretFieldProcessor;
    @Mock
    private FileConfigStore fileConfigStore;
    @Mock
    private LockService lockService;
    @Mock
    private ExternalServiceService externalServiceService;
    @Mock
    private ResourceAuthSettingsEncryptionService resourceAuthSettingsEncryptionService;

    private static BackgroundOperationTracer mockBackgroundTracer() {
        BackgroundOperationTracer tracer = org.mockito.Mockito.mock(BackgroundOperationTracer.class);
        lenient().when(tracer.traceFuture(any())).thenAnswer(inv -> {
            Supplier<Future<?>> supplier = inv.getArgument(0);
            return supplier.get();
        });
        return tracer;
    }

    @BeforeEach
    public void setUpLockService() {
        // Pass-through mock: invoke the supplied action without any actual locking. Real distributed
        // serialization is covered by AdminReadSerializationTest; these unit tests assert orthogonal logic.
        lenient().when(lockService.underBucketLocks(any(), any()))
                .thenAnswer(inv -> ((Supplier<?>) inv.getArgument(1)).get());
        // MergedConfigStore adopts ApiKeyStore's mutation lock; mock must supply a real one.
        lenient().when(apiKeyStore.getMutationLock()).thenReturn(new ReentrantLock());
    }

    @Test
    public void testReplicaTypesArePublishedOnResourceTopic() {
        int replicated = 0;
        for (ResourceTypes type : ResourceTypes.values()) {
            if (MergedConfigStore.isManagedEventUrl(type.urlSegment() + "/platform/x")) {
                assertTrue(ResourceTypes.EVENT_TYPES.contains(type), type.name());
                replicated++;
            }
        }
        assertTrue(replicated > 0);
    }

    @Test
    public void testRebuildKeepsTranslatorsSoNamedReferencesResolve() {
        // translators are a managed, blob-scanned type like models/interceptors — dropped here, every
        // deployment referencing one by name would serve nothing on that interface
        Config fileConfig = new Config();
        fileConfig.setTranslators(Map.of("anthropicMessagesToOpenaiChatCompletions",
                new Translator(ANTHROPIC_MESSAGES, OPENAI_CHAT_COMPLETIONS, "http://localhost:5002/to-chat-completions")));
        DeploymentInterface anthropic = new DeploymentInterface();
        anthropic.setMode(InterfaceMode.TRANSLATOR);
        anthropic.setTranslator(TranslatorRef.named("anthropicMessagesToOpenaiChatCompletions"));
        Model model = new Model();
        model.setBaseUrl("http://localhost:6001");
        model.setInterfaces(Map.of(
                "openaiChatCompletions", new DeploymentInterface(),
                "anthropicMessages", anthropic));
        fileConfig.setModels(new LinkedHashMap<>(Map.of("openai-gpt-5.4-mini", model)));
        when(fileConfigStore.get()).thenReturn(fileConfig);

        MergedConfigStore store = new MergedConfigStore(
                vertx, taskExecutor, resourceService, apiKeyStore, new PlatformEntityLocationStrategy(),
                secretFieldProcessor, lockService, MergedConfigStore.MODE_ABORT,
                externalServiceService, resourceAuthSettingsEncryptionService, mockBackgroundTracer());
        store.init(fileConfigStore);

        Config config = store.get();

        assertEquals(1, config.getTranslators().size());
        Model merged = config.getModels().get("openai-gpt-5.4-mini");
        assertEquals("http://localhost:5002/to-chat-completions",
                DeploymentEndpointUtil.resolveServingEndpoint(merged, InterfaceType.ANTHROPIC_MESSAGES, config.getTranslators()));
        assertEquals("http://localhost:6001",
                DeploymentEndpointUtil.resolveServingEndpoint(merged, InterfaceType.OPENAI_CHAT_COMPLETIONS, config.getTranslators()));
    }

    @Test
    public void testRejectsNullBackgroundTracer() {
        NullPointerException error = assertThrows(NullPointerException.class, () -> new MergedConfigStore(
                vertx, taskExecutor, resourceService, apiKeyStore, new PlatformEntityLocationStrategy(),
                secretFieldProcessor, lockService, MergedConfigStore.MODE_ABORT,
                externalServiceService, resourceAuthSettingsEncryptionService, null));

        assertEquals("backgroundTracer must not be null", error.getMessage());
    }

    @Test
    public void testOrgUnitRolesSurviveTheRebuildAndEveryWrite() {
        Config fileConfig = new Config();
        Map<String, OrgUnitRole> roles = Map.of("auditor",
                new OrgUnitRole("Reads files", List.of(new OrgUnitPermission(List.of("read"), "files/**"))));
        fileConfig.setOrgUnitRoles(roles);
        when(fileConfigStore.get()).thenReturn(fileConfig);

        MergedConfigStore store = new MergedConfigStore(
                vertx, taskExecutor, resourceService, apiKeyStore, new PlatformEntityLocationStrategy(),
                secretFieldProcessor, lockService, MergedConfigStore.MODE_ABORT,
                externalServiceService, resourceAuthSettingsEncryptionService, mockBackgroundTracer());
        store.init(fileConfigStore);

        assertEquals(roles, store.get().getOrgUnitRoles());
        assertEquals(roles, store.applySettingsWrite(new GlobalSettings()).getOrgUnitRoles());
        assertEquals(roles, store.applySettingsDelete().getOrgUnitRoles());
    }

    @Test
    public void testRequestRebuildIsNoOpBeforeInit() {
        MergedConfigStore store = new MergedConfigStore(
                vertx, taskExecutor, resourceService, apiKeyStore, new PlatformEntityLocationStrategy(),
                secretFieldProcessor, lockService, MergedConfigStore.MODE_ABORT,
                externalServiceService, resourceAuthSettingsEncryptionService, mockBackgroundTracer());

        store.requestRebuild();
        store.requestRebuild();

        verify(vertx, never()).setTimer(anyLong(), any());
        verify(vertx, never()).cancelTimer(anyLong());
    }

    @Test
    public void testRebuildNowCancelsPendingTimer() {
        long sentinelTimerId = 42L;
        when(vertx.setTimer(anyLong(), any())).thenReturn(sentinelTimerId);
        when(fileConfigStore.get()).thenReturn(new Config());

        MergedConfigStore store = new MergedConfigStore(
                vertx, taskExecutor, resourceService, apiKeyStore, new PlatformEntityLocationStrategy(),
                secretFieldProcessor, lockService, MergedConfigStore.MODE_ABORT,
                externalServiceService, resourceAuthSettingsEncryptionService, mockBackgroundTracer());
        store.init(fileConfigStore);

        store.requestRebuild();
        Config rebuilt = store.rebuildNow();

        verify(vertx, times(1)).cancelTimer(eq(sentinelTimerId));
        org.junit.jupiter.api.Assertions.assertNotNull(rebuilt);
    }

    @Test
    public void testRebuildNowUnderBucketLocksDoesNotTakeTheLocksAgain() {
        when(fileConfigStore.get()).thenReturn(new Config());

        MergedConfigStore store = new MergedConfigStore(
                vertx, taskExecutor, resourceService, apiKeyStore, new PlatformEntityLocationStrategy(),
                secretFieldProcessor, lockService, MergedConfigStore.MODE_ABORT,
                externalServiceService, resourceAuthSettingsEncryptionService, mockBackgroundTracer());
        store.init(fileConfigStore);

        Config rebuilt = store.rebuildNowUnderBucketLocks();

        org.junit.jupiter.api.Assertions.assertNotNull(rebuilt);
        // a caller inside the system import's replace phase already holds ADMIN_BUCKET_LOCATIONS: taking them
        // again here would spin on the lease it is itself holding
        verify(lockService, never()).underBucketLocks(any(), any());
    }

    @Test
    public void testRebuildNowStillTakesTheLocks() {
        when(fileConfigStore.get()).thenReturn(new Config());

        MergedConfigStore store = new MergedConfigStore(
                vertx, taskExecutor, resourceService, apiKeyStore, new PlatformEntityLocationStrategy(),
                secretFieldProcessor, lockService, MergedConfigStore.MODE_ABORT,
                externalServiceService, resourceAuthSettingsEncryptionService, mockBackgroundTracer());
        store.init(fileConfigStore);

        Config rebuilt = store.rebuildNow();

        org.junit.jupiter.api.Assertions.assertNotNull(rebuilt);
        verify(lockService, times(1)).underBucketLocks(eq(MergedConfigStore.ADMIN_BUCKET_LOCATIONS), any());
    }

    @Test
    public void testRebuildMaterializesPlatformApplicationWithDecryptedSecrets() {
        ResourceDescriptor appDescriptor = ResourceDescriptorFactory.fromDecoded(
                ResourceTypes.APPLICATION, "platform", "platform/", "my-app");
        String appBody = "{\"endpoint\":\"http://localhost/completions\"}";
        stubListResources(ResourceTypes.APPLICATION,
                List.of(Pair.of(new ResourceItemMetadata(appDescriptor), appBody)));
        when(fileConfigStore.get()).thenReturn(new Config());

        MergedConfigStore store = new MergedConfigStore(
                vertx, taskExecutor, resourceService, apiKeyStore, new PlatformEntityLocationStrategy(),
                secretFieldProcessor, lockService, MergedConfigStore.MODE_ABORT,
                externalServiceService, resourceAuthSettingsEncryptionService, mockBackgroundTracer());
        store.init(fileConfigStore);

        Config config = store.get();
        Application materialized = config.getApplications().get("my-app");
        assertEquals("http://localhost/completions", materialized.getEndpoint());
        verify(externalServiceService).decryptSecrets(
                argThat(d -> "platform".equals(d.getBucketName())), eq(materialized));
    }

    @Test
    public void testRebuildMaterializesPlatformToolSetWithDecryptedAuthSettings() {
        ResourceDescriptor toolSetDescriptor = ResourceDescriptorFactory.fromDecoded(
                ResourceTypes.TOOL_SET, "platform", "platform/", "my-toolset");
        String toolSetBody = "{\"transport\":\"http\",\"endpoint\":\"http://localhost:9876\","
                + "\"auth_settings\":{\"client_secret\":\"ENC[abc]\"}}";
        stubListResources(ResourceTypes.TOOL_SET,
                List.of(Pair.of(new ResourceItemMetadata(toolSetDescriptor), toolSetBody)));
        when(fileConfigStore.get()).thenReturn(new Config());

        MergedConfigStore store = new MergedConfigStore(
                vertx, taskExecutor, resourceService, apiKeyStore, new PlatformEntityLocationStrategy(),
                secretFieldProcessor, lockService, MergedConfigStore.MODE_ABORT,
                externalServiceService, resourceAuthSettingsEncryptionService, mockBackgroundTracer());
        store.init(fileConfigStore);

        Config config = store.get();
        ToolSet materialized = config.getToolsets().get("my-toolset");
        assertEquals("http://localhost:9876", materialized.getEndpoint());
        verify(resourceAuthSettingsEncryptionService).decrypt(
                eq(toolSetDescriptor.getUrl()), any(BucketInfo.class), eq(materialized.getAuthSettings()));
    }

    @Test
    public void testRebuildRecordsInvalidEntityOnApplicationDecryptFailure() {
        ResourceDescriptor appDescriptor = ResourceDescriptorFactory.fromDecoded(
                ResourceTypes.APPLICATION, "platform", "platform/", "bad-app");
        String appBody = "{\"endpoint\":\"http://localhost/completions\"}";
        stubListResources(ResourceTypes.APPLICATION,
                List.of(Pair.of(new ResourceItemMetadata(appDescriptor), appBody)));
        when(fileConfigStore.get()).thenReturn(new Config());
        doThrow(new RuntimeException("decrypt failed"))
                .when(externalServiceService).decryptSecrets(any(), any());

        MergedConfigStore store = new MergedConfigStore(
                vertx, taskExecutor, resourceService, apiKeyStore, new PlatformEntityLocationStrategy(),
                secretFieldProcessor, lockService, MergedConfigStore.MODE_SKIP,
                externalServiceService, resourceAuthSettingsEncryptionService, mockBackgroundTracer());
        store.init(fileConfigStore);

        Config config = store.get();
        assertTrue(config.getApplications().isEmpty(), "decrypt-failed entity must not enter merged Config");
        assertTrue(store.getInvalidEntities().get(ResourceTypes.APPLICATION).containsKey("applications/platform/bad-app"));
    }

    private void stubListResources(ResourceTypes type, List<Pair<ResourceItemMetadata, String>> items) {
        lenient().when(resourceService.listResources(any(), any())).thenReturn(List.of());
        lenient().when(resourceService.listResources(
                argThat(descriptor -> descriptor != null && descriptor.getType() == type
                        && "platform".equals(descriptor.getBucketName())),
                any())).thenReturn(items);
    }

    @Test
    public void testListenerSelfEventIsSkipped() {
        when(fileConfigStore.get()).thenReturn(new Config());
        Consumer<ResourceEvent> listener = registerAndCaptureListener("pod-self");

        listener.accept(new ResourceEvent()
                .setUrl("models/platform/gpt-4")
                .setAction(ResourceEvent.Action.CREATE)
                .setSenderPodId("pod-self"));

        verify(vertx, never()).setTimer(anyLong(), any());
    }

    @Test
    public void testListenerOtherPodManagedTypeDispatchesReplicaApply() {
        when(fileConfigStore.get()).thenReturn(new Config());
        when(taskExecutor.submit(any())).thenReturn(Future.succeededFuture(null));
        Consumer<ResourceEvent> listener = registerAndCaptureListener("pod-self");

        listener.accept(new ResourceEvent()
                .setUrl("models/platform/gpt-4")
                .setAction(ResourceEvent.Action.UPDATE)
                .setSenderPodId("pod-other"));

        verify(taskExecutor, times(1)).submit(any());
    }

    @Test
    public void testListenerOtherPodNonManagedTypeIsSkipped() {
        when(fileConfigStore.get()).thenReturn(new Config());
        Consumer<ResourceEvent> listener = registerAndCaptureListener("pod-self");

        listener.accept(new ResourceEvent()
                .setUrl("conversations/some-bucket/some-id")
                .setAction(ResourceEvent.Action.UPDATE)
                .setSenderPodId("pod-other"));

        verify(vertx, never()).setTimer(anyLong(), any());
    }

    @Test
    public void testListenerMalformedUrlIsSkipped() {
        when(fileConfigStore.get()).thenReturn(new Config());
        Consumer<ResourceEvent> listener = registerAndCaptureListener("pod-self");

        listener.accept(new ResourceEvent()
                .setUrl("not-a-valid-url")
                .setAction(ResourceEvent.Action.CREATE)
                .setSenderPodId("pod-other"));

        verify(vertx, never()).setTimer(anyLong(), any());
    }

    @Test
    public void testListenerNullSenderPodIdTreatedAsForeign() {
        when(fileConfigStore.get()).thenReturn(new Config());
        when(taskExecutor.submit(any())).thenReturn(Future.succeededFuture(null));
        Consumer<ResourceEvent> listener = registerAndCaptureListener("pod-self");

        listener.accept(new ResourceEvent()
                .setUrl("interceptors/platform/foo")
                .setAction(ResourceEvent.Action.CREATE));

        verify(taskExecutor, times(1)).submit(any());
    }

    @Test
    public void testSkipOnStartupRecordsInvalidBlobModelInsteadOfFailingInit() {
        stubInvalidInterfaceModel(INVALID_MODEL_NAME);
        when(fileConfigStore.get()).thenReturn(new Config());

        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP_ON_STARTUP);
        store.init(fileConfigStore);

        assertFalse(store.get().getModels().containsKey(INVALID_MODEL_NAME));
        Map<String, InvalidEntityRecord> invalidModels = store.getInvalidEntities().get(ResourceTypes.MODEL);
        assertEquals(1, invalidModels.size());
        InvalidEntityRecord record = invalidModels.get("models/platform/" + INVALID_MODEL_NAME);
        assertTrue(record.getReason().contains("declares no base_url"), record::getReason);
    }

    @Test
    public void testSkipOnStartupAbortsRebuildAfterInit() {
        when(fileConfigStore.get()).thenReturn(new Config());
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP_ON_STARTUP);
        store.init(fileConfigStore);
        assertTrue(store.getInvalidEntities().isEmpty());

        // The same entity that boots fine now arrives on a post-startup rebuild: skipping is over.
        stubInvalidInterfaceModel(INVALID_MODEL_NAME);
        Config before = store.get();

        assertThrows(InvalidEntityException.class, store::rebuildNow);
        assertSame(before, store.get());
        assertTrue(store.getInvalidEntities().isEmpty());
    }

    @Test
    public void testModeIsCaseInsensitiveAndUnknownFallsBackToAbort() {
        assertEquals(MergedConfigStore.MODE_SKIP_ON_STARTUP, newStore("SKIPONSTARTUP").getOnInvalidEntity());
        assertEquals(MergedConfigStore.MODE_SKIP, newStore("SKIP").getOnInvalidEntity());
        assertEquals(MergedConfigStore.MODE_ABORT, newStore("skip-on-boot").getOnInvalidEntity());
        assertEquals(MergedConfigStore.MODE_ABORT, newStore(null).getOnInvalidEntity());
    }

    private MergedConfigStore newStore(String onInvalidEntity) {
        return new MergedConfigStore(
                vertx, taskExecutor, resourceService, apiKeyStore, new PlatformEntityLocationStrategy(),
                secretFieldProcessor, lockService, onInvalidEntity,
                externalServiceService, resourceAuthSettingsEncryptionService, mockBackgroundTracer());
    }

    // Semantic violation, not a parse error (those skip in every mode): an interface with no provider url.
    private void stubInvalidInterfaceModel(String name) {
        ResourceDescriptor descriptor = ResourceDescriptorFactory.fromDecoded(
                ResourceTypes.MODEL, "platform", "platform/", name);
        stubListResources(ResourceTypes.MODEL, List.of(Pair.of(new ResourceItemMetadata(descriptor),
                "{\"type\":\"chat\",\"interfaces\":{\"openai_chat_completions\":{}}}")));
    }

    @SuppressWarnings("unchecked")
    private Consumer<ResourceEvent> registerAndCaptureListener(String thisPodId) {
        MergedConfigStore store = new MergedConfigStore(
                vertx, taskExecutor, resourceService, apiKeyStore, new PlatformEntityLocationStrategy(),
                secretFieldProcessor, lockService, MergedConfigStore.MODE_ABORT, false, thisPodId, PluginRegistry.EMPTY,
                externalServiceService, resourceAuthSettingsEncryptionService, mockBackgroundTracer());
        store.init(fileConfigStore);

        ArgumentCaptor<Consumer<ResourceEvent>> captor = ArgumentCaptor.forClass(Consumer.class);
        verify(resourceService).subscribeAllResources(captor.capture());
        return captor.getValue();
    }
}
