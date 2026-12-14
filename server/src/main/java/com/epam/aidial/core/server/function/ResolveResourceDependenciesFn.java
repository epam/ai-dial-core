package com.epam.aidial.core.server.function;

import com.epam.aidial.core.config.Application;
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
import com.epam.aidial.core.server.service.ResourceCover;
import com.epam.aidial.core.server.service.ResourceDependencyValidator;
import com.epam.aidial.core.server.service.UserResourceConsentService;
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
 * as the initiator can reach the target on their own standing, and records the star: baked when the administrator's
 * approval covers it, pending when the user's consent does or nothing does. An entry is covered by the
 * administrator's approval of the list, or by the user's own consent. Runs on every hop of a call chain. A {@code required}
 * star never fails the call: it is decided on use.
 */
@Slf4j
public class ResolveResourceDependenciesFn<T> extends BaseRequestFunction<T> {

    private static final String UNDELIVERABLE_REASON = "dependency grants cannot be delivered: mcp.forwardPerRequestKey is false";
    private static final String UNDELIVERABLE_MESSAGE = "dependency grants cannot be delivered to this application";

    public ResolveResourceDependenciesFn(Proxy proxy, ProxyContext context) {
        super(proxy, context);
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
            // an API-key initiator holds no consent, so its call never reads one
            UserResourceConsent consent = hasKeyToBakeInto && context.getExtractedClaims() != null && !declaration.isEmpty()
                    ? findCoveringConsent(application) : null;
            if (!declaration.isEmpty()) {
                resolve(application, declaration, consent, hasKeyToBakeInto);
            }
            markStarPending(hasKeyToBakeInto);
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
                         boolean hasKeyToBakeInto) {
        String applicationId = application.getName();
        boolean adminConsented = hasKeyToBakeInto
                && proxy.getAdminConsentService().isAdminConsented(applicationId, declaration);
        Resolution resolution = hasKeyToBakeInto ? resolveCovered(declaration, new ResourceCover(adminConsented, consent))
                : Resolution.unresolved(declaration);

        ResourceDependencyAuditLog.grant(context, applicationId, Consent.toResourceEntries(resolution.granted()));
        ResourceDependencyAuditLog.denial(context, applicationId, Consent.toResourceEntries(resolution.unresolved()));
        List<String> requiredFailures = requiredUrlsOf(resolution.unresolved());
        if (!requiredFailures.isEmpty()) {
            ResourceDependencyAuditLog.runtimeFail(context, applicationId, requiredFailures,
                    hasKeyToBakeInto ? "required dependencies unresolvable" : UNDELIVERABLE_REASON);
            String message = "Required resource dependencies are not accessible: " + String.join(", ", requiredFailures);
            throw new HttpException(HttpStatus.FORBIDDEN, hasKeyToBakeInto ? message : message + " — " + UNDELIVERABLE_MESSAGE);
        }
    }

    /** A star no administrator covers at issue is decided when the key is used: the user's consent may be widened or withdrawn by then. */
    private void markStarPending(boolean hasKeyToBakeInto) {
        if (!hasKeyToBakeInto || !UserResourceConsentService.canHoldConsent(context)) {
            return;
        }
        InitiatorAccess star = context.getProxyApiKeyData().getInitiatorAccess();
        if (star == null || star.coveredBy() != InitiatorAccess.CoveredBy.ADMIN) {
            context.getProxyApiKeyData().setPendingStar(true);
        }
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
            granted.add(declaredStar != null ? declaredStar : ResourceDependencyValidator.consentedStar(star.access()));
        } else if (declaredStar != null) {
            unresolved.add(declaredStar);
        }
        if (star != null && star.coveredBy() == InitiatorAccess.CoveredBy.ADMIN) {
            context.getProxyApiKeyData().setInitiatorAccess(star);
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
        // a star is decided on use: its flag never fails the call
        return unresolved.stream()
                .filter(dependency -> dependency.isRequired() && !ResourceDependencyValidator.isStar(dependency))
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
