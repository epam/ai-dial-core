package com.epam.aidial.core.server.service;

import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.config.ResourceDependency;
import com.epam.aidial.core.server.data.InitiatorAccess;
import com.epam.aidial.core.server.data.consent.Consent;
import com.epam.aidial.core.server.data.consent.UserResourceConsent;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ResourceCoverTest {

    private static final Set<ResourceAccessType> READ = Set.of(ResourceAccessType.READ);
    private static final Set<ResourceAccessType> READ_WRITE = Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE);

    @Test
    void administratorApprovalCoversEveryDeclaredEntry() {
        ResourceCover cover = new ResourceCover(true, null);

        assertEquals(READ_WRITE, cover.coverEntry(entry("files/{current-user}/a/", READ_WRITE)));
        assertEquals(new InitiatorAccess(READ_WRITE, InitiatorAccess.CoveredBy.ADMIN), cover.coverStar(entry("*", READ_WRITE)));
    }

    @Test
    void approvalOfListWithoutStarLeavesTheStarToTheUser() {
        ResourceCover cover = new ResourceCover(true, consent("*", READ));

        assertEquals(new InitiatorAccess(READ, InitiatorAccess.CoveredBy.USER), cover.coverStar(null));
    }

    @Test
    void userConsentCoversWithTheRightsBothDeclaredAndConsented() {
        ResourceCover cover = new ResourceCover(false, consent("files/{current-user}/a/", READ));

        assertEquals(READ, cover.coverEntry(entry("files/{current-user}/a/", READ_WRITE)));
        assertEquals(Set.of(), cover.coverEntry(entry("files/{current-user}/b/", READ)));
    }

    @Test
    void declaredStarLimitsTheConsentedRights() {
        ResourceCover cover = new ResourceCover(false, consent("*", READ_WRITE));

        assertEquals(new InitiatorAccess(READ, InitiatorAccess.CoveredBy.USER), cover.coverStar(entry("*", READ)));
    }

    @Test
    void removedDeclaredStarGivesBackTheConsentedRights() {
        ResourceCover cover = new ResourceCover(false, consent("*", READ_WRITE));

        assertEquals(new InitiatorAccess(READ_WRITE, InitiatorAccess.CoveredBy.USER), cover.coverStar(null));
    }

    @Test
    void nothingCoversWithoutApprovalOrConsent() {
        ResourceCover cover = new ResourceCover(false, null);

        assertEquals(Set.of(), cover.coverEntry(entry("files/{current-user}/a/", READ)));
        assertNull(cover.coverStar(entry("*", READ)));
        assertNull(cover.coverStar(null));
    }

    private static ResourceDependency entry(String url, Set<ResourceAccessType> access) {
        return new ResourceDependency().setKind(ResourceDependency.KIND).setLinkId("l")
                .setTarget(new ResourceDependency.Target().setUrl(url)).setAccess(access);
    }

    private static UserResourceConsent consent(String url, Set<ResourceAccessType> access) {
        Consent.ResourceEntry entry = new Consent.ResourceEntry();
        entry.setUrl(url);
        entry.setAccess(access);
        return new UserResourceConsent().setEntries(List.of(entry));
    }
}
