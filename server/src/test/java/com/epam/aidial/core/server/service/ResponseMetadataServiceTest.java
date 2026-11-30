package com.epam.aidial.core.server.service;

import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.ResponseMetadata;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.server.util.ResponseIdUtil;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.data.NodeType;
import com.epam.aidial.core.storage.data.ResourceFolderMetadata;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import com.epam.aidial.core.storage.util.EtagHeader;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
public class ResponseMetadataServiceTest {

    private static final long DEFAULT_TTL = 30L * 24 * 60 * 60 * 1000;
    private static final String RESPONSE_ID = "dial_deploy1_uuid-abc";
    private static final ResourceDescriptor NEW_DESCRIPTOR = ResponseIdUtil.getResponseMetadataDescriptor(RESPONSE_ID);
    private static final ResourceDescriptor LEGACY_DESCRIPTOR = ResponseIdUtil.getResponseMappingDescriptor(RESPONSE_ID);
    private static final ResourceDescriptor NEW_ROOT = descriptor(ResourceTypes.RESPONSE_METADATA, null);
    private static final ResourceDescriptor LEGACY_ROOT = descriptor(ResourceTypes.RESPONSE_MAPPING, null);
    private static final String METADATA_JSON = """
            {"upstreamResponseId":"origin-id","upstreamKey":"upstream-id","deploymentName":"deploy1",
             "initiatorBucket":"Users/test-user/","router":"answer-name"}
            """;

    @Mock
    private Supplier<String> generator;

    @Mock
    private ResourceService resourceService;

    @Mock
    private Vertx vertx;

    @Mock
    private AsyncTaskExecutor taskExecutor;

    private ResponseMetadataService service;

    @BeforeEach
    void setUp() {
        service = new ResponseMetadataService(vertx, generator, resourceService);
    }

    @Test
    void testSaveWritesNewNamespace() {
        ProxyContext context = createContext("deploy1");
        when(generator.get()).thenReturn("uuid-abc");

        assertEquals(RESPONSE_ID, service.saveMetadata(context, metadata("deploy1")));

        ArgumentCaptor<String> jsonCaptor = ArgumentCaptor.captor();
        verify(resourceService).putResource(eq(NEW_DESCRIPTOR), jsonCaptor.capture(), eq(EtagHeader.NEW_ONLY));
        assertEquals(new JsonObject(METADATA_JSON), new JsonObject(jsonCaptor.getValue()));
        verify(generator).get();
        verifyNoMoreInteractions(resourceService, generator);
    }

    @ParameterizedTest
    @ValueSource(strings = {"gpt-4", "my_model", "applications/bucket/my_app"})
    void testSaveGetDeleteRoundTrip(String deploymentName) {
        ProxyContext context = createContext(deploymentName);
        when(generator.get()).thenReturn("uuid-abc");
        Map<ResourceDescriptor, String> records = new HashMap<>();
        when(resourceService.putResource(any(), anyString(), eq(EtagHeader.NEW_ONLY))).thenAnswer(inv -> {
            records.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        });
        when(resourceService.getResource(any())).thenAnswer(inv -> records.get(inv.getArgument(0)));
        when(resourceService.deleteResource(any(), eq(EtagHeader.ANY))).thenAnswer(inv -> records.remove(inv.getArgument(0)) != null);
        ResponseMetadata metadata = metadata(deploymentName);

        String responseId = service.saveMetadata(context, metadata);
        assertEquals("dial_" + deploymentName + "_uuid-abc", responseId);
        assertEquals(metadata, service.getMetadata(responseId));
        service.deleteMetadata(responseId);
        assertNull(service.getMetadata(responseId));
        assertTrue(records.isEmpty());

        ResourceDescriptor newDescriptor = ResponseIdUtil.getResponseMetadataDescriptor(responseId);
        ResourceDescriptor legacyDescriptor = ResponseIdUtil.getResponseMappingDescriptor(responseId);
        verify(resourceService).putResource(eq(newDescriptor), anyString(), eq(EtagHeader.NEW_ONLY));
        verify(resourceService, times(2)).getResource(newDescriptor);
        verify(resourceService).getResource(legacyDescriptor);
        verify(resourceService).deleteResource(newDescriptor, EtagHeader.ANY);
        verify(resourceService).deleteResource(legacyDescriptor, EtagHeader.ANY);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testSaveOmitsAbsentRouter() {
        ProxyContext context = createContext("deploy1");
        when(generator.get()).thenReturn("uuid-abc");
        ResponseMetadata metadata = metadata("deploy1");
        metadata.setRouter(null);

        service.saveMetadata(context, metadata);

        ArgumentCaptor<String> jsonCaptor = ArgumentCaptor.captor();
        verify(resourceService).putResource(eq(NEW_DESCRIPTOR), jsonCaptor.capture(), eq(EtagHeader.NEW_ONLY));
        JsonObject expected = new JsonObject(METADATA_JSON);
        expected.remove("router");
        assertEquals(expected, new JsonObject(jsonCaptor.getValue()));
        assertEquals(metadata, ProxyUtil.convertToObject(jsonCaptor.getValue(), ResponseMetadata.class));
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testReadNewMetadataSkipsLegacy() {
        when(resourceService.getResource(NEW_DESCRIPTOR)).thenReturn(METADATA_JSON);

        assertEquals(metadata("deploy1"), service.getMetadata(RESPONSE_ID));

        verify(resourceService).getResource(NEW_DESCRIPTOR);
        verify(resourceService, never()).getResource(LEGACY_DESCRIPTOR);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testReadLegacyMetadataWithoutWriting() {
        when(resourceService.getResource(NEW_DESCRIPTOR)).thenReturn(null);
        when(resourceService.getResource(LEGACY_DESCRIPTOR)).thenReturn(METADATA_JSON);

        assertEquals(metadata("deploy1"), service.getMetadata(RESPONSE_ID));

        InOrder reads = inOrder(resourceService);
        reads.verify(resourceService).getResource(NEW_DESCRIPTOR);
        reads.verify(resourceService).getResource(LEGACY_DESCRIPTOR);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testReadLegacyMetadataWithoutRouter() {
        JsonObject legacyJson = new JsonObject(METADATA_JSON);
        legacyJson.remove("router");
        when(resourceService.getResource(NEW_DESCRIPTOR)).thenReturn(null);
        when(resourceService.getResource(LEGACY_DESCRIPTOR)).thenReturn(legacyJson.encode());
        ResponseMetadata expected = metadata("deploy1");
        expected.setRouter(null);

        assertEquals(expected, service.getMetadata(RESPONSE_ID));

        verify(resourceService).getResource(NEW_DESCRIPTOR);
        verify(resourceService).getResource(LEGACY_DESCRIPTOR);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testMissingMetadataChecksBothNamespaces() {
        assertNull(service.getMetadata(RESPONSE_ID));

        InOrder reads = inOrder(resourceService);
        reads.verify(resourceService).getResource(NEW_DESCRIPTOR);
        reads.verify(resourceService).getResource(LEGACY_DESCRIPTOR);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testMalformedNewMetadataDoesNotFallBack() {
        when(resourceService.getResource(NEW_DESCRIPTOR)).thenReturn("not-json");

        assertThrows(IllegalArgumentException.class, () -> service.getMetadata(RESPONSE_ID));

        verify(resourceService).getResource(NEW_DESCRIPTOR);
        verifyNoMoreInteractions(resourceService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "null"})
    void testPresentNewMetadataDeserializingToNullDoesNotFallBack(String json) {
        when(resourceService.getResource(NEW_DESCRIPTOR)).thenReturn(json);

        assertNull(service.getMetadata(RESPONSE_ID));

        verify(resourceService).getResource(NEW_DESCRIPTOR);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testReadNewMetadataFailureDoesNotFallBack() {
        RuntimeException failure = new RuntimeException("storage error");
        when(resourceService.getResource(NEW_DESCRIPTOR)).thenThrow(failure);

        assertEquals(failure, assertThrows(RuntimeException.class, () -> service.getMetadata(RESPONSE_ID)));

        verify(resourceService).getResource(NEW_DESCRIPTOR);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testDeleteRemovesBothNamespaces() {
        service.deleteMetadata(RESPONSE_ID);

        InOrder deletes = inOrder(resourceService);
        deletes.verify(resourceService).deleteResource(NEW_DESCRIPTOR, EtagHeader.ANY);
        deletes.verify(resourceService).deleteResource(LEGACY_DESCRIPTOR, EtagHeader.ANY);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testCleanup_deletesExpiredItem() {
        stubDeploymentItems(ResourceTypes.RESPONSE_METADATA, expiredItem("uuid-abc"));

        triggerCleanup();

        verify(resourceService).deleteResource(NEW_DESCRIPTOR, EtagHeader.ANY);
        verifyDeploymentScan(ResourceTypes.RESPONSE_METADATA);
        verifyRootScan(LEGACY_ROOT);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testCleanup_skipsNonExpiredItem() {
        stubDeploymentItems(ResourceTypes.RESPONSE_METADATA, item("uuid-fresh", System.currentTimeMillis()));

        triggerCleanup();

        verify(resourceService, never()).deleteResource(any(), any());
        verifyDeploymentScan(ResourceTypes.RESPONSE_METADATA);
        verifyRootScan(LEGACY_ROOT);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testCleanup_nullRootFolderStopsEarly() {
        triggerCleanup();

        verifyRootScan(NEW_ROOT);
        verifyRootScan(LEGACY_ROOT);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testCleanup_skipsNonFolderRootItems() {
        when(resourceService.getFolderMetadata(NEW_ROOT, null, 1000, false)).thenReturn(folder(expiredItem("stray-file")));

        triggerCleanup();

        verifyRootScan(NEW_ROOT);
        verifyRootScan(LEGACY_ROOT);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testCleanup_deleteFailureIsSwallowed() {
        stubDeploymentItems(ResourceTypes.RESPONSE_METADATA, expiredItem("uuid-err"), expiredItem("uuid-good"));
        stubDeploymentItems(ResourceTypes.RESPONSE_MAPPING, expiredItem("uuid-abc"));
        ResourceDescriptor failingDescriptor = descriptor(ResourceTypes.RESPONSE_METADATA, "deploy1/uuid-err");
        when(resourceService.deleteResource(failingDescriptor, EtagHeader.ANY)).thenThrow(new RuntimeException("storage error"));

        triggerCleanup();

        verify(resourceService).deleteResource(failingDescriptor, EtagHeader.ANY);
        verify(resourceService).deleteResource(descriptor(ResourceTypes.RESPONSE_METADATA, "deploy1/uuid-good"), EtagHeader.ANY);
        verify(resourceService).deleteResource(LEGACY_DESCRIPTOR, EtagHeader.ANY);
        verifyDeploymentScan(ResourceTypes.RESPONSE_METADATA);
        verifyDeploymentScan(ResourceTypes.RESPONSE_MAPPING);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testCleanup_paginatesDeploymentFolder() {
        ResourceDescriptor deployment = descriptor(ResourceTypes.RESPONSE_METADATA, "deploy1/");
        when(resourceService.getFolderMetadata(NEW_ROOT, null, 1000, false)).thenReturn(folder(deploymentFolder("deploy1")));
        when(resourceService.getFolderMetadata(deployment, null, 1000, false))
                .thenReturn(folder(item("uuid-fresh", System.currentTimeMillis())).setNextToken("page2-token"));
        when(resourceService.getFolderMetadata(deployment, "page2-token", 1000, false)).thenReturn(folder(expiredItem("uuid-old")));

        triggerCleanup();

        verify(resourceService).deleteResource(descriptor(ResourceTypes.RESPONSE_METADATA, "deploy1/uuid-old"), EtagHeader.ANY);
        verifyDeploymentScan(ResourceTypes.RESPONSE_METADATA);
        verify(resourceService).getFolderMetadata(deployment, "page2-token", 1000, false);
        verifyRootScan(LEGACY_ROOT);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testCleanupLegacyExpiredItem() {
        stubDeploymentItems(ResourceTypes.RESPONSE_MAPPING, expiredItem("uuid-abc"));

        triggerCleanup();

        verifyRootScan(NEW_ROOT);
        verifyDeploymentScan(ResourceTypes.RESPONSE_MAPPING);
        verify(resourceService).deleteResource(LEGACY_DESCRIPTOR, EtagHeader.ANY);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testCleanupLegacyKeepsFreshNewMetadata() {
        stubDeploymentItems(ResourceTypes.RESPONSE_METADATA, item("uuid-abc", System.currentTimeMillis()));
        stubDeploymentItems(ResourceTypes.RESPONSE_MAPPING, expiredItem("uuid-abc"));

        triggerCleanup();

        verify(resourceService).deleteResource(LEGACY_DESCRIPTOR, EtagHeader.ANY);
        verify(resourceService, never()).deleteResource(NEW_DESCRIPTOR, EtagHeader.ANY);
        verifyDeploymentScan(ResourceTypes.RESPONSE_METADATA);
        verifyDeploymentScan(ResourceTypes.RESPONSE_MAPPING);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testCleanupNewKeepsFreshLegacyMetadata() {
        stubDeploymentItems(ResourceTypes.RESPONSE_METADATA, expiredItem("uuid-abc"));
        stubDeploymentItems(ResourceTypes.RESPONSE_MAPPING, item("uuid-abc", System.currentTimeMillis()));

        triggerCleanup();

        verify(resourceService).deleteResource(NEW_DESCRIPTOR, EtagHeader.ANY);
        verifyDeploymentScan(ResourceTypes.RESPONSE_METADATA);
        verifyDeploymentScan(ResourceTypes.RESPONSE_MAPPING);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testCleanupUsesLastModifiedWhenCreationTimeMissing() {
        for (ResourceTypes type : List.of(ResourceTypes.RESPONSE_METADATA, ResourceTypes.RESPONSE_MAPPING)) {
            ResourceItemMetadata expired = item("uuid-old", null);
            expired.setUpdatedAt(System.currentTimeMillis() - DEFAULT_TTL - 60_000);
            ResourceItemMetadata fresh = item("uuid-fresh", null);
            fresh.setUpdatedAt(System.currentTimeMillis());
            ResourceItemMetadata freshCreation = item("uuid-fresh-creation", System.currentTimeMillis());
            freshCreation.setUpdatedAt(System.currentTimeMillis() - DEFAULT_TTL - 60_000);
            stubDeploymentItems(type, expired, fresh, freshCreation, item("uuid-undated", null));
        }

        triggerCleanup();

        for (ResourceTypes type : List.of(ResourceTypes.RESPONSE_METADATA, ResourceTypes.RESPONSE_MAPPING)) {
            verify(resourceService).deleteResource(descriptor(type, "deploy1/uuid-old"), EtagHeader.ANY);
            verifyDeploymentScan(type);
        }
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testCleanupPaginatesBothNamespaces() {
        List<ResourceDescriptor> expectedListings = new ArrayList<>();
        for (ResourceTypes type : List.of(ResourceTypes.RESPONSE_METADATA, ResourceTypes.RESPONSE_MAPPING)) {
            ResourceDescriptor root = descriptor(type, null);
            ResourceDescriptor deployment = descriptor(type, "deploy1/");
            ResourceDescriptor secondDeployment = descriptor(type, "deploy2/");
            when(resourceService.getFolderMetadata(root, null, 1000, false))
                    .thenReturn(folder(deploymentFolder("deploy1")).setNextToken("root-next"));
            when(resourceService.getFolderMetadata(root, "root-next", 1000, false)).thenReturn(folder(deploymentFolder("deploy2")));
            when(resourceService.getFolderMetadata(deployment, null, 1000, false))
                    .thenReturn(folder(expiredItem("uuid-first")).setNextToken("items-next"));
            when(resourceService.getFolderMetadata(deployment, "items-next", 1000, false)).thenReturn(folder(expiredItem("uuid-second")));
            when(resourceService.getFolderMetadata(secondDeployment, null, 1000, false)).thenReturn(folder());
            expectedListings.addAll(List.of(root, deployment, deployment, root, secondDeployment));
        }

        triggerCleanup();

        ArgumentCaptor<ResourceDescriptor> listingCaptor = ArgumentCaptor.captor();
        verify(resourceService, times(10)).getFolderMetadata(listingCaptor.capture(), any(), eq(1000), eq(false));
        assertEquals(expectedListings, listingCaptor.getAllValues());
        for (ResourceTypes type : List.of(ResourceTypes.RESPONSE_METADATA, ResourceTypes.RESPONSE_MAPPING)) {
            verify(resourceService).getFolderMetadata(descriptor(type, null), "root-next", 1000, false);
            verify(resourceService).getFolderMetadata(descriptor(type, "deploy1/"), "items-next", 1000, false);
            verify(resourceService).deleteResource(descriptor(type, "deploy1/uuid-first"), EtagHeader.ANY);
            verify(resourceService).deleteResource(descriptor(type, "deploy1/uuid-second"), EtagHeader.ANY);
        }
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testCleanupSkipsNestedDeploymentFolders() {
        for (ResourceTypes type : List.of(ResourceTypes.RESPONSE_METADATA, ResourceTypes.RESPONSE_MAPPING)) {
            when(resourceService.getFolderMetadata(descriptor(type, null), null, 1000, false))
                    .thenReturn(folder(deploymentFolder("applications")));
            when(resourceService.getFolderMetadata(descriptor(type, "applications/"), null, 1000, false))
                    .thenReturn(folder(deploymentFolder("bucket")));
        }

        triggerCleanup();

        for (ResourceTypes type : List.of(ResourceTypes.RESPONSE_METADATA, ResourceTypes.RESPONSE_MAPPING)) {
            verifyRootScan(descriptor(type, null));
            verifyRootScan(descriptor(type, "applications/"));
        }
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testCleanupNamespaceFailureDoesNotStopLegacyScan() {
        when(resourceService.getFolderMetadata(NEW_ROOT, null, 1000, false)).thenThrow(new RuntimeException("storage error"));
        stubDeploymentItems(ResourceTypes.RESPONSE_MAPPING, expiredItem("uuid-abc"));

        triggerCleanup();

        verifyRootScan(NEW_ROOT);
        verifyDeploymentScan(ResourceTypes.RESPONSE_MAPPING);
        verify(resourceService).deleteResource(LEGACY_DESCRIPTOR, EtagHeader.ANY);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testCleanupNullItems() {
        when(resourceService.getFolderMetadata(NEW_ROOT, null, 1000, false)).thenReturn(new ResourceFolderMetadata());
        when(resourceService.getFolderMetadata(LEGACY_ROOT, null, 1000, false)).thenReturn(folder(deploymentFolder("deploy1")));
        when(resourceService.getFolderMetadata(descriptor(ResourceTypes.RESPONSE_MAPPING, "deploy1/"), null, 1000, false))
                .thenReturn(new ResourceFolderMetadata());

        triggerCleanup();

        verifyRootScan(NEW_ROOT);
        verifyDeploymentScan(ResourceTypes.RESPONSE_MAPPING);
        verifyNoMoreInteractions(resourceService);
    }

    private void triggerCleanup() {
        when(taskExecutor.submit(any())).thenAnswer(inv -> {
            Callable<?> callable = inv.getArgument(0);
            callable.call();
            return Future.succeededFuture();
        });

        ArgumentCaptor<Handler<Long>> handlerCaptor = ArgumentCaptor.captor();
        ArgumentCaptor<Long> offsetCaptor = ArgumentCaptor.captor();
        service.init(taskExecutor);
        verify(vertx).setPeriodic(offsetCaptor.capture(), eq(24L * 60 * 60 * 1000), handlerCaptor.capture());
        assertTrue(offsetCaptor.getValue() >= 0 && offsetCaptor.getValue() <= 4L * 60 * 60 * 1000);
        handlerCaptor.getValue().handle(0L);
        verify(taskExecutor).submit(any());
    }

    private void stubDeploymentItems(ResourceTypes type, ResourceItemMetadata... items) {
        when(resourceService.getFolderMetadata(descriptor(type, null), null, 1000, false)).thenReturn(folder(deploymentFolder("deploy1")));
        when(resourceService.getFolderMetadata(descriptor(type, "deploy1/"), null, 1000, false)).thenReturn(folder(items));
    }

    private void verifyDeploymentScan(ResourceTypes type) {
        verifyRootScan(descriptor(type, null));
        verifyRootScan(descriptor(type, "deploy1/"));
    }

    private void verifyRootScan(ResourceDescriptor root) {
        verify(resourceService).getFolderMetadata(eq(root), isNull(), eq(1000), eq(false));
    }

    private static ResourceDescriptor descriptor(ResourceTypes type, String path) {
        return ResourceDescriptorFactory.fromDecoded(type, type.group(), type.group() + "/", path);
    }

    private static ResourceFolderMetadata folder(ResourceItemMetadata... items) {
        return new ResourceFolderMetadata().setItems(List.of(items));
    }

    private static ResourceItemMetadata deploymentFolder(String name) {
        ResourceItemMetadata folder = new ResourceItemMetadata();
        folder.setNodeType(NodeType.FOLDER);
        folder.setName(name);
        return folder;
    }

    private static ResourceItemMetadata expiredItem(String name) {
        return item(name, System.currentTimeMillis() - DEFAULT_TTL - 60_000);
    }

    private static ResourceItemMetadata item(String name, Long createdAt) {
        ResourceItemMetadata item = new ResourceItemMetadata();
        item.setNodeType(NodeType.ITEM);
        item.setName(name);
        item.setCreatedAt(createdAt);
        return item;
    }

    private static ProxyContext createContext(String deploymentName) {
        ProxyContext context = mock(ProxyContext.class);
        Deployment deployment = mock(Deployment.class);
        when(context.getDeployment()).thenReturn(deployment);
        when(deployment.getName()).thenReturn(deploymentName);
        return context;
    }

    private static ResponseMetadata metadata(String deploymentName) {
        return ResponseMetadata.builder()
                .upstreamResponseId("origin-id")
                .upstreamKey("upstream-id")
                .deploymentName(deploymentName)
                .initiatorBucket("Users/test-user/")
                .router("answer-name")
                .build();
    }
}
