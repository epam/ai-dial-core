package com.epam.aidial.core.server.function;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.config.ResourceDependency;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.consent.Consent;
import com.epam.aidial.core.server.data.consent.UserResourceConsent;
import com.epam.aidial.core.server.data.permission.PerRequestSharedData;
import com.epam.aidial.core.server.function.request.ChatCompletionRequest;
import com.epam.aidial.core.server.function.request.RequestObject;
import com.epam.aidial.core.server.security.AccessService;
import com.epam.aidial.core.server.security.EncryptionService;
import com.epam.aidial.core.server.security.ExtractedClaims;
import com.epam.aidial.core.server.service.AdminConsentService;
import com.epam.aidial.core.server.service.ConsentService;
import com.epam.aidial.core.server.service.DeploymentService;
import com.epam.aidial.core.server.service.ResourceConsentRequiredException;
import com.epam.aidial.core.server.service.UserResourceConsentService;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Answers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * Every branch of request-start resolution: the declaration is a request, not a grant — reach is
 * the initiator's own permissions, consent is the content-bound admin record, and the
 * passing intersection is baked into the per-request key the application will hold.
 */
@ExtendWith(MockitoExtension.class)
public class ResolveResourceDependenciesFnTest {

    private static final String USER_BUCKET = "encrypted-user-bucket";

    @Mock
    private UserResourceConsentService userResourceConsentService;
    @Mock
    private Proxy proxy;

    @Mock
    private ProxyContext context;

    @Mock
    private AccessService accessService;

    @Mock
    private AdminConsentService consentService;

    @Mock
    private EncryptionService encryptionService;

    @Mock
    private ConsentService consents;

    // the classification of the call reads the context and the key only
    @Mock(answer = Answers.CALLS_REAL_METHODS)
    private DeploymentService deploymentService;

    @InjectMocks
    private ResolveResourceDependenciesFn<RequestObject> fn;

    private final ApiKeyData proxyApiKeyData = new ApiKeyData();
    private Application application;
    private RequestObject request;

    @BeforeEach
    void setUp() {
        application = new Application();
        application.setName("app");
        request = new ChatCompletionRequest(com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode());

        // the request's own key data (root call by default) and the proxy key data the grants are baked into
        lenient().when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        lenient().when(context.isOriginalRequest()).thenAnswer(call -> context.getApiKeyData().getPerRequestKey() == null);
        lenient().when(context.getProxyApiKeyData()).thenReturn(proxyApiKeyData);
        lenient().when(context.getUserId()).thenReturn("user-sub");
        lenient().when(context.getProxy()).thenReturn(proxy);
        lenient().when(proxy.getAccessService()).thenReturn(accessService);
        lenient().when(proxy.getAdminConsentService()).thenReturn(consentService);
        lenient().when(proxy.getUserResourceConsentService()).thenReturn(userResourceConsentService);
        lenient().when(proxy.getEncryptionService()).thenReturn(encryptionService);
        lenient().when(proxy.getConsentService()).thenReturn(consents);
        lenient().when(proxy.getDeploymentService()).thenReturn(deploymentService);
        lenient().when(encryptionService.encrypt(anyString())).thenReturn(USER_BUCKET);
    }

    private static ResourceDependency dependency(String url, boolean required) {
        return new ResourceDependency()
                .setKind(ResourceDependency.KIND)
                .setLinkId("lnk_1")
                .setTarget(new ResourceDependency.Target().setUrl(url))
                .setAccess(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE))
                .setRequired(required);
    }

    @Test
    void apply_isNoOpForNonApplicationDeployments() {
        // Interceptor hop or a plain model/toolset call — dependencies resolve for the application
        // being called, nothing else.
        when(context.getDeployment()).thenReturn(mock(Deployment.class));

        assertFalse(fn.apply(request));
        verify(proxy, never()).getAdminConsentService();
        verify(context, never()).getProxyApiKeyData();
    }

    @Test
    void apply_isNoOpWithoutDeclaration() {
        when(context.getDeployment()).thenReturn(application);

        assertFalse(fn.apply(request));
        verify(consentService, never()).isAdminConsented(anyString(), any());
    }

    @Test
    void apply_doesNotResolveDelegatedLink() {
        when(context.getDeployment()).thenReturn(application);
        ResourceDependency link = new ResourceDependency().setKind(ResourceDependency.KIND).setLinkId("l1")
                .setTarget(new ResourceDependency.Target().setUrl("models/platform/hidden-model"))
                .setAccess(Set.of(ResourceAccessType.READ)).setDelegate(true);
        application.setResourceDependencies(List.of(link));

        assertFalse(fn.apply(request));
        verify(consentService, never()).isAdminConsented(anyString(), any());

        // next to a request, the approval is checked against the request alone
        ResourceDependency optional = dependency("skills/{current-user}/", false);
        application.setResourceDependencies(List.of(optional, link));
        when(consentService.isAdminConsented(anyString(), any())).thenReturn(false);

        assertFalse(fn.apply(request));
        verify(consentService).isAdminConsented("app", List.of(optional));
        assertTrue(proxyApiKeyData.getPerRequestSharedResources().isEmpty());
    }

    @Test
    void apply_isNoOpWithoutProxyApiKeyDataToBakeInto() {
        // forwardPerRequestKey=false: no key to deliver grants into; an optional record neither grants nor fails
        when(context.getDeployment()).thenReturn(application);
        application.setResourceDependencies(List.of(dependency("skills/{current-user}/", false)));
        when(context.getProxyApiKeyData()).thenReturn(null);

        assertFalse(fn.apply(request));
        verify(consentService, never()).isAdminConsented(anyString(), any());
    }

    @Test
    void apply_failsRequiredDependencyWhenNoKeyToBakeInto() {
        // no key to deliver grants into must not let a required dependency pass silently
        when(context.getDeployment()).thenReturn(application);
        application.setResourceDependencies(List.of(dependency("skills/{current-user}/", true)));
        when(context.getProxyApiKeyData()).thenReturn(null);

        HttpException error = assertThrows(HttpException.class, () -> fn.apply(request));
        assertEquals(HttpStatus.FORBIDDEN, error.getStatus());
        assertTrue(error.getMessage().contains("dependency grants cannot be delivered to this application"), error.getMessage());
        assertFalse(error.getMessage().contains("forwardPerRequestKey"), error.getMessage());
        verify(consentService, never()).isAdminConsented(anyString(), any());
    }

    @Test
    void apply_reportsServerSideFailureAsInternalError() {
        // the calling controllers map anything but an HttpException as a client error, so the resolver states its own
        when(context.getDeployment()).thenReturn(application);
        application.setResourceDependencies(List.of(dependency("skills/{current-user}/", false)));
        when(consentService.isAdminConsented(eq("app"), any())).thenThrow(new IllegalStateException("storage unavailable"));

        HttpException error = assertThrows(HttpException.class, () -> fn.apply(request));
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, error.getStatus());
    }

    @Test
    void apply_resolvesOnChainedHop() {
        // identity propagates down the chain, so the initiator's reach is evaluable on a chained hop
        when(context.getDeployment()).thenReturn(application);
        application.setResourceDependencies(List.of(dependency("skills/{current-user}/", false)));
        ApiKeyData chained = new ApiKeyData();
        chained.setPerRequestKey("prk");
        chained.setSourceDeployment("app1");
        when(context.getApiKeyData()).thenReturn(chained);
        when(context.getSourceDeployment()).thenReturn("app1");
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(true);
        when(accessService.lookupInitiatorPermissions(any(), eq(context)))
                .thenReturn(Map.of(userSkillsFolder(), Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE)));

        assertFalse(fn.apply(request));

        assertEquals(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE),
                proxyApiKeyData.getPerRequestSharedResources().get(userSkillsFolder().getUrl()).permissions());
    }

    @Test
    void apply_resolvesProjectsAgainstTheInitiatorsBucket() {
        when(context.getDeployment()).thenReturn(application);
        application.setResourceDependencies(List.of(dependency("projects/{current-user}/", false)));
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(true);
        ResourceDescriptor userProjects = com.epam.aidial.core.server.util.ResourceDescriptorFactory.fromDecoded(
                ResourceTypes.PROJECT, USER_BUCKET, "Users/user-sub/", "");
        when(accessService.lookupInitiatorPermissions(eq(Set.of(userProjects)), eq(context)))
                .thenReturn(Map.of(userProjects, Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE)));

        assertFalse(fn.apply(request));

        assertEquals(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE),
                proxyApiKeyData.getPerRequestSharedResources().get(userProjects.getUrl()).permissions());
    }

    @Test
    void apply_failsChainedHopWhenRequiredDependencyDoesNotResolve() {
        // a required dependency that does not resolve on a chained hop fails the call, as at the root
        when(context.getDeployment()).thenReturn(application);
        application.setResourceDependencies(List.of(dependency("skills/{current-user}/", true)));
        ApiKeyData chained = new ApiKeyData();
        chained.setPerRequestKey("prk");
        chained.setSourceDeployment("app1");
        when(context.getApiKeyData()).thenReturn(chained);
        when(context.getSourceDeployment()).thenReturn("app1");
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(true);
        when(accessService.lookupInitiatorPermissions(any(), eq(context))).thenReturn(Map.of());

        HttpException error = assertThrows(HttpException.class, () -> fn.apply(request));
        assertEquals(HttpStatus.FORBIDDEN, error.getStatus());
    }

    @Test
    void apply_bakesGrantForConsentedReachablePlaceholderTarget() {
        when(context.getDeployment()).thenReturn(application);
        application.setResourceDependencies(List.of(dependency("skills/{current-user}/", false)));
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(true);
        when(accessService.lookupInitiatorPermissions(any(), eq(context)))
                .thenReturn(Map.of(userSkillsFolder(), Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE)));

        assertFalse(fn.apply(request));

        // The grant lands in the key's own shared map — the app's direct calls with this key are
        // served by it; the target is the user's skills ROOT folder, so the grant prefix-matches
        // everything under it (findFolderPermissions).
        assertEquals(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE),
                proxyApiKeyData.getPerRequestSharedResources().get(userSkillsFolder().getUrl()).permissions());
    }

    @Test
    void apply_isTypeAgnostic() {
        // the argument is unread, so the same function works in the ObjectNode-typed MCP chain
        when(context.getDeployment()).thenReturn(application);
        application.setResourceDependencies(List.of(dependency("skills/{current-user}/", false)));
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(true);
        when(accessService.lookupInitiatorPermissions(any(), eq(context)))
                .thenReturn(Map.of(userSkillsFolder(), Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE)));

        ResolveResourceDependenciesFn<ObjectNode> objectNodeFn = new ResolveResourceDependenciesFn<>(proxy, context, null);

        assertFalse(objectNodeFn.apply(JsonNodeFactory.instance.objectNode()));

        assertEquals(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE),
                proxyApiKeyData.getPerRequestSharedResources().get(userSkillsFolder().getUrl()).permissions());
    }

    @Test
    void apply_doesNotMutateGrantsSharedFromTheCallingKey() {
        // an entry copied from the caller's receivers is the caller's object: baking must not write through it
        when(context.getDeployment()).thenReturn(application);
        application.setResourceDependencies(List.of(dependency("skills/{current-user}/", false)));
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(true);
        when(accessService.lookupInitiatorPermissions(any(), eq(context)))
                .thenReturn(Map.of(userSkillsFolder(), Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE)));
        PerRequestSharedData sharedByCaller = new PerRequestSharedData(new HashSet<>(Set.of(ResourceAccessType.READ)));
        proxyApiKeyData.getPerRequestSharedResources().put(userSkillsFolder().getUrl(), sharedByCaller);

        fn.apply(request);

        assertEquals(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE),
                proxyApiKeyData.getPerRequestSharedResources().get(userSkillsFolder().getUrl()).permissions());
        assertEquals(Set.of(ResourceAccessType.READ), sharedByCaller.permissions());
    }

    @Test
    void apply_combinesGrantsForRecordsWithTheSameTarget() {
        // Two records targeting the same URL with different rights combine, never overwrite.
        when(context.getDeployment()).thenReturn(application);
        application.setResourceDependencies(List.of(
                new ResourceDependency().setKind(ResourceDependency.KIND).setLinkId("lnk_w")
                        .setTarget(new ResourceDependency.Target().setUrl("files/public/p/"))
                        .setAccess(Set.of(ResourceAccessType.WRITE)),
                new ResourceDependency().setKind(ResourceDependency.KIND).setLinkId("lnk_r")
                        .setTarget(new ResourceDependency.Target().setUrl("files/public/p/"))
                        .setAccess(Set.of(ResourceAccessType.READ))));
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(true);
        ResourceDescriptor target = com.epam.aidial.core.server.util.ResourceDescriptorFactory
                .fromAnyUrl("files/public/p/", encryptionService);
        when(accessService.lookupInitiatorPermissions(any(), eq(context)))
                .thenReturn(Map.of(target, Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE)));

        assertFalse(fn.apply(request));

        assertEquals(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE),
                proxyApiKeyData.getPerRequestSharedResources().get("files/public/p/").permissions());
    }

    @Test
    void apply_neverResolvesInternalEngineTypesAsPersonalTargets() {
        // internal engine types never resolve, in either form — config-file apps bypass write-time validation
        when(context.getDeployment()).thenReturn(application);
        application.setResourceDependencies(List.of(
                dependency("credentials/{current-user}/", false),
                dependency("keys/{current-user}/", false),
                dependency("credentials/public/x/", false)));
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(true);

        assertFalse(fn.apply(request));
        verify(accessService, never()).lookupPermissions(any(), any());
        verify(accessService, never()).lookupInitiatorPermissions(any(), any());
        assertTrue(proxyApiKeyData.getPerRequestSharedResources().isEmpty());
    }

    @Test
    void apply_neverGrantsWriteOnApplicationsOrToolsets() {
        // config-file apps bypass write-time validation
        when(context.getDeployment()).thenReturn(application);
        ResourceDependency readOnly = dependency("toolsets/public/kit/", false).setLinkId("lnk_2").setAccess(Set.of(ResourceAccessType.READ));
        application.setResourceDependencies(List.of(dependency("applications/public/apps/", false), readOnly));
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(true);
        ResourceDescriptor applications = com.epam.aidial.core.server.util.ResourceDescriptorFactory
                .fromAnyUrl("applications/public/apps/", encryptionService);
        ResourceDescriptor toolsets = com.epam.aidial.core.server.util.ResourceDescriptorFactory
                .fromAnyUrl("toolsets/public/kit/", encryptionService);
        // the initiator could write both
        when(accessService.lookupInitiatorPermissions(any(), eq(context))).thenReturn(Map.of(
                applications, Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE),
                toolsets, Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE)));

        assertFalse(fn.apply(request));

        assertEquals(Map.of("toolsets/public/kit/", Set.of(ResourceAccessType.READ)),
                proxyApiKeyData.getPerRequestSharedResources().entrySet().stream()
                        .collect(Collectors.toMap(Map.Entry::getKey, entry -> entry.getValue().permissions())));
    }

    @Test
    void apply_bakesGrantForConcretePublicFolderTarget() {
        when(context.getDeployment()).thenReturn(application);
        application.setResourceDependencies(List.of(dependency("files/public/policies/", false)));
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(true);
        ResourceDescriptor target = com.epam.aidial.core.server.util.ResourceDescriptorFactory
                .fromAnyUrl("files/public/policies/", encryptionService);
        when(accessService.lookupInitiatorPermissions(any(), eq(context)))
                .thenReturn(Map.of(target, Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE)));

        assertFalse(fn.apply(request));

        assertEquals(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE),
                proxyApiKeyData.getPerRequestSharedResources().get("files/public/policies/").permissions());
    }

    @Test
    void apply_namesRequiredFailuresMalformedFirstThenUnreachable() {
        when(context.getDeployment()).thenReturn(application);
        application.setResourceDependencies(List.of(
                dependency("files/public/unreachable/", true),
                dependency("files/public/shared/", true).setAccess(Set.of(ResourceAccessType.SHARE))));
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(true);
        when(accessService.lookupInitiatorPermissions(any(), eq(context))).thenReturn(Map.of());

        HttpException error = assertThrows(HttpException.class, () -> fn.apply(request));
        assertEquals("Required resource dependencies are not accessible: files/public/shared/, files/public/unreachable/",
                error.getMessage());
    }

    @Test
    void apply_skipsNullRecord() {
        when(context.getDeployment()).thenReturn(application);
        application.setResourceDependencies(Arrays.asList(null, dependency("files/public/policies/", true)));
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(true);
        ResourceDescriptor target = com.epam.aidial.core.server.util.ResourceDescriptorFactory
                .fromAnyUrl("files/public/policies/", encryptionService);
        when(accessService.lookupInitiatorPermissions(any(), eq(context)))
                .thenReturn(Map.of(target, Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE)));

        assertFalse(fn.apply(request));

        assertEquals(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE),
                proxyApiKeyData.getPerRequestSharedResources().get("files/public/policies/").permissions());
    }

    @Test
    void apply_skipsNullRecordOfUnconsentedRequiredDeclaration() {
        when(context.getDeployment()).thenReturn(application);
        application.setResourceDependencies(Arrays.asList(null, dependency("files/public/policies/", true)));
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(false);

        HttpException error = assertThrows(HttpException.class, () -> fn.apply(request));
        assertEquals("Required resource dependencies are not accessible: files/public/policies/", error.getMessage());
    }

    @Test
    void apply_skipsUnreachableTargetWithoutFailure() {
        // Fail closed per record: the user cannot reach the target — no grant, no failure.
        when(context.getDeployment()).thenReturn(application);
        application.setResourceDependencies(List.of(dependency("files/public/policies/", false)));
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(true);
        when(accessService.lookupInitiatorPermissions(any(), eq(context))).thenReturn(Map.of());

        assertFalse(fn.apply(request));
        assertTrue(proxyApiKeyData.getPerRequestSharedResources().isEmpty());
    }

    @Test
    void apply_skipsUnconsentedDeclarationWithoutFailure() {
        when(context.getDeployment()).thenReturn(application);
        application.setResourceDependencies(List.of(dependency("files/public/policies/", false)));
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(false);

        assertFalse(fn.apply(request));
        verify(accessService, never()).lookupInitiatorPermissions(any(), any());
        assertTrue(proxyApiKeyData.getPerRequestSharedResources().isEmpty());
    }

    @Test
    void apply_failsCallWhenRequiredTargetIsUnreachable() {
        when(context.getDeployment()).thenReturn(application);
        application.setResourceDependencies(List.of(dependency("files/public/policies/", true)));
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(true);
        when(accessService.lookupInitiatorPermissions(any(), eq(context))).thenReturn(Map.of());

        HttpException error = assertThrows(HttpException.class, () -> fn.apply(request));
        assertEquals(HttpStatus.FORBIDDEN, error.getStatus());
        assertTrue(error.getMessage().contains("files/public/policies/"));
    }

    @Test
    void apply_failsCallWhenRequiredDeclarationIsUnconsented() {
        when(context.getDeployment()).thenReturn(application);
        application.setResourceDependencies(List.of(dependency("skills/{current-user}/", true)));
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(false);

        HttpException error = assertThrows(HttpException.class, () -> fn.apply(request));
        assertEquals(HttpStatus.FORBIDDEN, error.getStatus());
    }

    @Test
    void apply_treatsMalformedRecordsAsUnresolvable() {
        // Config-file apps bypass write-time validation: a malformed record is unresolvable —
        // skip, or fail the call when required — never a crash and never a grant.
        when(context.getDeployment()).thenReturn(application);
        application.setResourceDependencies(List.of(
                new ResourceDependency().setKind("dial.resource") // wrong kind — still parsed
                        .setLinkId("lnk_bad")
                        .setTarget(new ResourceDependency.Target().setUrl("files/public/p/"))
                        .setAccess(Set.of(ResourceAccessType.READ)),
                dependency("buckets/unknown/root/", false), // unknown root — no descriptor resolvable
                new ResourceDependency().setKind(ResourceDependency.KIND)
                        .setLinkId("lnk_share")
                        .setTarget(new ResourceDependency.Target().setUrl("files/public/p/"))
                        .setAccess(Set.of(ResourceAccessType.SHARE)))); // SHARE is not a dependency right
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(true);

        assertFalse(fn.apply(request));
        assertTrue(proxyApiKeyData.getPerRequestSharedResources().isEmpty());
        verify(accessService, never()).lookupInitiatorPermissions(any(), any());
    }

    @Test
    void apply_neverResolvesEncodedSlashTraversal() {
        // config-file apps bypass write-time validation: "..%2F.." must not become relative segments in the user's bucket
        when(context.getDeployment()).thenReturn(application);
        application.setResourceDependencies(List.of(dependency("files/{current-user}/..%2F..%2Fx/", false),
                dependency("files/public/..%2Fx/", false), dependency("files/{current-user}/a%0Ab/", false)));
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(true);

        assertFalse(fn.apply(request));
        assertTrue(proxyApiKeyData.getPerRequestSharedResources().isEmpty());
        verify(accessService, never()).lookupInitiatorPermissions(any(), any());
    }

    @Test
    void apply_resolvesPercentEncodedPlaceholderToTheUsersBucket() {
        when(context.getDeployment()).thenReturn(application);
        application.setResourceDependencies(List.of(dependency("skills/%7Bcurrent-user%7D/", false)));
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(true);
        when(accessService.lookupInitiatorPermissions(any(), eq(context)))
                .thenReturn(Map.of(userSkillsFolder(), Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE)));

        assertFalse(fn.apply(request));
        assertEquals(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE),
                proxyApiKeyData.getPerRequestSharedResources().get(userSkillsFolder().getUrl()).permissions());
    }

    @Test
    void apply_neverResolvesTypeRootOrBucketLevelUrlWithoutSlash() {
        when(context.getDeployment()).thenReturn(application);
        application.setResourceDependencies(List.of(
                dependency("files/", false), dependency("skills/{current-user}", false), dependency("files/public", false)));
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(true);

        assertFalse(fn.apply(request));
        assertTrue(proxyApiKeyData.getPerRequestSharedResources().isEmpty());
        verify(accessService, never()).lookupInitiatorPermissions(any(), any());
    }

    @Test
    void apply_neverResolvesMalformedConcreteBucket() {
        // a bucket no request could resolve is rejected before any decrypt is attempted
        when(context.getDeployment()).thenReturn(application);
        application.setResourceDependencies(List.of(dependency("files/%0A/x/", false)));
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(true);

        assertFalse(fn.apply(request));
        assertTrue(proxyApiKeyData.getPerRequestSharedResources().isEmpty());
        verify(encryptionService, never()).decrypt(any());
    }

    private void asUser() {
        when(context.getExtractedClaims()).thenReturn(new ExtractedClaims("user-sub", List.of(), "hash", null, null, null, null));
    }

    private static Application applicationWithStar(String name, boolean required, ResourceDependency... others) {
        Application app = new Application();
        app.setName(name);
        List<ResourceDependency> list = new ArrayList<>(List.of(dependency("*", required)));
        list.addAll(List.of(others));
        app.setResourceDependencies(list);
        return app;
    }

    private static Application applicationWithDependencies(String name, String... dependencies) {
        Application app = new Application();
        app.setName(name);
        app.setDependencies(List.of(dependencies));
        return app;
    }

    @Test
    void apply_asksForTheStarOfTheCalledApplication() {
        asUser();
        application = applicationWithStar("app", true);
        when(context.getDeployment()).thenReturn(application);
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(false);
        when(consents.isStarConsentMissing(eq(context), eq(application), isNull(), any())).thenReturn(true);

        ResourceConsentRequiredException error = assertThrows(ResourceConsentRequiredException.class, () -> fn.apply(request));

        assertEquals(List.of("app"), error.getApplications());
        assertEquals(HttpStatus.FORBIDDEN, error.getStatus());
    }

    @Test
    void apply_doesNotAskForTheStarOfTheCalledApplicationThatDeclaresTwo() {
        // the second star is a required failure of its own, which a consent to the first would not fix
        asUser();
        application = applicationWithStar("app", false, dependency("*", true));
        when(context.getDeployment()).thenReturn(application);
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(false);

        HttpException error = assertThrows(HttpException.class, () -> fn.apply(request));

        assertFalse(error instanceof ResourceConsentRequiredException);
        assertEquals(HttpStatus.FORBIDDEN, error.getStatus());
        // the service's predicate answers no for a list with two stars; the mock answers its default
    }

    @Test
    void apply_namesTheAliasTheUserCalled() {
        asUser();
        Alias alias = new Alias();
        alias.setName("aliases/public/x");
        application = applicationWithStar("app", true);
        when(context.getDeployment()).thenReturn(application);
        when(context.getCallingAlias()).thenReturn(alias);
        when(userResourceConsentService.findCoveringConsent(context, application, alias)).thenReturn(null);
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(false);
        when(consents.isStarConsentMissing(eq(context), eq(application), eq(alias), any())).thenReturn(true);

        ResourceConsentRequiredException error = assertThrows(ResourceConsentRequiredException.class, () -> fn.apply(request));

        assertEquals(List.of("aliases/public/x"), error.getApplications());
    }

    @Test
    void apply_asksForTheStarOfTheCalledApplicationEvenWithoutHavingAnyRight() {
        // the user may not call it: a consent would not fix the call, so the refusal is the plain one
        asUser();
        application = applicationWithStar("app", true);
        when(context.getDeployment()).thenReturn(application);
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(false);
        when(consents.isStarConsentMissing(eq(context), eq(application), isNull(), any())).thenReturn(false);

        HttpException error = assertThrows(HttpException.class, () -> fn.apply(request));

        assertFalse(error instanceof ResourceConsentRequiredException);
        assertEquals("Required resource dependencies are not accessible: *", error.getMessage());
    }

    @Test
    void apply_failsPlainlyBeforeWalkingTheChainWhenAnotherRequiredEntryFails() {
        asUser();
        application = applicationWithStar("app", true, dependency("files/public/policies/", true));
        application.setDependencies(List.of("applications/public/b"));
        when(context.getDeployment()).thenReturn(application);
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(false);

        HttpException error = assertThrows(HttpException.class, () -> fn.apply(request));

        assertFalse(error instanceof ResourceConsentRequiredException);
        assertEquals("Required resource dependencies are not accessible: files/public/policies/, *", error.getMessage());
        verify(proxy, never()).getConsentService();
    }

    @Test
    void apply_namesTheCalledApplicationAndItsDependenciesInOneRefusal() {
        asUser();
        application = applicationWithStar("app", true);
        when(context.getDeployment()).thenReturn(application);
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(false);
        when(consents.isStarConsentMissing(eq(context), eq(application), isNull(), any())).thenReturn(true);
        when(consents.findDependenciesWithoutStarConsent(context, application)).thenReturn(List.of("applications/public/b", "aliases/public/cx"));

        ResourceConsentRequiredException error = assertThrows(ResourceConsentRequiredException.class, () -> fn.apply(request));

        assertEquals(List.of("app", "applications/public/b", "aliases/public/cx"), error.getApplications());
    }

    @Test
    void apply_asksForTheStarOfDependenciesOfAnApplicationThatNeedsNone() {
        asUser();
        application = applicationWithDependencies("app", "applications/public/b");
        when(context.getDeployment()).thenReturn(application);
        when(consents.findDependenciesWithoutStarConsent(context, application)).thenReturn(List.of("applications/public/b"));

        ResourceConsentRequiredException error = assertThrows(ResourceConsentRequiredException.class, () -> fn.apply(request));

        assertEquals(List.of("applications/public/b"), error.getApplications());
    }

    @Test
    void apply_failsWith500WhenTheCheckOfTheDependenciesFails() {
        asUser();
        application = applicationWithDependencies("app", "applications/public/b");
        when(context.getDeployment()).thenReturn(application);
        when(consents.findDependenciesWithoutStarConsent(context, application)).thenThrow(new IllegalStateException("storage unavailable"));

        HttpException error = assertThrows(HttpException.class, () -> fn.apply(request));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, error.getStatus());
        assertEquals("Failed to resolve resource dependencies", error.getMessage());
    }

    @Test
    void apply_doesNotAskForDependenciesWhenTheServiceNamesNone() {
        asUser();
        application = applicationWithDependencies("app", "applications/public/b");
        when(context.getDeployment()).thenReturn(application);

        assertFalse(fn.apply(request));

        verify(consents).findDependenciesWithoutStarConsent(context, application);
    }

    @Test
    void apply_doesNotWalkTheChainOfAnApiKeyCall() {
        application = applicationWithDependencies("app", "applications/public/b");
        when(context.getDeployment()).thenReturn(application);

        assertFalse(fn.apply(request));
        verify(proxy, never()).getConsentService();
    }

    @Test
    void testCostOfTheUsersOwnCallWithoutDependencies() {
        asUser();
        application = applicationWithStar("app", false);
        when(context.getDeployment()).thenReturn(application);
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(false);

        assertFalse(fn.apply(request));

        // the root's cover is computed once: one approval read, one consent read; the dependencies are the service's to read
        verify(consentService, times(1)).isAdminConsented(eq("app"), any());
        verify(userResourceConsentService, times(1)).findCoveringConsent(context, application, null);
        verifyNoMoreInteractions(consentService, userResourceConsentService);
        verify(consents, times(1)).findDependenciesWithoutStarConsent(context, application);
    }

    @Test
    void testCostOfTheRefusalOfTheCalledApplication() {
        asUser();
        application = applicationWithStar("app", true);
        when(context.getDeployment()).thenReturn(application);
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(false);
        when(consents.isStarConsentMissing(eq(context), eq(application), isNull(), any())).thenReturn(true);

        assertThrows(ResourceConsentRequiredException.class, () -> fn.apply(request));

        verify(consentService, times(1)).isAdminConsented(eq("app"), any());
        verify(userResourceConsentService, times(1)).findCoveringConsent(context, application, null);
        verify(consents, times(1)).isStarConsentMissing(eq(context), eq(application), isNull(), any());
        verifyNoMoreInteractions(consentService, userResourceConsentService);
        verify(consents, times(1)).findDependenciesWithoutStarConsent(context, application);
    }

    @Test
    void testCostOfChainedCall() {
        // a key an application minted: nobody can be asked, so the chain is not read
        asUser();
        application = applicationWithStar("app", false);
        application.setDependencies(List.of("applications/public/b"));
        when(context.getDeployment()).thenReturn(application);
        when(context.getConfig()).thenReturn(new Config());
        ApiKeyData chained = new ApiKeyData();
        chained.setPerRequestKey("prk");
        chained.setExecutionPath(List.of("applications/public/caller"));
        chained.setSourceDeployment("applications/public/caller");
        when(context.getApiKeyData()).thenReturn(chained);
        when(context.getSourceDeployment()).thenReturn("applications/public/caller");
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(false);

        assertFalse(fn.apply(request));

        verify(deploymentService, never()).getInterceptors(any(), any(), any());
        verifyNoInteractions(consents);
        verify(userResourceConsentService, never()).findCurrentConsent(any(), any());
        verify(userResourceConsentService, never()).coversCall(any(), any(), any());
    }

    @Test
    void testCostOfAnApiKeyCall() {
        application = applicationWithStar("app", false);
        application.setDependencies(List.of("applications/public/b"));
        when(context.getDeployment()).thenReturn(application);
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(false);

        assertFalse(fn.apply(request));

        verify(deploymentService, never()).getInterceptors(any(), any(), any());
        verifyNoInteractions(consents, userResourceConsentService);
    }

    @Test
    void testPendingStarOfApplicationWithoutList() {
        asUser();
        when(context.getDeployment()).thenReturn(application);

        assertFalse(fn.apply(request));

        assertTrue(proxyApiKeyData.isPendingStar());
        assertNull(proxyApiKeyData.getInitiatorAccess());
        verifyNoInteractions(userResourceConsentService);
    }

    @Test
    void testNoPendingStarForProjectOnlyInitiator() {
        asUser();
        when(context.getUserId()).thenReturn(null);
        lenient().when(context.getProject()).thenReturn("project1");
        when(context.getDeployment()).thenReturn(application);

        assertFalse(fn.apply(request));

        assertFalse(proxyApiKeyData.isPendingStar());
        verifyNoInteractions(userResourceConsentService);
    }

    @Test
    void testNoPendingStarForApiKeyInitiator() {
        when(context.getDeployment()).thenReturn(application);

        assertFalse(fn.apply(request));

        assertFalse(proxyApiKeyData.isPendingStar());
    }

    @Test
    void testNoPendingStarForTokenWithoutUserIdAndProject() {
        asUser();
        when(context.getUserId()).thenReturn(null);
        when(context.getDeployment()).thenReturn(application);

        assertFalse(fn.apply(request));

        assertFalse(proxyApiKeyData.isPendingStar());
        verifyNoInteractions(userResourceConsentService);
    }

    @Test
    void testNoPendingStarWithoutKeyToBakeInto() {
        when(context.getDeployment()).thenReturn(application);
        when(context.getProxyApiKeyData()).thenReturn(null);

        assertFalse(fn.apply(request));

        assertFalse(proxyApiKeyData.isPendingStar());
        verifyNoInteractions(userResourceConsentService);
    }

    @Test
    void testPendingStarOnTheChainPath() {
        asUser();
        application.setDependencies(List.of("applications/public/b"));
        when(context.getDeployment()).thenReturn(application);
        doReturn(true).when(deploymentService).isUsersOwnCall(any(), any());

        assertFalse(fn.apply(request));

        verify(deploymentService).isUsersOwnCall(any(), any());
        assertTrue(proxyApiKeyData.isPendingStar());
        verifyNoInteractions(userResourceConsentService);
    }

    @Test
    void testDeclaredStarNotCoveredIsPending() {
        asUser();
        application = applicationWithStar("app", false);
        when(context.getDeployment()).thenReturn(application);
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(false);

        assertFalse(fn.apply(request));

        assertTrue(proxyApiKeyData.isPendingStar());
        assertNull(proxyApiKeyData.getInitiatorAccess());
        verify(userResourceConsentService).findCoveringConsent(context, application, null);
    }

    @Test
    void testUndeclaredStarNotCoveredIsPending() {
        asUser();
        application = new Application();
        application.setName("app");
        application.setResourceDependencies(List.of(dependency("files/{current-user}/reports/", false)));
        when(context.getDeployment()).thenReturn(application);
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(false);

        assertFalse(fn.apply(request));

        assertTrue(proxyApiKeyData.isPendingStar());
        assertNull(proxyApiKeyData.getInitiatorAccess());
    }

    @Test
    void testDeclaredStarCoveredIsNotPending() {
        asUser();
        application = applicationWithStar("app", false);
        when(context.getDeployment()).thenReturn(application);
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(true);

        assertFalse(fn.apply(request));

        assertFalse(proxyApiKeyData.isPendingStar());
        assertNotNull(proxyApiKeyData.getInitiatorAccess());
    }

    @Test
    void testDeclaredStarNotCoveredIsNotPendingForApiKeyInitiator() {
        application = applicationWithStar("app", false);
        when(context.getDeployment()).thenReturn(application);
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(false);

        assertFalse(fn.apply(request));

        assertFalse(proxyApiKeyData.isPendingStar());
    }

    @Test
    void testDeclaredStarNotCoveredIsNotPendingForTokenWithoutUserIdAndProject() {
        asUser();
        when(context.getUserId()).thenReturn(null);
        application = applicationWithStar("app", false);
        when(context.getDeployment()).thenReturn(application);
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(false);

        assertFalse(fn.apply(request));

        assertFalse(proxyApiKeyData.isPendingStar());
    }

    private UserResourceConsent starConsent(ResourceAccessType... rights) {
        Consent.ResourceEntry entry = new Consent.ResourceEntry();
        entry.setUrl("*");
        entry.setAccess(Set.of(rights));
        return new UserResourceConsent().setEntries(List.of(entry));
    }

    @Test
    void testPartialUserCoverOfTheStarIsPending() {
        asUser();
        application = applicationWithStar("app", false);
        when(context.getDeployment()).thenReturn(application);
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(false);
        when(userResourceConsentService.findCoveringConsent(context, application, null)).thenReturn(starConsent(ResourceAccessType.READ));

        assertFalse(fn.apply(request));

        assertTrue(proxyApiKeyData.isPendingStar());
        assertNull(proxyApiKeyData.getInitiatorAccess());
    }

    @Test
    void testFullUserCoverOfTheStarIsPending() {
        asUser();
        application = applicationWithStar("app", false);
        when(context.getDeployment()).thenReturn(application);
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(false);
        when(userResourceConsentService.findCoveringConsent(context, application, null))
                .thenReturn(starConsent(ResourceAccessType.READ, ResourceAccessType.WRITE));

        List<String> auditLines = auditLinesOf(() -> assertFalse(fn.apply(request)));

        assertTrue(proxyApiKeyData.isPendingStar());
        assertNull(proxyApiKeyData.getInitiatorAccess());
        assertEquals(1, auditLines.stream().filter(line -> line.startsWith("event=resource_dependency_grant ") && line.contains("targets=*")).count(),
                "the star is granted in the issue: " + auditLines);
    }

    private static List<String> auditLinesOf(Runnable action) {
        Logger auditLogger = (Logger) LoggerFactory.getLogger("DIAL_RESOURCE_DEPS_AUDIT");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        auditLogger.addAppender(appender);
        try {
            action.run();
        } finally {
            auditLogger.detachAppender(appender);
        }
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    @Test
    void testAdminCoverOfTheStarIsBaked() {
        asUser();
        application = applicationWithStar("app", false);
        when(context.getDeployment()).thenReturn(application);
        when(consentService.isAdminConsented(eq("app"), any())).thenReturn(true);

        assertFalse(fn.apply(request));

        assertFalse(proxyApiKeyData.isPendingStar());
        assertNotNull(proxyApiKeyData.getInitiatorAccess());
    }

    private ResourceDescriptor userSkillsFolder() {
        return com.epam.aidial.core.server.util.ResourceDescriptorFactory.fromDecoded(
                ResourceTypes.SKILL, USER_BUCKET, "Users/user-sub/", "");
    }
}
