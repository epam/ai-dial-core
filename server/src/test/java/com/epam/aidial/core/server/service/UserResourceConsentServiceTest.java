package com.epam.aidial.core.server.service;

import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.config.ResourceDependency;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.consent.Consent;
import com.epam.aidial.core.server.data.consent.UserResourceConsent;
import com.epam.aidial.core.server.security.ExtractedClaims;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class UserResourceConsentServiceTest {

    private static final String LOCATION = "Users/user/";
    private static final Set<ResourceAccessType> READ = Set.of(ResourceAccessType.READ);

    private final ResourceService resources = mock(ResourceService.class);
    private final DeploymentService deploymentService = mock(DeploymentService.class);
    private final UserResourceConsentService service = new UserResourceConsentService(resources, deploymentService);
    private final ProxyContext context = mock(ProxyContext.class);
    private final AtomicReference<String> stored = new AtomicReference<>();

    @SuppressWarnings("unchecked")
    private void storeIn() {
        when(resources.computeResource(any(ResourceDescriptor.class), any(Function.class))).thenAnswer(invocation -> {
            Function<String, String> fn = invocation.getArgument(1);
            stored.set(fn.apply(stored.get()));
            return null;
        });
    }

    @Test
    void decisionOfAnotherCreationTimeReplacesTheRecord() {
        storeIn();
        service.decide(LOCATION, "applications/b/app", 1L, List.of(entry("*", READ)));
        service.decide(LOCATION, "applications/b/app", 2L, List.of(entry("files/{current-user}/r/", READ)));

        UserResourceConsent record = ProxyUtil.convertToObject(stored.get(), UserResourceConsent.class);
        assertEquals(2L, record.getCreatedAt());
        assertEquals(List.of("files/{current-user}/r/"), record.getEntries().stream().map(Consent.ResourceEntry::getUrl).toList());
    }

    @Test
    void revokeRemovesOneEntryAndTheRecordWithTheLast() {
        storeIn();
        service.decide(LOCATION, "applications/b/app", null, List.of(entry("*", READ), entry("files/{current-user}/r/", READ)));

        assertEquals(1, service.revoke(LOCATION, "applications/b/app", "*").size());
        assertEquals(1, service.revoke(LOCATION, "applications/b/app", "files/{current-user}/r/").size());
        assertNull(stored.get(), "the last entry removes the record");
    }

    @Test
    void revokeOfFolderOrNothingRemovesNothing() {
        assertEquals(List.of(), service.revoke(LOCATION, "applications/b/", null));
        verify(resources, never()).computeResource(any(ResourceDescriptor.class), any(Function.class));
    }

    @Test
    void damagedRecordReadsWithoutItsBrokenEntries() {
        when(resources.getResource(any(ResourceDescriptor.class))).thenReturn("{\"createdAt\": 1, \"entries\": null}",
                "{\"entries\": [{\"url\": \"*\", \"access\": null}, {\"url\": \"files/{current-user}/r/\", \"access\": [\"READ\"]}]}",
                "not json");

        assertEquals(List.of(), service.read(LOCATION, "applications/b/app").getEntries());
        UserResourceConsent partial = service.read(LOCATION, "applications/b/app");
        assertEquals(List.of("files/{current-user}/r/"), partial.getEntries().stream().map(Consent.ResourceEntry::getUrl).toList());
        assertNull(service.read(LOCATION, "applications/b/app"));
    }

    @Test
    void recordNamesRoundTrip() {
        assertEquals("my%20app", AdminConsentService.recordPath("my app"));
        assertEquals("my app", AdminConsentService.applicationNameOf("my%20app"));
        assertEquals("applications/b/my%20app", AdminConsentService.recordPath("applications/b/my%20app"));
        assertEquals("applications/b/my%20app", AdminConsentService.applicationNameOf("applications/b/my%20app"));
        assertTrue(UserResourceConsentService.findDescriptor(LOCATION, "my app").getUrl().endsWith("/my%20app"));
    }

    // ---- the star of an application without a list ----

    private Application storedApplication(long createdAt, ResourceDependency... declared) {
        Application application = new Application();
        application.setName("applications/b/app");
        application.setCreatedAt(createdAt);
        application.setResourceDependencies(List.of(declared));
        when(deploymentService.findApplication(context, "applications/b/app")).thenReturn(application);
        return application;
    }

    private void recordOf(String json) {
        when(context.getExtractedClaims()).thenReturn(mock(ExtractedClaims.class));
        when(context.getUserId()).thenReturn("user");
        when(resources.getResource(any(ResourceDescriptor.class))).thenReturn(json);
    }

    private static final String STAR_RW_AT_7 = "{\"createdAt\": 7, \"entries\": [{\"url\": \"*\", \"access\": [\"READ\", \"WRITE\"]}]}";

    @Test
    void pendingStarOfTheRecordWhenTheUserMayCall() {
        recordOf(STAR_RW_AT_7);
        Application application = storedApplication(7);
        when(deploymentService.mayInitiatorCall(context, application, null)).thenReturn(true);

        assertEquals(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE),
                service.findPendingStar(context, "applications/b/app", null).access());
    }

    @Test
    void pendingStarWithoutRecordReadsNoApplication() {
        recordOf(null);

        assertNull(service.findPendingStar(context, "applications/b/app", null));
        verify(deploymentService, never()).findApplication(any(), any());
    }

    @Test
    void pendingStarWithoutTheStarInTheRecordReadsNoApplication() {
        recordOf("{\"createdAt\": 7, \"entries\": [{\"url\": \"files/{current-user}/r/\", \"access\": [\"READ\"]}]}");

        assertNull(service.findPendingStar(context, "applications/b/app", null));
        verify(deploymentService, never()).findApplication(any(), any());
    }

    @Test
    void pendingStarOfAnotherCreationTime() {
        recordOf(STAR_RW_AT_7);
        storedApplication(8);

        assertNull(service.findPendingStar(context, "applications/b/app", null));
        verify(deploymentService, never()).mayInitiatorCall(any(), any(), any());
    }

    @Test
    void pendingStarOfAnApplicationThatIsGone() {
        recordOf(STAR_RW_AT_7);

        assertNull(service.findPendingStar(context, "applications/b/app", null));
    }

    @Test
    void pendingStarWhenTheUserMayNoLongerCall() {
        recordOf(STAR_RW_AT_7);
        Application application = storedApplication(7);
        when(deploymentService.mayInitiatorCall(context, application, null)).thenReturn(false);

        assertNull(service.findPendingStar(context, "applications/b/app", null));
    }

    @Test
    void pendingStarCallRightThroughTheAliasTheKeyNames() {
        recordOf(STAR_RW_AT_7);
        Application application = storedApplication(7);
        Alias alias = new Alias();
        when(deploymentService.findAlias(context, "aliases/public/a1")).thenReturn(alias);
        when(deploymentService.mayInitiatorCall(context, application, alias)).thenReturn(true);

        assertEquals(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE),
                service.findPendingStar(context, "applications/b/app", "aliases/public/a1").access());
    }

    @Test
    void pendingStarGivesNothingWhenTheAliasTheKeyNamesIsGone() {
        recordOf(STAR_RW_AT_7);
        storedApplication(7);
        when(deploymentService.findAlias(context, "aliases/public/a1")).thenReturn(null);

        assertNull(service.findPendingStar(context, "applications/b/app", "aliases/public/a1"));
        verify(deploymentService, never()).mayInitiatorCall(any(), any(), any());
    }

    @Test
    void pendingStarOfProjectOnlyInitiator() {
        recordOf(STAR_RW_AT_7);
        when(context.getUserId()).thenReturn(null);
        when(context.getProject()).thenReturn("project1");
        Application application = storedApplication(7);
        when(deploymentService.mayInitiatorCall(context, application, null)).thenReturn(true);

        assertEquals(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE),
                service.findPendingStar(context, "applications/b/app", null).access());
    }

    @Test
    void pendingStarNarrowedByTheCurrentDeclarationFirstStarCounting() {
        recordOf(STAR_RW_AT_7);
        Application application = storedApplication(7, star(ResourceAccessType.READ), star(ResourceAccessType.READ, ResourceAccessType.WRITE));
        when(deploymentService.mayInitiatorCall(context, application, null)).thenReturn(true);

        assertEquals(READ, service.findPendingStar(context, "applications/b/app", null).access());
    }

    // ---- would a consent to the star give it ----

    private static final Set<ResourceAccessType> WRITE = Set.of(ResourceAccessType.WRITE);

    @Test
    void consentWouldGiveWhatTheDeclaredStarAllows() {
        Application application = storedApplication(7, star(ResourceAccessType.READ));
        when(deploymentService.mayInitiatorCall(context, application, null)).thenReturn(true);

        assertTrue(service.wouldStarGive(context, "applications/b/app", null, ResourceTypes.FILE, READ));
        assertFalse(service.wouldStarGive(context, "applications/b/app", null, ResourceTypes.FILE, WRITE));
    }

    @Test
    void consentWouldGiveEverythingWhenNoStarIsDeclared() {
        Application application = storedApplication(7);
        when(deploymentService.mayInitiatorCall(context, application, null)).thenReturn(true);

        assertTrue(service.wouldStarGive(context, "applications/b/app", null, ResourceTypes.FILE, WRITE));
    }

    @Test
    void consentWouldGiveOnlyReadOnAnApplication() {
        Application application = storedApplication(7);
        when(deploymentService.mayInitiatorCall(context, application, null)).thenReturn(true);

        assertTrue(service.wouldStarGive(context, "applications/b/app", null, ResourceTypes.APPLICATION, READ));
        assertFalse(service.wouldStarGive(context, "applications/b/app", null, ResourceTypes.APPLICATION, WRITE));
    }

    @Test
    void consentWouldGiveNothingForAnApplicationThatIsGone() {
        assertFalse(service.wouldStarGive(context, "applications/b/app", null, ResourceTypes.FILE, READ));
    }

    @Test
    void consentWouldGiveNothingWhenTheUserMayNotCall() {
        Application application = storedApplication(7);
        when(deploymentService.mayInitiatorCall(context, application, null)).thenReturn(false);

        assertFalse(service.wouldStarGive(context, "applications/b/app", null, ResourceTypes.FILE, READ));
    }

    @Test
    void consentWouldGiveThroughTheAliasTheKeyNamesAndNothingWhenItIsGone() {
        Application application = storedApplication(7);
        Alias alias = new Alias();
        when(deploymentService.findAlias(context, "aliases/public/a1")).thenReturn(alias);
        when(deploymentService.mayInitiatorCall(context, application, alias)).thenReturn(true);

        assertTrue(service.wouldStarGive(context, "applications/b/app", "aliases/public/a1", ResourceTypes.FILE, READ));
        assertFalse(service.wouldStarGive(context, "applications/b/app", "aliases/public/gone", ResourceTypes.FILE, READ));
    }

    @Test
    void callableApplicationNeedsTheApplicationAndTheCallRight() {
        Application application = storedApplication(7);
        when(deploymentService.mayInitiatorCall(context, application, null)).thenReturn(true);

        assertEquals(application, service.findCallableApplication(context, "applications/b/app", null));
        assertNull(service.findCallableApplication(context, "applications/b/other", null));

        when(deploymentService.mayInitiatorCall(context, application, null)).thenReturn(false);
        assertNull(service.findCallableApplication(context, "applications/b/app", null));
    }

    private static ResourceDependency star(ResourceAccessType... access) {
        return new ResourceDependency().setKind(ResourceDependency.KIND).setLinkId("all")
                .setTarget(new ResourceDependency.Target().setUrl("*")).setAccess(Set.of(access));
    }

    private static Consent.ResourceEntry entry(String url, Set<ResourceAccessType> access) {
        Consent.ResourceEntry entry = new Consent.ResourceEntry();
        entry.setUrl(url);
        entry.setAccess(access);
        return entry;
    }
}
