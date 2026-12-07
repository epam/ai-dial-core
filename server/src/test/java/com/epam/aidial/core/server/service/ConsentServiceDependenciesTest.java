package com.epam.aidial.core.server.service;

import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.config.ResourceDependency;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.alias.AliasService;
import com.epam.aidial.core.server.data.consent.Consent;
import com.epam.aidial.core.server.data.consent.UserResourceConsent;
import com.epam.aidial.core.storage.exception.ResourceNotFoundException;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.service.ResourceService;
import com.fasterxml.jackson.core.JsonProcessingException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * Which dependencies of a called application only wait for the user's consent to the star: what the check reads, what it
 * skips and how it fails.
 */
@ExtendWith(MockitoExtension.class)
public class ConsentServiceDependenciesTest {

    @Mock
    private DeploymentService deploymentService;

    @Mock
    private AliasService aliasService;

    @Mock
    private ResourceService resourceService;

    @Mock
    private UserResourceConsentService userResourceConsentService;

    @Mock
    private AdminConsentService adminConsentService;

    @Mock
    private ApplicationSchemaService schemas;

    @Mock
    private ProxyContext context;

    private ConsentService service;

    private Application application;

    @BeforeEach
    void setUp() {
        service = new ConsentService(deploymentService, resourceService, userResourceConsentService, adminConsentService, schemas);
        // an application without a type schema keeps its own MCP settings
        lenient().when(schemas.resolveMcp(any())).thenAnswer(call -> call.<Application>getArgument(0).getMcp());
    }

    private static ResourceDependency dependency(String url, boolean required) {
        return new ResourceDependency()
                .setKind(ResourceDependency.KIND)
                .setLinkId("lnk_1")
                .setTarget(new ResourceDependency.Target().setUrl(url))
                .setAccess(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE))
                .setRequired(required);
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
    void findDependenciesWithoutStarConsent_asksForTheStarOfDeclaredDependenciesAtAnyDepth() {
        application = applicationWithDependencies("app", "applications/public/b", "aliases/public/cx");
        Application b = applicationWithDependencies("applications/public/b", "applications/public/c", "app");
        Application c = applicationWithStar("applications/public/c", true);
        Alias cx = new Alias();
        cx.setName("aliases/public/cx");
        Application viaAlias = applicationWithStar("applications/public/d", true);
        when(deploymentService.getAliasService()).thenReturn(aliasService);
        when(deploymentService.findDeployment(context, "applications/public/b")).thenReturn(b);
        when(deploymentService.findDeployment(context, "applications/public/c")).thenReturn(c);
        when(deploymentService.findDeployment(context, "aliases/public/cx")).thenReturn(cx);
        when(aliasService.findTarget(context, cx)).thenReturn(viaAlias);
        when(userResourceConsentService.coversCall(context, c, null)).thenReturn(true);
        when(userResourceConsentService.coversCall(context, viaAlias, cx)).thenReturn(true);
        when(adminConsentService.isAdminConsented(eq("applications/public/c"), any())).thenReturn(false);
        when(adminConsentService.isAdminConsented(eq("applications/public/d"), any())).thenReturn(false);

        // the root has no list; the alias is named by the id the chain declares, and the cycle back to the root ends
        assertEquals(List.of("aliases/public/cx", "applications/public/c"), service.findDependenciesWithoutStarConsent(context, application));
    }

    @Test
    void findDependenciesWithoutStarConsent_skipsDependenciesThatAreGoneOrUnseen() {
        application = applicationWithDependencies("app", "applications/public/gone", "applications/public/hidden",
                "aliases/public/dangling");
        Alias dangling = new Alias();
        dangling.setName("aliases/public/dangling");
        when(deploymentService.getAliasService()).thenReturn(aliasService);
        when(deploymentService.findDeployment(context, "aliases/public/dangling")).thenReturn(dangling);
        when(aliasService.findTarget(context, dangling)).thenThrow(new HttpException(HttpStatus.SERVICE_UNAVAILABLE, "no target"));
        when(deploymentService.findDeployment(context, "applications/public/gone")).thenThrow(new ResourceNotFoundException("gone"));
        when(deploymentService.findDeployment(context, "applications/public/hidden")).thenThrow(new PermissionDeniedException("hidden"));

        assertEquals(List.of(), service.findDependenciesWithoutStarConsent(context, application));
    }

    @Test
    void findDependenciesWithoutStarConsent_doesNotNameDependenciesOtherwise() {
        application = applicationWithDependencies("app", "applications/public/optional", "applications/public/approved",
                "applications/public/notCallable", "applications/public/otherEntry", "applications/public/mcp", "applications/public/noList");
        Application optional = applicationWithStar("applications/public/optional", false);
        Application approved = applicationWithStar("applications/public/approved", true);
        Application notCallable = applicationWithStar("applications/public/notCallable", true);
        Application otherEntry = applicationWithStar("applications/public/otherEntry", true, dependency("files/public/policies/", true));
        Application mcp = applicationWithStar("applications/public/mcp", true);
        mcp.setMcp(new Application.Mcp());
        mcp.getMcp().setForwardPerRequestKey(false);
        Application noList = applicationWithDependencies("applications/public/noList");
        for (Application dependency : List.of(optional, approved, notCallable, otherEntry, mcp, noList)) {
            when(deploymentService.findDeployment(context, dependency.getName())).thenReturn(dependency);
        }
        when(userResourceConsentService.coversCall(context, approved, null)).thenReturn(true);
        when(userResourceConsentService.coversCall(context, notCallable, null)).thenReturn(false);
        when(userResourceConsentService.coversCall(context, otherEntry, null)).thenReturn(true);
        when(adminConsentService.isAdminConsented(eq("applications/public/approved"), any())).thenReturn(true);
        when(adminConsentService.isAdminConsented(eq("applications/public/otherEntry"), any())).thenReturn(false);

        assertEquals(List.of(), service.findDependenciesWithoutStarConsent(context, application));
    }

    @Test
    void findDependenciesWithoutStarConsent_doesNotNameDependencyWhoseStarTheUserConsentedTo() {
        application = applicationWithDependencies("app", "applications/public/b");
        Application b = applicationWithStar("applications/public/b", true);
        UserResourceConsent consent = new UserResourceConsent();
        Consent.ResourceEntry entry = new Consent.ResourceEntry();
        entry.setUrl("*");
        entry.setAccess(Set.of(ResourceAccessType.READ));
        consent.setEntries(List.of(entry));
        when(deploymentService.findDeployment(context, "applications/public/b")).thenReturn(b);
        when(userResourceConsentService.coversCall(context, b, null)).thenReturn(true);
        when(userResourceConsentService.findCurrentConsent(context, b)).thenReturn(consent);
        when(adminConsentService.isAdminConsented(eq("applications/public/b"), any())).thenReturn(false);

        assertEquals(List.of(), service.findDependenciesWithoutStarConsent(context, application));
    }

    @Test
    void findDependenciesWithoutStarConsent_doesNotNameTheAliasTheUserCalled() {
        // the application's chain declares the alias the user called: it is the called one, not a dependency
        Alias alias = new Alias();
        alias.setName("aliases/public/y");
        application = applicationWithStar("app", true);
        application.setDependencies(List.of("aliases/public/y"));
        when(context.getCallingAlias()).thenReturn(alias);

        assertEquals(List.of(), service.findDependenciesWithoutStarConsent(context, application));
        verifyNoInteractions(deploymentService);
    }

    @Test
    void findDependenciesWithoutStarConsent_namesDependencyDeclaredByItsNameAndThroughAnAliasOnce() {
        application = applicationWithDependencies("app", "aliases/public/bx", "applications/public/b");
        Alias bx = new Alias();
        bx.setName("aliases/public/bx");
        Application b = applicationWithStar("applications/public/b", true);
        when(deploymentService.getAliasService()).thenReturn(aliasService);
        when(deploymentService.findDeployment(context, "aliases/public/bx")).thenReturn(bx);
        // b was queued before its alias resolved: it is visited too, and not named again
        when(deploymentService.findDeployment(context, "applications/public/b")).thenReturn(b);
        when(aliasService.findTarget(context, bx)).thenReturn(b);
        when(userResourceConsentService.coversCall(context, b, bx)).thenReturn(true);
        when(adminConsentService.isAdminConsented(eq("applications/public/b"), any())).thenReturn(false);

        assertEquals(List.of("aliases/public/bx"), service.findDependenciesWithoutStarConsent(context, application));
    }

    @Test
    void findDependenciesWithoutStarConsent_namesDependencyDeclaredByItsNameThenThroughAnAliasOnce() {
        application = applicationWithDependencies("app", "applications/public/b", "aliases/public/bx");
        Alias bx = new Alias();
        bx.setName("aliases/public/bx");
        Application b = applicationWithStar("applications/public/b", true);
        when(deploymentService.getAliasService()).thenReturn(aliasService);
        when(deploymentService.findDeployment(context, "applications/public/b")).thenReturn(b);
        when(deploymentService.findDeployment(context, "aliases/public/bx")).thenReturn(bx);
        when(aliasService.findTarget(context, bx)).thenReturn(b);
        when(userResourceConsentService.coversCall(context, b, null)).thenReturn(true);
        // the alias is not asked about once b is named
        lenient().when(userResourceConsentService.coversCall(context, b, bx)).thenReturn(true);
        when(adminConsentService.isAdminConsented(eq("applications/public/b"), any())).thenReturn(false);

        assertEquals(List.of("applications/public/b"), service.findDependenciesWithoutStarConsent(context, application));
    }

    @Test
    void findDependenciesWithoutStarConsent_propagatesFailureOfTheDependencyLookup() {
        application = applicationWithDependencies("app", "applications/public/b");
        when(deploymentService.findDeployment(context, "applications/public/b")).thenThrow(new IllegalStateException("storage unavailable"));

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> service.findDependenciesWithoutStarConsent(context, application));

        assertEquals("storage unavailable", error.getMessage());
    }

    @Test
    void findDependenciesWithoutStarConsent_doesNotNameDependencyWhoseMcpSettingsCannotBeRead() {
        // the schema read throws a checked exception: the dependency counts as undeliverable, and the call goes on
        application = applicationWithDependencies("app", "applications/public/b");
        Application b = applicationWithStar("applications/public/b", true);
        b.setApplicationTypeSchemaId(URI.create("https://example.com/schema"));
        when(deploymentService.findDeployment(context, "applications/public/b")).thenReturn(b);
        when(schemas.resolveMcp(b)).thenAnswer(invocation -> {
            throw new JsonProcessingException("unreadable") {
            };
        });
        when(userResourceConsentService.coversCall(context, b, null)).thenReturn(true);
        when(adminConsentService.isAdminConsented(eq("applications/public/b"), any())).thenReturn(false);

        assertEquals(List.of(), service.findDependenciesWithoutStarConsent(context, application));
    }

    @Test
    void findDependenciesWithoutStarConsent_doesNotNameDependencyWithMoreThanOneStar() {
        // the second star is a required failure of its own, which a consent would not fix
        application = applicationWithDependencies("app", "applications/public/b");
        Application b = applicationWithStar("applications/public/b", true, dependency("*", true));
        when(deploymentService.findDeployment(context, "applications/public/b")).thenReturn(b);

        assertEquals(List.of(), service.findDependenciesWithoutStarConsent(context, application));

        verify(userResourceConsentService, never()).coversCall(any(), any(), any());
    }

    @Test
    void testCostOfDeclaredDependenciesWithoutRequiredStar() {
        application = applicationWithDependencies("app", "applications/public/b", "applications/public/c", "applications/public/d");
        Application b = applicationWithStar("applications/public/b", false);
        Application c = applicationWithDependencies("applications/public/c");
        Application d = applicationWithStar("applications/public/d", false, dependency("files/public/policies/", false));
        for (Application dependency : List.of(b, c, d)) {
            when(deploymentService.findDeployment(context, dependency.getName())).thenReturn(dependency);
        }

        assertEquals(List.of(), service.findDependenciesWithoutStarConsent(context, application));

        verify(deploymentService, times(3)).findDeployment(eq(context), anyString());
        // no dependency is read for approval or consent
        verify(adminConsentService, never()).isAdminConsented(anyString(), any());
        verifyNoMoreInteractions(adminConsentService, userResourceConsentService);
    }

    @Test
    void testCostOfDeclaredDependenciesWithOneRequiredStar() {
        application = applicationWithDependencies("app", "applications/public/b", "applications/public/c", "applications/public/d");
        Application b = applicationWithStar("applications/public/b", false);
        Application c = applicationWithStar("applications/public/c", true);
        Application d = applicationWithDependencies("applications/public/d");
        for (Application dependency : List.of(b, c, d)) {
            when(deploymentService.findDeployment(context, dependency.getName())).thenReturn(dependency);
        }
        when(userResourceConsentService.coversCall(context, c, null)).thenReturn(true);
        when(adminConsentService.isAdminConsented(eq("applications/public/c"), any())).thenReturn(false);

        assertEquals(List.of("applications/public/c"), service.findDependenciesWithoutStarConsent(context, application));

        verify(deploymentService, times(3)).findDeployment(eq(context), anyString());
        // for the one with the star: one approval read, one consent read, one call-right check
        verify(adminConsentService, times(1)).isAdminConsented(anyString(), any());
        verify(adminConsentService, times(1)).isAdminConsented(eq("applications/public/c"), any());
        verify(userResourceConsentService, times(1)).findCurrentConsent(context, c);
        verify(userResourceConsentService, times(1)).coversCall(eq(context), any(), any());
        verify(userResourceConsentService, times(1)).coversCall(context, c, null);
        verify(userResourceConsentService, times(1)).findCurrentConsent(eq(context), any());
    }

    @Test
    void isStarConsentMissing_isFalseWhenAnotherRequiredEntryIsUncovered() {
        Application app = applicationWithStar("app", true, dependency("files/public/policies/", true));
        when(userResourceConsentService.coversCall(context, app, null)).thenReturn(true);
        // nothing covers the other required entry either: a consent to the star would not fix the call
        ResourceCover cover = new ResourceCover(false, null);

        assertFalse(service.isStarConsentMissing(context, app, null, () -> cover));
    }

    @Test
    void isStarConsentMissing_readsNoCoverWhenTheUserMayNotCall() {
        Application app = applicationWithStar("app", true);
        when(userResourceConsentService.coversCall(context, app, null)).thenReturn(false);

        assertFalse(service.isStarConsentMissing(context, app, null, () -> {
            throw new AssertionError("the cover is not needed");
        }));
    }

    @Test
    void isStarConsentMissing_isTrueWhenOnlyTheStarIsUncovered() {
        Application app = applicationWithStar("app", true);
        when(userResourceConsentService.coversCall(context, app, null)).thenReturn(true);

        assertTrue(service.isStarConsentMissing(context, app, null, () -> new ResourceCover(false, null)));
    }

    @Test
    void isStarConsentMissing_isFalseForAnOptionalOrSecondStar() {
        assertFalse(service.isStarConsentMissing(context, applicationWithStar("app", false), null, () -> new ResourceCover(false, null)));
        assertFalse(service.isStarConsentMissing(context, applicationWithStar("app", true, dependency("*", true)), null,
                () -> new ResourceCover(false, null)));
    }
}
