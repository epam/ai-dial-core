package com.epam.aidial.core.server.service;

import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.config.ResourceDependency;
import com.epam.aidial.core.server.data.InitiatorAccess;
import com.epam.aidial.core.server.data.consent.UserResourceConsent;

import java.util.EnumSet;
import java.util.Set;
import javax.annotation.Nullable;

/**
 * What covers an application's resource entries for one call: the administrator's approval of the exact list, and for
 * what that does not cover, the user's consent with the rights both declared and consented.
 *
 * @param adminConsented the administrator approved the application's current list
 * @param consent        the user's consent, when it covers this call; null otherwise
 */
public record ResourceCover(boolean adminConsented, @Nullable UserResourceConsent consent) {

    private static final Set<ResourceAccessType> STAR_RIGHTS = EnumSet.of(ResourceAccessType.READ, ResourceAccessType.WRITE);

    /** The rights a declared explicit entry is covered with; empty when nothing covers it. */
    public Set<ResourceAccessType> coverEntry(ResourceDependency entry) {
        Set<ResourceAccessType> declared = declaredRights(entry);
        return adminConsented ? declared : intersect(declared, consented(entry.getTarget().getUrl()));
    }

    /** The star's rights and the record that covers them, or null when nothing covers a star. */
    @Nullable
    public InitiatorAccess coverStar(@Nullable ResourceDependency declaredStar) {
        if (declaredStar != null && adminConsented) {
            Set<ResourceAccessType> declared = intersect(declaredRights(declaredStar), STAR_RIGHTS);
            return declared.isEmpty() ? null : new InitiatorAccess(declared, InitiatorAccess.CoveredBy.ADMIN);
        }
        Set<ResourceAccessType> limit = declaredStar == null ? STAR_RIGHTS : intersect(declaredRights(declaredStar), STAR_RIGHTS);
        Set<ResourceAccessType> rights = intersect(limit, consented(ResourceDependencyValidator.STAR));
        return rights.isEmpty() ? null : new InitiatorAccess(rights, InitiatorAccess.CoveredBy.USER);
    }

    private Set<ResourceAccessType> consented(String url) {
        return UserResourceConsentService.consentedRights(consent, url);
    }

    private static Set<ResourceAccessType> declaredRights(ResourceDependency entry) {
        Set<ResourceAccessType> declared = ResourceDependencyValidator.grantableAccessOf(entry);
        return declared == null ? Set.of() : declared;
    }

    private static Set<ResourceAccessType> intersect(Set<ResourceAccessType> first, Set<ResourceAccessType> second) {
        if (first.isEmpty() || second.isEmpty()) {
            return Set.of();
        }
        EnumSet<ResourceAccessType> result = EnumSet.copyOf(first);
        result.retainAll(second);
        return Set.copyOf(result);
    }
}
