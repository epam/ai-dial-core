package com.epam.aidial.core.server.service;

import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.AliasPresentation;
import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.Interceptor;
import com.epam.aidial.core.config.InterfaceMode;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.KnownInterface;
import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.config.RoleBasedEntity;
import com.epam.aidial.core.config.Router;
import com.epam.aidial.core.config.Translator;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.alias.AliasPass;
import com.epam.aidial.core.server.alias.AliasService;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.ListSharedResourcesRequest;
import com.epam.aidial.core.server.data.RouterDecision;
import com.epam.aidial.core.server.data.SharedResourcesResponse;
import com.epam.aidial.core.server.limiter.RateLimiter;
import com.epam.aidial.core.server.security.AccessService;
import com.epam.aidial.core.server.security.EncryptionService;
import com.epam.aidial.core.server.util.BucketBuilder;
import com.epam.aidial.core.server.util.DeploymentEndpointUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.data.MetadataBase;
import com.epam.aidial.core.storage.data.NodeType;
import com.epam.aidial.core.storage.data.ResourceFolderMetadata;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.exception.ResourceNotFoundException;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceType;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import com.epam.aidial.core.storage.util.UrlUtil;
import com.google.common.base.Suppliers;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.tuple.Pair;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.annotation.Nullable;

import static com.epam.aidial.core.storage.resource.ResourceTypes.ALIAS;
import static com.epam.aidial.core.storage.resource.ResourceTypes.APPLICATION;
import static com.epam.aidial.core.storage.resource.ResourceTypes.TOOL_SET;

@Slf4j
public class DeploymentService {

    private static final int NAME_LISTING_PAGE_SIZE = 1000;

    private final EncryptionService encryptionService;

    private final ApplicationService applicationService;

    private final ToolSetService toolSetService;

    private final ResourceService resourceService;

    private final AccessService accessService;

    private final ApplicationSchemaService applicationSchemaService;

    private final AliasService aliasService;

    public DeploymentService(EncryptionService encryptionService, ApplicationService applicationService,
                             AccessService accessService, ToolSetService toolSetService, ResourceService resourceService,
                             ApplicationSchemaService applicationSchemaService, AliasService aliasService) {
        this.encryptionService = encryptionService;
        this.applicationService = applicationService;
        this.toolSetService = toolSetService;
        this.accessService = accessService;
        this.resourceService = resourceService;
        this.applicationSchemaService = applicationSchemaService;
        this.aliasService = aliasService;
    }

    public Deployment findDeployment(ProxyContext context, String id) {
        Deployment deployment = context.getConfig().selectDeployment(id);
        if (deployment != null) {
            if (!hasAccess(context, deployment) && !isGranted(context, deployment)) {
                throwForbiddenDeploymentError(id);
            }
            return deployment;
        }
        ResourceDescriptor deploymentDescriptor = toResourceDescriptor(context, id);
        ResourceType resourceType = deploymentDescriptor.getType();
        return switch (resourceType) {
            case APPLICATION -> applicationService.getApplication(deploymentDescriptor).getValue();
            case TOOL_SET -> toolSetService.getToolSet(deploymentDescriptor).getValue();
            case ALIAS -> findStoredAlias(context, deploymentDescriptor, id);
            default -> throw new IllegalArgumentException("Unknown resource type: " + resourceType);
        };
    }

    /**
     * Whether the caller may use a config deployment by its {@code userRoles}. An alias without {@code userRoles} takes
     * those of its config target; when its target is a resource, or missing, it is let through here, and checked when
     * the target is resolved ({@link AliasService#toPass}, {@link AliasService#toView}).
     */
    private boolean hasAccess(ProxyContext context, Deployment deployment) {
        if (deployment instanceof Alias alias) {
            return !Boolean.FALSE.equals(aliasService.hasConfigAccess(context, alias));
        }
        return deployment.hasAccess(context.getUserRoles());
    }

    /**
     * The public alias stored at {@code resource} ({@code aliases/public/<name>}): read from storage on demand and
     * allowed by its {@code userRoles}. Platform aliases are merged into the config at reload time and are found
     * through the config alias map, not through this method.
     */
    private Alias findStoredAlias(ProxyContext context, ResourceDescriptor resource, String id) {
        Alias alias = aliasService.findStoredAlias(resource);
        if (alias == null) {
            throw new ResourceNotFoundException("Unknown deployment: " + id);
        }
        if (Boolean.FALSE.equals(aliasService.hasConfigAccess(context, alias)) && !isGranted(context, alias)) {
            throwForbiddenDeploymentError(id);
        }
        return alias;
    }

    /**
     * {@link #findDeployment} for a request that calls the deployment: an {@link Alias} becomes the pass that forwards
     * the call to its target, see {@link AliasService#toPass}. For the target pass of an alias call, the alias the key
     * names goes on the context ({@link ProxyContext#getCallingAlias}). May read storage, so it runs on the task executor.
     */
    public Deployment findCallableDeployment(ProxyContext context, String id) {
        return findCallableDeployment(context, id, true);
    }

    /**
     * @param holderLinks whether a delegated link of the key's holder may grant the deployment
     *                    ({@link #grantByHolderLink}): not for an MCP request, which keeps checking the caller's rights
     */
    public Deployment findCallableDeployment(ProxyContext context, String id, boolean holderLinks) {
        if (holderLinks) {
            grantByHolderLink(context, id);
        }
        Deployment deployment = findDeployment(context, id);
        context.setEntryLimitRoles(null);
        if (deployment instanceof Alias alias) {
            return aliasService.toPass(context, alias);
        }
        context.setCallingAlias(findCallingAlias(context, deployment));
        context.setEntryLimitRoles(findEntryLimitRoles(context, deployment));
        return deployment;
    }

    /** {@link #findDeployment} for a view of the deployment, which a holder's link grants too. Not for a listing. */
    public Deployment findViewedDeployment(ProxyContext context, String id) {
        grantByHolderLink(context, id);
        return findDeployment(context, id);
    }

    /**
     * Grants the pass the deployment {@code id} when the request's per-request key was issued to a holder with a
     * delegated link to it: an application or a router in proxy mode of the config. Not while the pass has a decision:
     * a router's candidates are granted by the router's own links. Sets the field only, so a grant made before stays.
     * Reads the config only.
     */
    public static void grantByHolderLink(ProxyContext context, String id) {
        if (context.getDecision() != null) {
            return;
        }
        String grant = holderLinkGrant(context, id);
        if (grant != null) {
            context.setLinkGrant(grant);
        }
    }

    /**
     * The url of {@code id} when the key's holder has a delegated link to it, read in the config as it is now; null
     * otherwise. The key of a config route names the route, which a holder may share its name with: such a key gets
     * nothing.
     */
    @Nullable
    public static String holderLinkGrant(ProxyContext context, String id) {
        String holder = context.getApiKeyData().getSourceDeployment();
        if (holder == null || !isKeyIssuedTo(context, holder)) {
            return null;
        }
        return DeploymentGrants.linkGrant(context.getConfig(), DeploymentGrants.holderLinks(context.getConfig(), holder), id);
    }

    /**
     * The url of the alias {@code name} that created a stored response, when the key was issued to a pass of it, as the
     * key of Core's poll is: Core sends that key to itself only. Null otherwise; nothing is read.
     */
    @Nullable
    public static String aliasPassGrant(ProxyContext context, String name) {
        Config config = context.getConfig();
        boolean alias = config.getAliases().containsKey(name) || isStoredAliasId(name);
        return alias && isKeyIssuedTo(context, name) ? DeploymentGrants.urlOf(config, name) : null;
    }

    /**
     * Whether the request's per-request key was issued to the deployment {@code name}. A name a config route also has
     * does not count: the key of a route names the route.
     */
    public static boolean isKeyIssuedTo(ProxyContext context, String name) {
        ApiKeyData apiKeyData = context.getApiKeyData();
        return apiKeyData.getPerRequestKey() != null && name.equals(apiKeyData.getSourceDeployment())
                && !context.getConfig().getRoutes().containsKey(name);
    }

    /**
     * The alias the request's per-request key names, when the key holds the right to call {@code deployment}: the
     * alias pass wrote the name next to that grant, and the grant carries it on. Null otherwise, and when the alias is
     * gone since.
     */
    @Nullable
    private Alias findCallingAlias(ProxyContext context, Deployment deployment) {
        String name = context.getApiKeyData().getAliasName();
        return name == null || !isGrantedByKey(context, deployment) ? null : findAlias(context, name);
    }

    /**
     * The caller's roles for the limits of {@code deployment} when it is granted and the roles found as before leave
     * the caller none, as for a hidden model behind a delegated link: those in the {@code userRoles} of the deployment
     * the client called first, an alias without {@code userRoles} counting as its target, or all of them when there are
     * none to read. Null when the rule as before leaves the caller a role. May read a stored alias.
     */
    @Nullable
    public List<String> findEntryLimitRoles(ProxyContext context, RoleBasedEntity deployment) {
        List<String> callerRoles = context.getUserRoles();
        if (callerRoles.isEmpty() || !RateLimiter.limitRoles(context, deployment).isEmpty() || !isGranted(context, deployment)) {
            return null;
        }
        String entry = ApiKeyData.resolveRootDeployment(context);
        Set<String> entryRoles = entry == null ? null : findUserRoles(context, entry);
        return entryRoles == null ? callerRoles : callerRoles.stream().filter(entryRoles::contains).toList();
    }

    /**
     * The {@code userRoles} of the deployment {@code name}, an alias without them counting as its target; null when it
     * has none or is not found.
     */
    @Nullable
    private Set<String> findUserRoles(ProxyContext context, String name) {
        Alias alias = findAlias(context, name);
        if (alias == null) {
            Deployment deployment = context.getConfig().selectDeployment(name);
            return deployment == null ? null : deployment.getUserRoles();
        }
        if (alias.getUserRoles() != null) {
            return alias.getUserRoles();
        }
        Deployment target = aliasService.findTarget(context.getConfig(), alias);
        return target == null ? null : target.getUserRoles();
    }

    /**
     * The alias named {@code name}: of the config (platform aliases included), or stored at {@code aliases/public/<name>};
     * null when there is none or {@code name} is null. May read a stored alias.
     */
    @Nullable
    public Alias findAlias(ProxyContext context, @Nullable String name) {
        if (name == null) {
            return null;
        }
        Alias alias = context.getConfig().getAliases().get(name);
        if (alias != null || !name.startsWith(ALIAS.group() + ResourceDescriptor.PATH_SEPARATOR)) {
            return alias;
        }
        try {
            return aliasService.findStoredAlias(ResourceDescriptorFactory.fromAnyUrl(name, encryptionService));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Whether the request's per-request key holds the right to call {@code deployment}: {@code READ} on its url in
     * {@code perRequestSharedResources} ({@link DeploymentGrants}), as the target pass of an alias call holds it. The
     * key is kept by Core and sent only to Core itself.
     */
    public static boolean isGranted(ProxyContext context, RoleBasedEntity deployment) {
        return DeploymentGrants.isGrantedByLink(context, deployment) || isGrantedByKey(context, deployment);
    }

    /**
     * {@link #isGranted} by the key's entry alone, without a delegated link's grant of the pass: whether the alias the
     * key names stands in front of {@code deployment}. A deployment a link grants has no alias in front.
     */
    public static boolean isGrantedByKey(ProxyContext context, RoleBasedEntity deployment) {
        ApiKeyData apiKeyData = context.getApiKeyData();
        return apiKeyData.getPerRequestKey() != null
                && DeploymentGrants.isGranted(apiKeyData, DeploymentGrants.urlOf(context.getConfig(), deployment.getName()));
    }

    /**
     * Whether the pass serves the user's own call: a user's JWT with a user id, and either no per-request key (a direct
     * call) or a key whose execution path holds only the forwarders of that call, in order: the interceptors in front of a
     * decision router, the router, the alias the key names, the interceptors up to the key's own while the pass serves their
     * initial deployment on {@code type}. On the router's own pass a candidate counts when the call to the router did, and
     * the interceptors in front of the router are those the router would run, in order. A decide request's key, an
     * interceptor calling another deployment and a key an application minted do not count: nobody there can be asked.
     */
    public boolean isUsersOwnCall(ProxyContext context, @Nullable KnownInterface type) {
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
            return isForwardedOnly(key, path, 0, isGrantedByKey(context, router),
                    () -> type != null && context.isChainContinuation(router.getName(), type), type);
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
            List<String> expected = type == null ? List.of() : getInterceptors(context, router, type);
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

    /**
     * Whether {@code path} from {@code index} holds nothing but the alias the key names, when it granted the called
     * deployment, and the interceptors of the key's chain up to its own, whose target is the called deployment.
     */
    private static boolean isForwardedOnly(ApiKeyData key, List<String> path, int index, boolean isAliasGranted,
                                           BooleanSupplier isChainContinuation, @Nullable KnownInterface type) {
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

    /**
     * The listing views of the aliases shown as {@code presentation} that the caller may use (by their
     * {@code userRoles}, or the target's): those of the config file (which includes platform aliases merged at reload)
     * and those stored in {@code aliases/public/}. An alias whose target is missing or does not fit is left out.
     * Lists and reads the stored aliases and reads a resource target, so it runs on the task executor.
     */
    public List<Deployment> listAliasViews(ProxyContext context, AliasPresentation presentation) {
        return listAliasViews(context, presentation, this::listStoredAliasesOrNone);
    }

    /**
     * {@link #listAliasViews} with the stored aliases from {@code stored}, so that a request listing several types reads
     * the alias folders once ({@link #storedAliasesOnce}).
     */
    public List<Deployment> listAliasViews(ProxyContext context, AliasPresentation presentation, Supplier<List<Alias>> stored) {
        List<Deployment> views = new ArrayList<>();
        for (Alias alias : listUsableAliases(context, presentation, stored)) {
            Deployment view = aliasService.toView(context, alias);
            if (view != null && view.hasAccess(context.getUserRoles())) {
                views.add(view);
            }
        }
        return views;
    }

    /**
     * The names of the aliases {@link #listAliasViews} lists.
     */
    public List<RoleBasedEntity> listAliasNames(ProxyContext context, AliasPresentation presentation, Supplier<List<Alias>> stored) {
        List<RoleBasedEntity> names = new ArrayList<>();
        for (Alias alias : listUsableAliases(context, presentation, stored)) {
            Deployment view = aliasService.toView(context, alias);
            if (view != null && view.hasAccess(context.getUserRoles())) {
                names.add(alias);
            }
        }
        return names;
    }

    /**
     * The stored aliases, listed and read at the first call only: one listing of {@code aliases/public/} for all the
     * types one request lists. Safe to call from the concurrent tasks of that request.
     */
    public Supplier<List<Alias>> storedAliasesOnce() {
        return Suppliers.memoize(this::listStoredAliasesOrNone);
    }

    /**
     * The stored aliases, or none when storage cannot list or read them: a listing then shows the config deployments
     * and config aliases rather than failing as a whole.
     */
    private List<Alias> listStoredAliasesOrNone() {
        try {
            return aliasService.listStoredAliases();
        } catch (RuntimeException e) {
            log.warn("Can't list the stored aliases; listing without them", e);
            return List.of();
        }
    }

    private List<Alias> listUsableAliases(ProxyContext context, AliasPresentation presentation, Supplier<List<Alias>> stored) {
        List<Alias> usable = new ArrayList<>();
        List<Alias> aliases = new ArrayList<>(context.getConfig().getAliases().values());
        aliases.addAll(stored.get());
        for (Alias alias : aliases) {
            if (alias.getEffectivePresentation() == presentation && !Boolean.FALSE.equals(aliasService.hasConfigAccess(context, alias))) {
                usable.add(alias);
            }
        }
        return usable;
    }

    /**
     * The listing view of the alias {@code id} (a config alias's name or a stored alias's url) when it is shown as
     * {@code presentation}, or null when there is none or its target is missing. Throws
     * {@link PermissionDeniedException} when the caller may not use the alias. May read storage.
     */
    @Nullable
    public Deployment findAliasView(ProxyContext context, String id, AliasPresentation presentation) {
        Alias alias = context.getConfig().getAliases().get(id);
        if (alias == null) {
            ResourceDescriptor resource = toStoredAliasResource(id);
            alias = resource == null ? null : aliasService.findStoredAlias(resource);
        }
        if (alias == null || alias.getEffectivePresentation() != presentation) {
            return null;
        }
        // before the view: it checks a resource target's read access unless a link grants the alias
        grantByHolderLink(context, alias.getName());
        if (Boolean.FALSE.equals(aliasService.hasConfigAccess(context, alias)) && !DeploymentGrants.isGrantedByLink(context, alias)) {
            throwForbiddenDeploymentError(id);
        }
        return aliasService.toView(context, alias);
    }

    /**
     * The alias a listing entry named {@code name} stands for: a config alias by its name, or a stored alias by its
     * url; null when there is none. May read storage.
     */
    @Nullable
    public Alias findListedAlias(ProxyContext context, String name) {
        Alias alias = context.getConfig().getAliases().get(name);
        if (alias != null) {
            return alias;
        }
        ResourceDescriptor resource = toStoredAliasResource(name);
        return resource == null ? null : aliasService.findStoredAlias(resource);
    }

    /**
     * Whether {@code id} names a stored alias by its url, {@code aliases/<bucket>/<path>}: the ids a deployment listing
     * by id must look up in storage rather than in the config.
     */
    public static boolean isStoredAliasId(String id) {
        return id.startsWith(ResourceTypes.ALIAS.group() + ResourceDescriptor.PATH_SEPARATOR);
    }

    @Nullable
    private ResourceDescriptor toStoredAliasResource(String id) {
        if (!isStoredAliasId(id)) {
            return null;
        }
        try {
            return ResourceDescriptorFactory.fromAnyUrl(UrlUtil.encodePath(id), encryptionService);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * The listing view of an alias {@link #findDeployment} returned, or null when its target is missing.
     */
    @Nullable
    public Deployment toAliasView(ProxyContext context, Alias alias) {
        return aliasService.toView(context, alias);
    }

    public AliasService getAliasService() {
        return aliasService;
    }

    public  <T extends Deployment> List<T> listDeployments(ProxyContext context, ResourceTypes resourceType, DeploymentExtractor extractor) {
        List<T> deployments = new ArrayList<>();
        log.debug("Start private {} listing", resourceType.group());
        deployments.addAll(getPrivateDeployments(context, resourceType, extractor));
        log.debug("Finish private {} listing", resourceType.group());
        log.debug("Start shared {} listing", resourceType.group());
        deployments.addAll(getSharedDeployments(context, resourceType, extractor));
        log.debug("Finish shared {} listing", resourceType.group());
        log.debug("Start public {} listing", resourceType.group());
        deployments.addAll(getPublicDeployments(context, resourceType, extractor));
        log.debug("Finish public {} listing", resourceType.group());
        return deployments;
    }

    /**
     * Lists the caller's accessible deployments by name only - one {@code entitySupplier}-built
     * {@link RoleBasedEntity} per resource, carrying just the resource url as its name, never a fully
     * populated {@link Deployment}. Unlike {@link #listDeployments}, this never reads a resource's
     * content: a caller wanting only a name (e.g. to key a rate-limit lookup) would otherwise pay for
     * parsing every accessible resource's full body - and for an Application, resolving its
     * schema/mcp/viewerUrl on top - none of which the name alone needs. The service stays agnostic to
     * which concrete {@link RoleBasedEntity} the caller wants back; {@code entitySupplier} is invoked
     * once per listed resource, never shared/reused across entries.
     */
    public List<RoleBasedEntity> listDeploymentNames(
            ProxyContext context, ResourceTypes resourceType, Supplier<? extends RoleBasedEntity> entitySupplier) {
        List<RoleBasedEntity> names = new ArrayList<>();
        log.debug("Start private {} name listing", resourceType.group());
        names.addAll(getPrivateDeploymentNames(context, resourceType, entitySupplier));
        log.debug("Finish private {} name listing", resourceType.group());
        log.debug("Start shared {} name listing", resourceType.group());
        names.addAll(getSharedDeploymentNames(context, resourceType, entitySupplier));
        log.debug("Finish shared {} name listing", resourceType.group());
        log.debug("Start public {} name listing", resourceType.group());
        names.addAll(getPublicDeploymentNames(context, resourceType, entitySupplier));
        log.debug("Finish public {} name listing", resourceType.group());
        return names;
    }

    /**
     * Whether an administrator may approve the application: one from the config, in the public or a review bucket, or in
     * the administrator's own. The right to read it is not enough: its owner or sharer keeps control of it.
     */
    public boolean isApprovableLocation(ProxyContext context, String deploymentId) {
        if (context.getConfig().selectDeployment(deploymentId) != null) {
            return true;
        }
        ResourceDescriptor resource = toResourceDescriptor(context, deploymentId);
        return resource.isPublic() || PublicationService.isReviewBucket(resource)
                || accessService.isOwnerOf(context, resource.getBucketName());
    }

    private ResourceDescriptor toResourceDescriptor(ProxyContext context, String resourceUrl) {
        String url;
        ResourceDescriptor resource;

        try {
            url = UrlUtil.encodePath(resourceUrl);
            resource = ResourceDescriptorFactory.fromAnyUrl(url, encryptionService);
        } catch (Throwable ignore) {
            throw new ResourceNotFoundException("Unknown deployment: " + resourceUrl);
        }

        if (resource.isFolder()) {
            throw new ResourceNotFoundException("Invalid deployment url: " + url);
        }
        // aliases live directly in aliases/public/ or aliases/platform/: another bucket or a folder holds no alias
        if (resource.getType() == ALIAS && !AliasService.isStoredAliasLocation(resource)) {
            throw new ResourceNotFoundException("Unknown deployment: " + resourceUrl);
        }

        if (!accessService.hasReadAccess(resource, context)) {
            throwForbiddenDeploymentError(resourceUrl);
        }

        return resource;
    }

    /** The application {@code name} names, in the config or stored, whoever may call it; null when there is none. */
    @Nullable
    public Application findApplication(ProxyContext context, String name) {
        if (context.getConfig().selectDeployment(name) instanceof Application application) {
            return application;
        }
        try {
            ResourceDescriptor descriptor = ResourceDescriptorFactory.fromAnyUrl(name, encryptionService);
            return descriptor.getType() == ResourceTypes.APPLICATION ? applicationService.getApplication(descriptor).getValue() : null;
        } catch (ResourceNotFoundException | IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Whether the initiator may call the application with their own rights along the path of the call: through the
     * alias the call came by when there is one, else the application's own. A delegated link and the calling key's
     * grants never count, nor global-reader rights: the roles and the initiator's reach decide.
     */
    public boolean mayInitiatorCall(ProxyContext context, Application application, @Nullable Alias alias) {
        if (alias != null && alias.getUserRoles() != null) {
            return alias.hasAccess(context.getUserRoles());
        }
        if (context.getConfig().selectDeployment(application.getName()) != null) {
            return application.hasAccess(context.getUserRoles());
        }
        try {
            ResourceDescriptor descriptor = ResourceDescriptorFactory.fromAnyUrl(application.getName(), encryptionService);
            return accessService.lookupInitiatorPermissions(Set.of(descriptor), context)
                    .getOrDefault(descriptor, Set.of()).contains(ResourceAccessType.READ);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static void throwForbiddenDeploymentError(String deploymentId) {
        throw new PermissionDeniedException("Forbidden deployment: " + deploymentId);
    }

    private <T extends  Deployment> List<T> getPrivateDeployments(ProxyContext context, ResourceTypes resourceType, DeploymentExtractor extractor) {
        String location = BucketBuilder.buildInitiatorBucket(context);
        String bucket = encryptionService.encrypt(location);

        ResourceDescriptor folder = ResourceDescriptorFactory.fromDecoded(resourceType, bucket, location, null);
        return getDeployments(folder, context, resourceType, extractor);
    }

    private <T extends  Deployment> List<T> getDeployments(ResourceDescriptor resource, ProxyContext ctx,
                                                           ResourceTypes resourceType, DeploymentExtractor extractor) {
        Consumer<ResourceFolderMetadata> noop = ignore -> {
        };
        return getDeployments(resource, noop, ctx, resourceType, extractor);
    }

    private <T extends  Deployment> List<T> getDeployments(ResourceDescriptor resource, Consumer<ResourceFolderMetadata> filter,
                                                           ProxyContext ctx, ResourceTypes resourceType, DeploymentExtractor extractor) {
        if (!resource.isFolder() || resource.getType() != resourceType) {
            throw new IllegalArgumentException("Invalid deployment folder: " + resource.getUrl());
        }

        List<Pair<ResourceItemMetadata, String>> items = resourceService.listResources(resource, filter);
        return extractor.<T>extract(items, ctx);
    }

    private <T extends  Deployment> List<T> getSharedDeployments(ProxyContext context, ResourceTypes resourceType, DeploymentExtractor extractor) {
        String location = BucketBuilder.buildInitiatorBucket(context);
        String bucket = encryptionService.encrypt(location);

        ListSharedResourcesRequest request = new ListSharedResourcesRequest();
        request.setResourceTypes(Set.of(resourceType));

        ShareService shares = context.getProxy().getShareService();
        SharedResourcesResponse response = shares.listSharedWithMe(bucket, location, request);
        Set<MetadataBase> metadata = response.getResources();

        List<T> list = new ArrayList<>();
        List<ResourceItemMetadata> deployments = metadata.stream()
                .filter(meta -> meta instanceof ResourceItemMetadata).map(meta -> (ResourceItemMetadata) meta).toList();
        List<Pair<ResourceItemMetadata, String>> deploymentContent = new ArrayList<>();
        resourceService.load(deployments, deploymentContent);
        list.addAll(extractor.<T>extract(deploymentContent, context));

        List<MetadataBase> folders = metadata.stream()
                .filter(meta -> meta instanceof ResourceFolderMetadata).toList();
        for (MetadataBase folder : folders) {
            ResourceDescriptor resource = ResourceDescriptorFactory.fromAnyUrl(folder.getUrl(), encryptionService);
            list.addAll(getDeployments(resource, context, resourceType, extractor));
        }
        return list;
    }

    private <T extends  Deployment> List<T> getPublicDeployments(ProxyContext context, ResourceTypes resourceType, DeploymentExtractor extractor) {
        ResourceDescriptor folder = ResourceDescriptorFactory.fromDecoded(resourceType, ResourceDescriptor.PUBLIC_BUCKET, ResourceDescriptor.PUBLIC_LOCATION, null);
        AccessService accessService = context.getProxy().getAccessService();
        return getDeployments(folder, page -> accessService.filterForbidden(context, folder, page), context, resourceType, extractor);
    }

    private List<RoleBasedEntity> getPrivateDeploymentNames(
            ProxyContext context, ResourceTypes resourceType, Supplier<? extends RoleBasedEntity> entitySupplier) {
        String location = BucketBuilder.buildInitiatorBucket(context);
        String bucket = encryptionService.encrypt(location);

        ResourceDescriptor folder = ResourceDescriptorFactory.fromDecoded(resourceType, bucket, location, null);
        return getDeploymentNames(folder, ignore -> { }, entitySupplier);
    }

    private List<RoleBasedEntity> getDeploymentNames(
            ResourceDescriptor resource, Consumer<ResourceFolderMetadata> filter, Supplier<? extends RoleBasedEntity> entitySupplier) {
        if (!resource.isFolder()) {
            throw new IllegalArgumentException("Invalid deployment folder: " + resource.getUrl());
        }

        List<RoleBasedEntity> names = new ArrayList<>();
        String token = null;
        do {
            ResourceFolderMetadata page = resourceService.getFolderMetadata(resource, token, NAME_LISTING_PAGE_SIZE, true);
            if (page == null) {
                break;
            }
            filter.accept(page);
            for (MetadataBase item : page.getItems()) {
                if (item.getNodeType() == NodeType.ITEM) {
                    names.add(toRoleBasedEntity(item, entitySupplier));
                }
            }
            token = page.getNextToken();
        } while (token != null);
        return names;
    }

    private List<RoleBasedEntity> getSharedDeploymentNames(
            ProxyContext context, ResourceTypes resourceType, Supplier<? extends RoleBasedEntity> entitySupplier) {
        String location = BucketBuilder.buildInitiatorBucket(context);
        String bucket = encryptionService.encrypt(location);

        ListSharedResourcesRequest request = new ListSharedResourcesRequest();
        request.setResourceTypes(Set.of(resourceType));

        ShareService shares = context.getProxy().getShareService();
        SharedResourcesResponse response = shares.listSharedWithMe(bucket, location, request);
        Set<MetadataBase> metadata = response.getResources();

        List<RoleBasedEntity> names = new ArrayList<>();
        for (MetadataBase meta : metadata) {
            if (meta instanceof ResourceItemMetadata item) {
                names.add(toRoleBasedEntity(item, entitySupplier));
            }
        }
        for (MetadataBase meta : metadata) {
            if (meta instanceof ResourceFolderMetadata) {
                ResourceDescriptor resource = ResourceDescriptorFactory.fromAnyUrl(meta.getUrl(), encryptionService);
                names.addAll(getDeploymentNames(resource, ignore -> { }, entitySupplier));
            }
        }
        return names;
    }

    private List<RoleBasedEntity> getPublicDeploymentNames(
            ProxyContext context, ResourceTypes resourceType, Supplier<? extends RoleBasedEntity> entitySupplier) {
        ResourceDescriptor folder = ResourceDescriptorFactory.fromDecoded(resourceType, ResourceDescriptor.PUBLIC_BUCKET, ResourceDescriptor.PUBLIC_LOCATION, null);
        AccessService accessService = context.getProxy().getAccessService();
        return getDeploymentNames(folder, page -> accessService.filterForbidden(context, folder, page), entitySupplier);
    }

    /**
     * A bare {@code entitySupplier}-built shell carrying only the resource url as its name - the one
     * field a rate-limit lookup keys on. The supplier is the caller's choice, so this stays agnostic to
     * which concrete {@link RoleBasedEntity} kind is being listed (e.g. an {@link Application} shell,
     * left with a {@code null} {@code userRoles} - "applies to all" - matching what a real custom
     * application would carry: {@code prepareApplication} always clears it, so no resource-based
     * Application is ever actually restricted by it).
     */
    private static RoleBasedEntity toRoleBasedEntity(MetadataBase item, Supplier<? extends RoleBasedEntity> entitySupplier) {
        RoleBasedEntity shell = entitySupplier.get();
        shell.setName(item.getUrl());
        return shell;
    }

    public interface DeploymentExtractor {
        <T extends  Deployment> List<T> extract(List<Pair<ResourceItemMetadata, String>> items, ProxyContext context);
    }

    /**
     * The deployment's interceptors that run when Core calls them on {@code hop}: chat completions for a chat or
     * embeddings request, the Responses API or Anthropic Messages for theirs.
     */
    public List<String> getInterceptors(ProxyContext context, Deployment deployment, KnownInterface hop) {
        if (deployment instanceof AliasPass) {
            // global and target interceptors run in the target pass, once
            return List.of();
        }
        Config config = context.getConfig();
        List<String> result = new ArrayList<>(config.getGlobalInterceptors());
        if (deployment instanceof Application application) {
            List<String> appTypeInterceptors = applicationSchemaService.getInterceptors(application);
            mergeInterceptors(appTypeInterceptors, result);
        }
        List<String> localInterceptors = deployment.getInterceptors();
        mergeInterceptors(localInterceptors, result);
        result.removeIf(name -> {
            if (isRunOn(config.getInterceptors().get(name), hop, config.getTranslators())) {
                return false;
            }
            log.info("Skipping interceptor {} of deployment {}: it does not serve {}", name, deployment.getName(), hop.getValue());
            return true;
        });
        return result;
    }

    /**
     * An interceptor runs on a hop only when it declares the hop's interface: a URL for it, or a translator reference,
     * resolved or not, so a guard whose translator is gone fails the request at its pass rather than being bypassed. An
     * Anthropic hop needs a pass-through entry with a URL, because Core calls no translator there.
     */
    private static boolean isRunOn(@Nullable Interceptor interceptor, KnownInterface hop, Map<String, Translator> translators) {
        if (interceptor == null) {
            // its pass answers that the interceptor is not found, as on every route
            return true;
        }
        if (hop == InterfaceType.ANTHROPIC_MESSAGES) {
            return DeploymentEndpointUtil.resolveMode(interceptor, hop) == InterfaceMode.PASSTHROUGH
                    && DeploymentEndpointUtil.resolveServingEndpoint(interceptor, hop, translators) != null;
        }
        return DeploymentEndpointUtil.isInterfaceDeclared(interceptor, hop);
    }

    private static void mergeInterceptors(List<String> source, List<String> destination) {
        for (String interceptor : source) {
            if (!destination.contains(interceptor)) {
                destination.add(interceptor);
            }
        }
    }

}
