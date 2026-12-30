package com.epam.aidial.core.server.service.dependency;

import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.AliasTarget;
import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.Router;
import com.epam.aidial.core.credentials.service.ResourceAuthSettingsEncryptionService;
import com.epam.aidial.core.server.config.FileConfigStore;
import com.epam.aidial.core.server.config.MergedConfigStore;
import com.epam.aidial.core.server.config.PlatformBlobPaths;
import com.epam.aidial.core.server.config.PlatformBlobPathsTestSupport;
import com.epam.aidial.core.server.config.PlatformEntityLocationStrategy;
import com.epam.aidial.core.server.config.SecretFieldProcessor;
import com.epam.aidial.core.server.security.ApiKeyStore;
import com.epam.aidial.core.server.service.ExternalServiceService;
import com.epam.aidial.core.server.tracing.BackgroundOperationTracer;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.data.MetadataBase;
import com.epam.aidial.core.storage.data.ResourceFolderMetadata;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.LockService;
import com.epam.aidial.core.storage.service.ResourceService;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;

/**
 * Shared harness of the tests that drive a real {@link MergedConfigStore} over a mocked file store and a mocked {@link ResourceService}.
 * A blob listed through {@link #stubBlobs} is seen by the rebuild, whose platform blob paths the store then holds; a lag between those
 * paths and the storage is set up with {@link #scanningPathsOver}.
 */
@ExtendWith(MockitoExtension.class)
abstract class MergedConfigStoreTestSupport {

    static final String FILE_ENDPOINT = "http://file.example/v1";
    static final String BLOB_ENDPOINT = "http://blob.example/v1";

    @Mock
    protected Vertx vertx;
    @Mock
    protected AsyncTaskExecutor taskExecutor;
    @Mock
    protected ResourceService resourceService;
    @Mock
    protected ApiKeyStore apiKeyStore;
    @Mock
    protected SecretFieldProcessor secretFieldProcessor;
    @Mock
    protected FileConfigStore fileConfigStore;
    @Mock
    protected LockService lockService;
    @Mock
    protected ExternalServiceService externalServiceService;
    @Mock
    protected ResourceAuthSettingsEncryptionService resourceAuthSettingsEncryptionService;

    protected ReentrantLock mutationLock;

    @BeforeEach
    void stubLockingAndExistence() {
        lenient().when(lockService.underBucketLocks(any(), any()))
                .thenAnswer(inv -> ((Supplier<?>) inv.getArgument(1)).get());
        mutationLock = new ReentrantLock();
        lenient().when(apiKeyStore.getMutationLock()).thenReturn(mutationLock);
        lenient().when(resourceService.hasResource(any())).thenReturn(false);
        PlatformBlobPathsTestSupport.givenListedBlobsExist(resourceService);
    }

    protected void fileConfigIs(Config file) {
        lenient().when(fileConfigStore.get()).thenReturn(file);
    }

    protected static Config fileConfig(Model model, String name) {
        Config config = new Config();
        config.setModels(new LinkedHashMap<>(Map.of(name, model)));
        return config;
    }

    protected static Config fileConfig(Router router, String name) {
        Config config = new Config();
        config.setRouters(new LinkedHashMap<>(Map.of(name, router)));
        return config;
    }

    protected static Config fileConfig(Alias alias, String name) {
        Config config = new Config();
        config.setAliases(new LinkedHashMap<>(Map.of(name, alias)));
        return config;
    }

    protected static Model model(String endpoint) {
        Model model = new Model();
        model.setEndpoint(endpoint);
        return model;
    }

    protected static Application appWithEndpoint(String endpoint) {
        Application application = new Application();
        application.setEndpoint(endpoint);
        return application;
    }

    protected static String modelBody(String endpoint) {
        return "{\"type\":\"chat\",\"endpoint\":\"" + endpoint + "\"}";
    }

    protected static Router router() {
        Router router = new Router();
        router.setBaseUrl("http://router.example");
        return router;
    }

    protected static String routerBody() {
        return "{\"baseUrl\":\"http://router.example\"}";
    }

    protected static Alias alias() {
        Alias alias = new Alias();
        alias.setTarget(new AliasTarget().setPath("models/m"));
        return alias;
    }

    protected static String aliasBody() {
        return "{\"target\":{\"path\":\"models/m\"}}";
    }

    /** The body of a Router or of an Alias, the two Deployment types that the tests of the blob paths write. */
    protected static String bodyOf(ResourceTypes type) {
        return type == ResourceTypes.ALIAS ? aliasBody() : routerBody();
    }

    protected static Object entityOf(ResourceTypes type) {
        return type == ResourceTypes.ALIAS ? alias() : router();
    }

    protected static String applicationBody(String endpoint) {
        return "{\"endpoint\":\"" + endpoint + "\"}";
    }

    protected static String interceptorBody(String endpoint) {
        return "{\"endpoint\":\"" + endpoint + "\"}";
    }

    protected record Blob(ResourceTypes type, String name, String body) {
    }

    protected static Blob blob(ResourceTypes type, String name, String body) {
        return new Blob(type, name, body);
    }

    protected static ResourceDescriptor platformDescriptor(ResourceTypes type, String name) {
        return ResourceDescriptorFactory.fromDecoded(type, "platform", "platform/", name);
    }

    /** Makes the rebuild list exactly these platform blobs. */
    protected void stubBlobs(Blob... blobs) {
        lenient().when(resourceService.listResources(any(), any())).thenReturn(List.of());
        Map<ResourceTypes, List<Pair<ResourceItemMetadata, String>>> byType = new LinkedHashMap<>();
        for (Blob blob : blobs) {
            byType.computeIfAbsent(blob.type(), t -> new ArrayList<>())
                    .add(Pair.of(new ResourceItemMetadata(platformDescriptor(blob.type(), blob.name())), blob.body()));
        }
        byType.forEach((type, items) -> lenient().when(resourceService.listResources(
                argThat(descriptor -> descriptor != null && descriptor.getType() == type
                        && "platform".equals(descriptor.getBucketName())),
                any())).thenReturn(items));
    }

    /**
     * Paths that have not seen any rebuild, so that they scan the storage when asked, and the storage holds exactly these platform blobs:
     * what a blob written after the rebuild, or removed after it, looks like.
     */
    protected PlatformBlobPaths scanningPathsOver(Blob... blobs) {
        Map<ResourceTypes, List<MetadataBase>> byType = new LinkedHashMap<>();
        for (Blob blob : blobs) {
            byType.computeIfAbsent(blob.type(), t -> new ArrayList<>()).add(new ResourceItemMetadata(platformDescriptor(blob.type(), blob.name())));
        }
        lenient().when(resourceService.getFolderMetadata(any(), any(), anyInt(), eq(true))).thenAnswer(invocation -> {
            ResourceDescriptor folder = invocation.getArgument(0);
            return new ResourceFolderMetadata(folder, byType.getOrDefault((ResourceTypes) folder.getType(), List.of()), null);
        });
        return PlatformBlobPathsTestSupport.createScanning(resourceService);
    }

    /** Makes {@code getResource} return this body for the platform descriptor, as a replica event handler reads it. */
    protected void platformBlobBodyIs(ResourceTypes type, String name, String body) {
        lenient().when(resourceService.getResource(argThat(descriptor -> descriptor != null
                && descriptor.getType() == type
                && "platform".equals(descriptor.getBucketName())
                && name.equals(descriptor.getName())))).thenReturn(body);
    }

    protected MergedConfigStore newStore(String mode) {
        MergedConfigStore store = newUninitializedStore(mode);
        store.init(fileConfigStore);
        return store;
    }

    /** A store that has not rebuilt anything yet: before {@code init}. */
    protected MergedConfigStore newUninitializedStore(String mode) {
        return new MergedConfigStore(
                vertx, taskExecutor, resourceService, apiKeyStore, new PlatformEntityLocationStrategy(),
                secretFieldProcessor, lockService, mode,
                externalServiceService, resourceAuthSettingsEncryptionService, mockBackgroundTracer());
    }

    private static BackgroundOperationTracer mockBackgroundTracer() {
        BackgroundOperationTracer tracer = org.mockito.Mockito.mock(BackgroundOperationTracer.class);
        lenient().when(tracer.traceFuture(any())).thenAnswer(inv -> {
            Supplier<Future<?>> supplier = inv.getArgument(0);
            return supplier.get();
        });
        return tracer;
    }
}
