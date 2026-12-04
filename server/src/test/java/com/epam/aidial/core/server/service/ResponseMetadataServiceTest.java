package com.epam.aidial.core.server.service;

import com.epam.aidial.core.server.data.ResponseMetadata;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.server.util.ResponseIdUtil;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.data.NodeType;
import com.epam.aidial.core.storage.data.ResourceFolderMetadata;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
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
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
public class ResponseMetadataServiceTest {

    private static final long DEFAULT_TTL = 30L * 24 * 60 * 60 * 1000;
    private static final String RESPONSE_ID = ResponseIdUtil.wrapResponseId("upstream-id", "origin-id", "deploy1");
    private static final ResourceDescriptor DESCRIPTOR = ResponseIdUtil.getResponseMetadataDescriptor(RESPONSE_ID);
    private static final ResourceDescriptor ROOT = descriptor(null);
    private static final String METADATA_JSON = """
            {"deploymentName":"deploy1","initiatorBucket":"Users/test-user/","router":"answer-name"}
            """;

    @Mock
    private ResourceService resourceService;

    @Mock
    private Vertx vertx;

    @Mock
    private AsyncTaskExecutor taskExecutor;

    private ResponseMetadataService service;

    @BeforeEach
    void setUp() {
        service = new ResponseMetadataService(vertx, resourceService);
    }

    @Test
    void testSaveWritesTheThreeFieldsCreateOnly() {
        service.saveMetadata(RESPONSE_ID, metadata("deploy1"));

        ArgumentCaptor<String> jsonCaptor = ArgumentCaptor.captor();
        verify(resourceService).putResource(eq(DESCRIPTOR), jsonCaptor.capture(), eq(EtagHeader.NEW_ONLY));
        assertEquals(new JsonObject(METADATA_JSON), new JsonObject(jsonCaptor.getValue()));
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testSaveOmitsAbsentRouter() {
        ResponseMetadata metadata = metadata("deploy1");
        metadata.setRouter(null);

        service.saveMetadata(RESPONSE_ID, metadata);

        ArgumentCaptor<String> jsonCaptor = ArgumentCaptor.captor();
        verify(resourceService).putResource(eq(DESCRIPTOR), jsonCaptor.capture(), eq(EtagHeader.NEW_ONLY));
        assertEquals(new JsonObject().put("deploymentName", "deploy1").put("initiatorBucket", "Users/test-user/"),
                new JsonObject(jsonCaptor.getValue()));
        assertEquals(metadata, ProxyUtil.convertToObject(jsonCaptor.getValue(), ResponseMetadata.class));
    }

    @Test
    void testSecondSaveOfOneIdFails() {
        when(resourceService.putResource(eq(DESCRIPTOR), anyString(), eq(EtagHeader.NEW_ONLY)))
                .thenReturn(null)
                .thenThrow(new IllegalStateException("exists"));

        service.saveMetadata(RESPONSE_ID, metadata("deploy1"));

        assertThrows(IllegalStateException.class, () -> service.saveMetadata(RESPONSE_ID, metadata("deploy1")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"gpt-4", "my_model", "applications/bucket/my_app"})
    void testSaveGetDeleteRoundTrip(String deploymentName) {
        String id = ResponseIdUtil.wrapResponseId("u1", "o1", deploymentName);
        Map<ResourceDescriptor, String> records = new HashMap<>();
        when(resourceService.putResource(any(), anyString(), eq(EtagHeader.NEW_ONLY))).thenAnswer(inv -> {
            records.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        });
        when(resourceService.getResource(any())).thenAnswer(inv -> records.get(inv.getArgument(0)));
        when(resourceService.deleteResource(any(), eq(EtagHeader.ANY))).thenAnswer(inv -> records.remove(inv.getArgument(0)) != null);
        ResponseMetadata metadata = metadata(deploymentName);

        service.saveMetadata(id, metadata);
        assertEquals(metadata, service.getMetadata(id));
        service.deleteMetadata(id);
        assertNull(service.getMetadata(id));
        assertTrue(records.isEmpty());

        ResourceDescriptor descriptor = ResponseIdUtil.getResponseMetadataDescriptor(id);
        verify(resourceService).putResource(eq(descriptor), anyString(), eq(EtagHeader.NEW_ONLY));
        verify(resourceService, times(2)).getResource(descriptor);
        verify(resourceService).deleteResource(descriptor, EtagHeader.ANY);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testReadIsOneLookup() {
        when(resourceService.getResource(DESCRIPTOR)).thenReturn(METADATA_JSON);

        assertEquals(metadata("deploy1"), service.getMetadata(RESPONSE_ID));

        verify(resourceService).getResource(DESCRIPTOR);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testMissingMetadata() {
        assertNull(service.getMetadata(RESPONSE_ID));

        verify(resourceService).getResource(DESCRIPTOR);
        verifyNoMoreInteractions(resourceService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"..", ".", "a/b", "a\\b", "a b", ""})
    void testIdThatCannotNameARecordReadsNothing(String id) {
        assertNull(service.getMetadata(id));

        verifyNoMoreInteractions(resourceService);
    }

    // an interceptor may hand out an id of its own
    @ParameterizedTest
    @ValueSource(strings = {"resp_1", "dial_gpt-4_abc123"})
    void testIdOfAnInterceptorReadsItsRecord(String id) {
        when(resourceService.getResource(ResponseIdUtil.getResponseMetadataDescriptor(id))).thenReturn(METADATA_JSON);

        assertEquals(metadata("deploy1"), service.getMetadata(id));
    }

    @Test
    void testClaimWritesANewRecord() {
        assertTrue(service.claimMetadata(RESPONSE_ID, metadata("deploy1")));

        verify(resourceService).putResource(eq(DESCRIPTOR), anyString(), eq(EtagHeader.NEW_ONLY));
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testClaimKeepsTheRecordOfTheSameOwnerAndDeployment() {
        when(resourceService.putResource(eq(DESCRIPTOR), anyString(), eq(EtagHeader.NEW_ONLY)))
                .thenThrow(new HttpException(HttpStatus.PRECONDITION_FAILED, "Resource already exists"));
        when(resourceService.getResource(DESCRIPTOR)).thenReturn(METADATA_JSON);
        ResponseMetadata metadata = metadata("deploy1");
        metadata.setRouter(null);

        assertTrue(service.claimMetadata(RESPONSE_ID, metadata));

        verify(resourceService).getResource(DESCRIPTOR);
        verifyNoMoreInteractions(resourceService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Users/other-user/", "deployment"})
    void testClaimRefusesTheRecordOfAnotherResponse(String differs) {
        when(resourceService.putResource(eq(DESCRIPTOR), anyString(), eq(EtagHeader.NEW_ONLY)))
                .thenThrow(new HttpException(HttpStatus.PRECONDITION_FAILED, "Resource already exists"));
        when(resourceService.getResource(DESCRIPTOR)).thenReturn(METADATA_JSON);
        ResponseMetadata metadata = metadata("deploy1");
        if ("deployment".equals(differs)) {
            metadata.setDeploymentName("deploy2");
        } else {
            metadata.setInitiatorBucket(differs);
        }

        assertFalse(service.claimMetadata(RESPONSE_ID, metadata));
    }

    @Test
    void testClaimPassesOtherFailures() {
        when(resourceService.putResource(eq(DESCRIPTOR), anyString(), eq(EtagHeader.NEW_ONLY)))
                .thenThrow(new HttpException(HttpStatus.SERVICE_UNAVAILABLE, "down"));

        assertThrows(HttpException.class, () -> service.claimMetadata(RESPONSE_ID, metadata("deploy1")));
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testDeleteIsOneDelete() {
        service.deleteMetadata(RESPONSE_ID);

        verify(resourceService).deleteResource(DESCRIPTOR, EtagHeader.ANY);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testCleanupDeletesExpiredAndKeepsFresh() {
        ResourceItemMetadata expired = expiredItem("id-old");
        ResourceItemMetadata fresh = item("id-fresh", System.currentTimeMillis());
        when(resourceService.getFolderMetadata(ROOT, null, 1000, true)).thenReturn(folder(expired, fresh));

        triggerCleanup();

        verify(resourceService).getFolderMetadata(ROOT, null, 1000, true);
        verify(resourceService).deleteResource(expired.getDescriptor(), EtagHeader.ANY);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testCleanupNullFolderStopsEarly() {
        triggerCleanup();

        verify(resourceService).getFolderMetadata(ROOT, null, 1000, true);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testCleanupNullItems() {
        when(resourceService.getFolderMetadata(ROOT, null, 1000, true)).thenReturn(new ResourceFolderMetadata());

        triggerCleanup();

        verify(resourceService).getFolderMetadata(ROOT, null, 1000, true);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testCleanupSkipsFolders() {
        ResourceItemMetadata folder = new ResourceItemMetadata();
        folder.setNodeType(NodeType.FOLDER);
        folder.setName("some-id");
        when(resourceService.getFolderMetadata(ROOT, null, 1000, true)).thenReturn(folder(folder));

        triggerCleanup();

        verify(resourceService).getFolderMetadata(ROOT, null, 1000, true);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testCleanupPaginates() {
        ResourceItemMetadata old = expiredItem("id-old");
        when(resourceService.getFolderMetadata(ROOT, null, 1000, true))
                .thenReturn(folder(item("id-fresh", System.currentTimeMillis())).setNextToken("page2-token"));
        when(resourceService.getFolderMetadata(ROOT, "page2-token", 1000, true)).thenReturn(folder(old));

        triggerCleanup();

        verify(resourceService).getFolderMetadata(ROOT, null, 1000, true);
        verify(resourceService).getFolderMetadata(ROOT, "page2-token", 1000, true);
        verify(resourceService).deleteResource(old.getDescriptor(), EtagHeader.ANY);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testCleanupUsesLastModifiedWhenCreationTimeMissing() {
        ResourceItemMetadata expired = item("id-old", null);
        expired.setUpdatedAt(System.currentTimeMillis() - DEFAULT_TTL - 60_000);
        ResourceItemMetadata fresh = item("id-fresh", null);
        fresh.setUpdatedAt(System.currentTimeMillis());
        ResourceItemMetadata freshCreation = item("id-fresh-creation", System.currentTimeMillis());
        freshCreation.setUpdatedAt(System.currentTimeMillis() - DEFAULT_TTL - 60_000);
        when(resourceService.getFolderMetadata(ROOT, null, 1000, true))
                .thenReturn(folder(expired, fresh, freshCreation, item("id-undated", null)));

        triggerCleanup();

        verify(resourceService).getFolderMetadata(ROOT, null, 1000, true);
        verify(resourceService).deleteResource(expired.getDescriptor(), EtagHeader.ANY);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testCleanupSurvivesAFailingDelete() {
        ResourceItemMetadata failing = expiredItem("id-err");
        ResourceItemMetadata good = expiredItem("id-good");
        when(resourceService.getFolderMetadata(ROOT, null, 1000, true)).thenReturn(folder(failing, good));
        when(resourceService.deleteResource(failing.getDescriptor(), EtagHeader.ANY)).thenThrow(new RuntimeException("storage error"));

        triggerCleanup();

        verify(resourceService).getFolderMetadata(ROOT, null, 1000, true);
        verify(resourceService).deleteResource(failing.getDescriptor(), EtagHeader.ANY);
        verify(resourceService).deleteResource(good.getDescriptor(), EtagHeader.ANY);
        verifyNoMoreInteractions(resourceService);
    }

    @Test
    void testCleanupSurvivesAFailingListing() {
        when(resourceService.getFolderMetadata(ROOT, null, 1000, true)).thenThrow(new RuntimeException("storage error"));

        triggerCleanup();

        verify(resourceService).getFolderMetadata(ROOT, null, 1000, true);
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

    private static ResourceDescriptor descriptor(String path) {
        return ResourceDescriptorFactory.fromDecoded(
                ResourceTypes.RESPONSE_METADATA, "response_metadata", "response_metadata/", path);
    }

    private static ResourceFolderMetadata folder(ResourceItemMetadata... items) {
        return new ResourceFolderMetadata().setItems(List.of(items));
    }

    private static ResourceItemMetadata expiredItem(String name) {
        return item(name, System.currentTimeMillis() - DEFAULT_TTL - 60_000);
    }

    private static ResourceItemMetadata item(String name, Long createdAt) {
        ResourceItemMetadata item = new ResourceItemMetadata();
        item.setNodeType(NodeType.ITEM);
        item.setName("metadata.json");
        item.setDescriptor(descriptor(name + "/metadata.json"));
        item.setCreatedAt(createdAt);
        return item;
    }

    private static ResponseMetadata metadata(String deploymentName) {
        return ResponseMetadata.builder()
                .deploymentName(deploymentName)
                .initiatorBucket("Users/test-user/")
                .router("answer-name")
                .build();
    }
}
