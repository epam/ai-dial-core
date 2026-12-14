package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.security.AccessService;
import com.epam.aidial.core.server.service.resource.ComplexResourceService;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.data.FileMetadata;
import com.epam.aidial.core.storage.data.MetadataBase;
import com.epam.aidial.core.storage.data.ResourceFolderMetadata;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import io.vertx.core.Future;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpServerRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.RETURNS_DEFAULTS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class UniversalFileMetadataControllerTest {
    private Proxy proxy;
    private ProxyContext context;
    private HttpServerRequest request;
    private AccessService accessService;
    private ComplexResourceService service;
    private ResourceDescriptor root;

    @BeforeEach
    void init() {
        proxy = mock(Proxy.class);
        request = mock(HttpServerRequest.class);
        accessService = mock(AccessService.class);
        service = mock(ComplexResourceService.class);
        context = mock(ProxyContext.class, invocation -> invocation.getMethod().getReturnType() == Future.class
                ? Future.succeededFuture() : RETURNS_DEFAULTS.answer(invocation));
        when(context.getRequest()).thenReturn(request);
        when(proxy.getAccessService()).thenReturn(accessService);
        when(proxy.getComplexResourceService()).thenReturn(service);
        when(request.getParam(anyString(), anyString())).thenAnswer(invocation -> invocation.getArgument(1));
        root = ResourceDescriptorFactory.fromPublicUrl("skills/public/s");
        grant(Set.of(ResourceAccessType.READ));
        AsyncTaskExecutor executor = mock(AsyncTaskExecutor.class);
        when(proxy.getTaskExecutor()).thenReturn(executor);
        doAnswer(invocation -> {
            try {
                return Future.succeededFuture(((Callable<?>) invocation.getArgument(0)).call());
            } catch (Exception e) {
                return Future.failedFuture(e);
            }
        }).when(executor).submit(any());
    }

    @Test
    void testInvalidRoot() {
        controller().handle("skills/not-a-valid-bucket/s/files/a.txt");
        verify(context).respond(eq(HttpStatus.BAD_REQUEST), anyString());
        verify(accessService, never()).lookupPermissionsAndAskable(any(), any(), any(), any());
    }

    @Test
    void testAuthorizationBeforeExistence() {
        grant(Set.of());
        controller().handle(fileUrl("missing.txt"));
        verify(context).respond(eq(HttpStatus.FORBIDDEN), anyString());
        verify(service, never()).getFileMetadata(any(), anyString(), any(), anyInt(), anyBoolean());
    }

    @Test
    void testHiddenPathAfterAuthorization() {
        controller().handle(fileUrl("refs/.dial-resource"));
        assertResponseFailure(HttpStatus.NOT_FOUND);
        verify(accessService).lookupPermissionsAndAskable(
                Set.of(ResourceDescriptorFactory.fromPublicUrl(fileUrl("refs/.dial-resource"))),
                ResourceDescriptorFactory.fromPublicUrl(fileUrl("refs/.dial-resource")), Set.of(ResourceAccessType.READ), context);
        verify(service, never()).getFileMetadata(any(), anyString(), any(), anyInt(), anyBoolean());
    }

    @Test
    void testInvalidRelativePath() {
        controller().handle(fileUrl("refs/%2Fsecret"));
        verify(context).respond(eq(HttpStatus.BAD_REQUEST), anyString());
    }

    @Test
    void testMissingMetadata() {
        controller().handle(fileUrl("missing.txt"));
        verify(context).respond(HttpStatus.NOT_FOUND);
    }

    @Test
    void testRootPermissionsAppliedToAllNodes() {
        Set<ResourceAccessType> permissions = Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE, ResourceAccessType.SHARE);
        grant(permissions);
        when(context.getBooleanRequestQueryParam("permissions")).thenReturn(true);
        FileMetadata file = new FileMetadata(ResourceDescriptorFactory.fromPublicUrl("skills/public/s/files/refs/a.txt"), 1L, "text/plain");
        ResourceFolderMetadata nested = new ResourceFolderMetadata(ResourceDescriptorFactory.fromPublicUrl("skills/public/s/files/refs/"), List.of(file), null);
        ResourceFolderMetadata folder = new ResourceFolderMetadata(ResourceDescriptorFactory.fromPublicUrl("skills/public/s/files/"), List.of(nested), null);
        when(service.getFileMetadata(eq(root), eq(""), isNull(), eq(100), eq(false))).thenReturn(folder);
        controller().handle(fileUrl(null));
        assertEquals(permissions, folder.getPermissions());
        assertEquals(permissions, nested.getPermissions());
        assertEquals(permissions, file.getPermissions());
        // Once to authorize the read and once for the permissions to report (nothing needed), as in /v1/metadata/files
        verify(accessService).lookupPermissionsAndAskable(Set.of(ResourceDescriptorFactory.fromPublicUrl(fileUrl(null))),
                ResourceDescriptorFactory.fromPublicUrl(fileUrl(null)), Set.of(ResourceAccessType.READ), context);
        verify(accessService).lookupPermissions(ResourceDescriptorFactory.fromPublicUrl(fileUrl(null)), context, Set.of());
        verify(context).respond(HttpStatus.OK, "application/json", folder);
    }

    @Test
    void testMetadataAcceptNegotiation() {
        FileMetadata file = new FileMetadata(ResourceDescriptorFactory.fromPublicUrl("skills/public/s/files/a.txt"), 1L, "text/plain");
        when(service.getFileMetadata(eq(root), eq("a.txt"), isNull(), eq(100), eq(false))).thenReturn(file);
        when(request.getHeader(HttpHeaders.ACCEPT)).thenReturn(MetadataBase.MIME_TYPE);
        controller().handle(fileUrl("a.txt"));
        verify(context).respond(HttpStatus.OK, MetadataBase.MIME_TYPE, file);
    }

    @Test
    void testInvalidLimit() {
        when(request.getParam("limit", "100")).thenReturn("-1");
        controller().handle(fileUrl("refs/"));
        verify(context).respond(HttpStatus.BAD_REQUEST, "Limit is out of allowed range: [0, 1000]");
        verify(service, never()).getFileMetadata(any(), anyString(), any(), anyInt(), anyBoolean());
    }

    @Test
    void testQueryParametersPassedThrough() {
        when(request.getParam("token")).thenReturn("opaque");
        when(request.getParam("limit", "100")).thenReturn("0");
        when(request.getParam("recursive", "false")).thenReturn("true");
        controller().handle(fileUrl("refs/"));
        verify(service).getFileMetadata(root, "refs/", "opaque", 0, true);
    }

    @Test
    void testServiceFailurePropagates() {
        IllegalStateException failure = new IllegalStateException("storage failed");
        when(service.getFileMetadata(eq(root), eq("a.txt"), isNull(), eq(100), eq(false))).thenThrow(failure);
        controller().handle(fileUrl("a.txt"));
        verify(context).respond(eq(failure), anyString());
    }

    private UniversalFileMetadataController controller() {
        return new UniversalFileMetadataController(proxy, context);
    }

    private String fileUrl(String path) {
        return root.getUrl() + "/files/" + (path == null ? "" : path);
    }

    private void grant(Set<ResourceAccessType> permissions) {
        when(accessService.lookupPermissions(any(ResourceDescriptor.class), eq(context), any())).thenReturn(permissions);
        when(accessService.lookupPermissionsAndAskable(any(), any(ResourceDescriptor.class), any(), eq(context)))
                .thenReturn(new AccessService.PermissionLookup(permissions, false));
    }

    private void assertResponseFailure(HttpStatus status) {
        ArgumentCaptor<Throwable> error = ArgumentCaptor.forClass(Throwable.class);
        verify(context).respond(error.capture(), anyString());
        assertEquals(status, ((HttpException) error.getValue()).getStatus());
    }
}
