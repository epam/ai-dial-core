package com.epam.aidial.core.server.function;

import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.config.ResourceDependency;
import com.epam.aidial.core.config.Router;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.alias.AliasPass;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.AuthBucket;
import com.epam.aidial.core.server.data.InitiatorAccess;
import com.epam.aidial.core.server.data.RouterDecision;
import com.epam.aidial.core.server.data.consent.Consent;
import com.epam.aidial.core.server.data.consent.UserResourceConsent;
import com.epam.aidial.core.server.log.ResourceDependencyAuditLog;
import com.epam.aidial.core.server.service.DeploymentService;
import com.epam.aidial.core.server.service.ResourceConsentRequiredException;
import com.epam.aidial.core.server.service.ResourceCover;
import com.epam.aidial.core.server.service.ResourceDependencyValidator;
import com.epam.aidial.core.server.util.BucketBuilder;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.util.UrlUtil;
import com.google.common.annotations.VisibleForTesting;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.annotation.Nullable;

/**
 * Bakes the called application's covered resource dependencies into its per-request key, each explicit entry only as far
 * as the initiator can reach the target on their own standing, and records a covered star. An entry is covered by the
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
            boolean asksUser = hasKeyToBakeInto && isUsersOwnCall(context, proxy, type);
            // an API-key initiator holds no consent, so its call never reads one
            UserResourceConsent consent = hasKeyToBakeInto && context.getExtractedClaims() != null ? findCoveringConsent(application) : null;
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

    /**
     * Whether the pass serves the user's own call: a user's JWT with a user id, and either no per-request key (a direct
     * call) or a key whose execution path holds only the forwarders of that call, in order: the interceptors in front of a
     * decision router, the router, the alias the key names, the interceptors up to the key's own while the pass serves their
     * initial deployment on {@code type}. On the router's own pass a candidate counts when the call to the router did, and
     * the interceptors in front of the router are those the router would run, in order. A decide request's key, an
     * interceptor calling another deployment and a key an application minted do not count: nobody there can be asked.
     */
    @VisibleForTesting
    static boolean isUsersOwnCall(ProxyContext context, Proxy proxy, @Nullable InterfaceType type) {
        if (context.getExtractedClaims() == null || context.getUserId() == null) {
            return false;
        }
        ApiKeyData key = context.getApiKeyData();
        if (context.isOriginalRequest()) {
            return true;
        }
        List<String> path = key.getExecutionPath();
        if (path == null || path.isEmpty()) {
            return false;
        }
        RouterDecision decision = context.getDecision();
        if (decision != null) {
            // the pass serves a candidate of the router the key was minted for
            Router router = decision.getRouter();
            return isForwardedOnly(key, path, 0, DeploymentService.isGrantedByKey(context, router),
                    () -> type != null && isChainTarget(key, router.getName(), type), type);
        }
        // a proxy router forwards the client's request to itself: its key and its calls are not the user's
        Map<String, Router> routers = context.getConfig().getRouters();
        int routerAt = 0;
        while (routerAt < path.size() && !isDecisionRouter(routers.get(path.get(routerAt)))) {
            routerAt++;
        }
        int index = 0;
        if (routerAt < path.size()) {
            Router router = routers.get(path.get(routerAt));
            List<String> expected = type == null ? List.of() : proxy.getDeploymentService().getInterceptors(context, router, type);
            if (!path.subList(0, routerAt).equals(expected)) {
                return false;
            }
            index = routerAt + 1;
        }
        return isForwardedOnly(key, path, index, context.getCallingAlias() != null, () -> type != null && context.isChainContinuation(type), type);
    }

    private static boolean isDecisionRouter(@Nullable Router router) {
        return router != null && router.getMode() == Router.Mode.DECISION;
    }

    /** Whether the key's chain targets the deployment {@code name} on {@code type}, the name being stored decoded. */
    private static boolean isChainTarget(ApiKeyData key, String name, InterfaceType type) {
        return UrlUtil.tryDecodePath(name).equals(key.getInitialDeployment()) && type.getValue().equals(key.getInitialDeploymentApi());
    }

    /**
     * Whether {@code path} from {@code index} holds nothing but the alias the key names, when it granted the called
     * deployment, and the interceptors of the key's chain up to its own, whose target is the called deployment.
     */
    private static boolean isForwardedOnly(ApiKeyData key, List<String> path, int index, boolean isAliasGranted,
                                           BooleanSupplier isChainContinuation, @Nullable InterfaceType type) {
        boolean isAliasConsumed = index < path.size() && path.get(index).equals(key.getAliasName()) && isAliasGranted;
        if (isAliasConsumed) {
            index++;
        }
        List<String> interceptorPath = path.subList(index, path.size());
        if (!key.isInterceptor()) {
            return isAliasConsumed && interceptorPath.isEmpty();
        }
        return interceptorPath.equals(key.getInterceptors().subList(0, key.getInterceptorIndex() + 1))
                && type != null && isChainContinuation.getAsBoolean();
    }

    private void resolve(Application application, List<ResourceDependency> declaration, @Nullable UserResourceConsent consent,
                         boolean hasKeyToBakeInto, boolean asksUser) {
        String applicationId = application.getName();
        boolean adminConsented = hasKeyToBakeInto && !declaration.isEmpty()
                && proxy.getAdminConsentService().isAdminConsented(applicationId, declaration);
        Resolution resolution = hasKeyToBakeInto ? resolveCovered(declaration, new ResourceCover(adminConsented, consent))
                : Resolution.unresolved(declaration);

        ResourceDependencyAuditLog.grant(context, applicationId, Consent.toResourceEntries(resolution.granted()));
        ResourceDependencyAuditLog.denial(context, applicationId, Consent.toResourceEntries(resolution.unresolved()));
        List<String> requiredFailures = requiredUrlsOf(resolution.unresolved());
        boolean isRootAskable = asksUser && isAskable(application, requiredFailures);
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

    /**
     * Whether the user's consent to the star would fix the application's refusal: the application declares one star, which is
     * its only required failure and nothing covers it, and the user may call the application with their own rights.
     */
    private boolean isAskable(Application application, List<String> requiredFailures) {
        // a config file may declare a second star: that star is a required failure a consent would not fix
        long stars = ResourceDependencyValidator.requestsOf(application).stream().filter(ResourceDependencyValidator::isStar).count();
        return stars == 1 && requiredFailures.equals(List.of(ResourceDependencyValidator.STAR))
                && proxy.getUserResourceConsentService().coversCall(context, application, context.getCallingAlias());
    }

    private Resolution resolveCovered(List<ResourceDependency> declaration, ResourceCover cover) {
        // a token without a user id or project has no bucket: a {current-user} target resolves to nothing for it
        AuthBucket userBucket = context.getUserId() != null || context.getProject() != null ? BucketBuilder.buildBucket(context) : null;
        List<ResolvedTarget> resolvedTargets = new ArrayList<>();
        List<ResourceDependency> granted = new ArrayList<>();
        List<ResourceDependency> unresolved = new ArrayList<>();
        ResourceDependency declaredStar = null;
        for (ResourceDependency dependency : declaration) {
            if (ResourceDependencyValidator.isStar(dependency)) {
                // a list holds one star; a config file may hold more, and only the first counts
                if (declaredStar == null) {
                    declaredStar = dependency;
                } else {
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
            context.getProxyApiKeyData().setInitiatorAccess(star);
            granted.add(declaredStar != null ? declaredStar : consentedStar(star));
        } else if (declaredStar != null) {
            unresolved.add(declaredStar);
        }
        Resolution reachable = bakeReachableGrants(resolvedTargets);
        return new Resolution(Stream.concat(granted.stream(), reachable.granted().stream()).toList(),
                Stream.concat(unresolved.stream(), reachable.unresolved().stream()).toList());
    }

    /** An undeclared star the user consented to, for the audit line. */
    private static ResourceDependency consentedStar(InitiatorAccess star) {
        return new ResourceDependency().setKind(ResourceDependency.KIND)
                .setTarget(new ResourceDependency.Target().setUrl(ResourceDependencyValidator.STAR))
                .setAccess(star.access());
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
