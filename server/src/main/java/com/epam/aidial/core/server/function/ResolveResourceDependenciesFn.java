package com.epam.aidial.core.server.function;

import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.config.ResourceDependency;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.alias.AliasPass;
import com.epam.aidial.core.server.data.AuthBucket;
import com.epam.aidial.core.server.data.InitiatorAccess;
import com.epam.aidial.core.server.data.consent.Consent;
import com.epam.aidial.core.server.data.consent.UserResourceConsent;
import com.epam.aidial.core.server.log.ResourceDependencyAuditLog;
import com.epam.aidial.core.server.service.ResourceConsentRequiredException;
import com.epam.aidial.core.server.service.ResourceCover;
import com.epam.aidial.core.server.service.ResourceDependencyValidator;
import com.epam.aidial.core.server.util.BucketBuilder;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.annotation.Nullable;

/**
 * Bakes the called application's covered resource dependencies into its per-request key, each explicit entry only as far
 * as the initiator can reach the target on their own standing, and records a covered star, or a pending one. An entry is covered by the
 * administrator's approval of the list, or by the user's own consent. Runs on every hop of a call chain. On the user's own
 * call it first asks for the consents that would fix a {@code required} star of the application or of the applications it
 * declares in {@code dependencies}, with {@link ResourceConsentRequiredException}.
 */
@Slf4j
public class ResolveResourceDependenciesFn<T> extends BaseRequestFunction<T> {

    private static final String UNDELIVERABLE_REASON = "dependency grants cannot be delivered: mcp.forwardPerRequestKey is false";
    private static final String UNDELIVERABLE_MESSAGE = "dependency grants cannot be delivered to this application";

    /** The interface the route serves; null where no interceptor chain applies (MCP). */
    @Nullable
    private final InterfaceType type;

    public ResolveResourceDependenciesFn(Proxy proxy, ProxyContext context, @Nullable InterfaceType type) {
        super(proxy, context);
        this.type = type;
    }

    @Override
    public Boolean apply(T ignored) {
        // an alias pass forwards the call; its target pass resolves the target's entries
        if (!(context.getDeployment() instanceof Application application) || application instanceof AliasPass) {
            return false;
        }
        // a delegated link is never resolved as a request
        List<ResourceDependency> declaration = ResourceDependencyValidator.requestsOf(application);
        // null only for an MCP application with forwardPerRequestKey=false
        boolean hasKeyToBakeInto = context.getProxyApiKeyData() != null;
        try {
            boolean asksUser = hasKeyToBakeInto && proxy.getDeploymentService().isUsersOwnCall(context, type);
            // an application without a list reads no consent: its star is decided when the key is used, where the star could add
            if (declaration.isEmpty() && hasKeyToBakeInto && isUserInitiator()) {
                context.getProxyApiKeyData().setPendingStar(true);
            }
            // an API-key initiator holds no consent, so its call never reads one
            UserResourceConsent consent = hasKeyToBakeInto && context.getExtractedClaims() != null && !declaration.isEmpty()
                    ? findCoveringConsent(application) : null;
            boolean hasChainToCheck = asksUser && !application.getDependencies().isEmpty();
            if (declaration.isEmpty() && consent == null && !hasChainToCheck) {
                return false;
            }
            resolve(application, declaration, consent, hasKeyToBakeInto, asksUser);
        } catch (HttpException e) {
            throw e;
        } catch (RuntimeException e) {
            // the MCP proxy would answer any other exception with 400
            log.error("Failed to resolve resource dependencies of {}", application.getName(), e);
            throw new HttpException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to resolve resource dependencies", e);
        }
        return false;
    }

    private void resolve(Application application, List<ResourceDependency> declaration, @Nullable UserResourceConsent consent,
                         boolean hasKeyToBakeInto, boolean asksUser) {
        String applicationId = application.getName();
        boolean adminConsented = hasKeyToBakeInto && !declaration.isEmpty()
                && proxy.getAdminConsentService().isAdminConsented(applicationId, declaration);
        ResourceCover cover = new ResourceCover(adminConsented, consent);
        Resolution resolution = hasKeyToBakeInto ? resolveCovered(declaration, cover) : Resolution.unresolved(declaration);

        ResourceDependencyAuditLog.grant(context, applicationId, Consent.toResourceEntries(resolution.granted()));
        ResourceDependencyAuditLog.denial(context, applicationId, Consent.toResourceEntries(resolution.unresolved()));
        List<String> requiredFailures = requiredUrlsOf(resolution.unresolved());
        // the failure is the star alone, which the user's consent would fix: a key always takes the grants, so no schema is read
        boolean isRootAskable = asksUser && requiredFailures.equals(List.of(ResourceDependencyValidator.STAR))
                && proxy.getConsentService().isStarConsentMissing(context, application, context.getCallingAlias(), () -> cover);
        if (!requiredFailures.isEmpty() && !isRootAskable) {
            ResourceDependencyAuditLog.runtimeFail(context, applicationId, requiredFailures,
                    hasKeyToBakeInto ? "required dependencies unresolvable" : UNDELIVERABLE_REASON);
            String message = "Required resource dependencies are not accessible: " + String.join(", ", requiredFailures);
            throw new HttpException(HttpStatus.FORBIDDEN, hasKeyToBakeInto ? message : message + " — " + UNDELIVERABLE_MESSAGE);
        }
        if (asksUser) {
            List<String> consentsRequired = new ArrayList<>();
            if (isRootAskable) {
                Alias callingAlias = context.getCallingAlias();
                consentsRequired.add(callingAlias != null ? callingAlias.getName() : applicationId);
            }
            consentsRequired.addAll(proxy.getConsentService().findDependenciesWithoutStarConsent(context, application));
            if (!consentsRequired.isEmpty()) {
                ResourceDependencyAuditLog.consentRequired(context, applicationId, consentsRequired);
                throw new ResourceConsentRequiredException(consentsRequired);
            }
        }
    }

    /** An API-key initiator holds no consent, and a token without a user id or project has nobody to hold one. */
    private boolean isUserInitiator() {
        return context.getExtractedClaims() != null && (context.getUserId() != null || context.getProject() != null);
    }

    private Resolution resolveCovered(List<ResourceDependency> declaration, ResourceCover cover) {
        // a token without a user id or project has no bucket: a {current-user} target resolves to nothing for it
        AuthBucket userBucket = context.getUserId() != null || context.getProject() != null ? BucketBuilder.buildBucket(context) : null;
        List<ResolvedTarget> resolvedTargets = new ArrayList<>();
        List<ResourceDependency> granted = new ArrayList<>();
        List<ResourceDependency> unresolved = new ArrayList<>();
        ResourceDependency declaredStar = ResourceDependencyValidator.firstStar(declaration);
        for (ResourceDependency dependency : declaration) {
            if (ResourceDependencyValidator.isStar(dependency)) {
                if (dependency != declaredStar) {
                    unresolved.add(dependency);
                }
                continue;
            }
            Set<ResourceAccessType> covered = ResourceDependencyValidator.readTargetUrl(dependency) == null
                    ? Set.of() : cover.coverEntry(dependency);
            ResolvedTarget resolved = covered.isEmpty() ? null : resolveEntry(dependency, covered, userBucket);
            if (resolved != null) {
                resolvedTargets.add(resolved);
            } else if (dependency != null) {
                unresolved.add(dependency);
            }
        }
        InitiatorAccess star = cover.coverStar(declaredStar);
        if (star != null) {
            // a user's consent short of what the star could give may be widened during the call: decided when the key is used
            if (star.coveredBy() == InitiatorAccess.CoveredBy.USER && isUserInitiator()
                    && !star.access().containsAll(ResourceDependencyValidator.starLimit(declaredStar))) {
                context.getProxyApiKeyData().setPendingStar(true);
            } else {
                context.getProxyApiKeyData().setInitiatorAccess(star);
            }
            granted.add(declaredStar != null ? declaredStar : ResourceDependencyValidator.consentedStar(star.access()));
        } else {
            if (declaredStar != null) {
                unresolved.add(declaredStar);
            }
            // a consent to the star given during the call covers it, declared or not: decided when the key is used
            if (isUserInitiator()) {
                context.getProxyApiKeyData().setPendingStar(true);
            }
        }
        Resolution reachable = bakeReachableGrants(resolvedTargets);
        return new Resolution(Stream.concat(granted.stream(), reachable.granted().stream()).toList(),
                Stream.concat(unresolved.stream(), reachable.unresolved().stream()).toList());
    }

    /**
     * The user's consent to the application, when it covers this call: a user initiator, the application's creation
     * time unchanged, and the user's own right to call it along the path of the call. Null otherwise; never read for an
     * API-key initiator.
     */
    @Nullable
    private UserResourceConsent findCoveringConsent(Application application) {
        return proxy.getUserResourceConsentService().findCoveringConsent(context, application, context.getCallingAlias());
    }

    @Nullable
    private ResolvedTarget resolveEntry(ResourceDependency dependency, Set<ResourceAccessType> requestedAccess, @Nullable AuthBucket userBucket) {
        ResourceDescriptor target = resolveTarget(dependency, userBucket);
        if (target == null || !ResourceDependencyValidator.isAllowedAccess(target.getType(), requestedAccess)) {
            return null;
        }
        return new ResolvedTarget(dependency, target, requestedAccess);
    }

    /**
     * Bakes the targets the initiator can reach with the declared rights; the rest are unresolved.
     */
    private Resolution bakeReachableGrants(List<ResolvedTarget> resolvedTargets) {
        if (resolvedTargets.isEmpty()) {
            return new Resolution(List.of(), List.of());
        }
        Set<ResourceDescriptor> targets = resolvedTargets.stream().map(ResolvedTarget::target).collect(Collectors.toSet());
        Map<ResourceDescriptor, Set<ResourceAccessType>> reachByTarget =
                proxy.getAccessService().lookupInitiatorPermissions(targets, context);
        List<ResourceDependency> granted = new ArrayList<>();
        List<ResourceDependency> unreachable = new ArrayList<>();
        for (ResolvedTarget resolved : resolvedTargets) {
            Set<ResourceAccessType> reach = reachByTarget.getOrDefault(resolved.target(), Set.of());
            if (reach.containsAll(resolved.access())) {
                bakeGrant(resolved.target(), resolved.access());
                granted.add(resolved.dependency());
            } else {
                unreachable.add(resolved.dependency());
            }
        }
        return new Resolution(granted, unreachable);
    }

    private record ResolvedTarget(ResourceDependency dependency, ResourceDescriptor target, Set<ResourceAccessType> access) {
    }

    private record Resolution(List<ResourceDependency> granted, List<ResourceDependency> unresolved) {
        static Resolution unresolved(List<ResourceDependency> declaration) {
            return new Resolution(List.of(), declaration.stream().filter(Objects::nonNull).toList());
        }
    }

    private void bakeGrant(ResourceDescriptor target, Set<ResourceAccessType> requestedAccess) {
        context.getProxyApiKeyData().grant(target.getUrl(), requestedAccess);
    }

    private static List<String> requiredUrlsOf(List<ResourceDependency> unresolved) {
        return unresolved.stream()
                .filter(ResourceDependency::isRequired)
                .map(dependency -> Objects.requireNonNullElse(ResourceDependencyValidator.readTargetUrl(dependency), "<missing target.url>"))
                .toList();
    }

    /**
     * Resolves a declared target url to a descriptor: a {@code {type}/{current-user}/<path…>}
     * url against the initiator's own bucket, a concrete {@code {type}/{bucket}/<path…>}
     * url as-is. Null when the record is malformed — config-file apps bypass write-time validation.
     */
    @Nullable
    private ResourceDescriptor resolveTarget(ResourceDependency dependency, @Nullable AuthBucket userBucket) {
        try {
            return ResourceDependencyValidator.resolveTarget(dependency.getTarget().getUrl(), userBucket, proxy.getEncryptionService());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
