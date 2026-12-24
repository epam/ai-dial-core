package com.epam.aidial.core.server.service;

import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.Features;
import com.epam.aidial.core.config.KnownInterface;
import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.config.ResourceDependency;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.InitiatorAccess;
import com.epam.aidial.core.server.data.consent.Consent;
import com.epam.aidial.core.server.data.consent.ResourceConsentStatus;
import com.epam.aidial.core.server.data.consent.ReviewConsentResponse;
import com.epam.aidial.core.server.data.consent.UserResourceConsent;
import com.epam.aidial.core.server.util.BucketBuilder;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import com.epam.aidial.core.storage.util.EtagHeader;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import javax.annotation.Nullable;

@Slf4j
public class ConsentService {

    private static final ReviewConsentResponse ACCEPTED_CONSENT_RESPONSE = new ReviewConsentResponse(null, true, null, null);

    private final DeploymentService deploymentService;

    private final ResourceService resourceService;

    private final UserResourceConsentService resourceConsents;

    private final AdminConsentService adminConsentService;

    private final ApplicationSchemaService applicationSchemaService;

    public ConsentService(DeploymentService deploymentService, ResourceService resourceService, UserResourceConsentService resourceConsents,
                          AdminConsentService adminConsentService, ApplicationSchemaService applicationSchemaService) {
        this.deploymentService = deploymentService;
        this.resourceService = resourceService;
        this.resourceConsents = resourceConsents;
        this.adminConsentService = adminConsentService;
        this.applicationSchemaService = applicationSchemaService;
    }

    public ReviewConsentResponse buildConsent(ProxyContext context, String deploymentId) {
        Deployment rootDeployment = deploymentService.findDeployment(context, deploymentId);
        Alias rootAlias = null;
        Consent newConsent = new Consent();
        if (rootDeployment instanceof Alias alias) {
            // the alias requires what its target requires, and the target pass checks the consent under the
            // target's name; the target is reached through the alias, so it is not looked up by that name
            Deployment target = deploymentService.getAliasService().findTarget(context, alias);
            // the target pass gets the target's grants, so the user reviews the target's declaration
            rootDeployment = target;
            rootAlias = alias;
            addToConsent(newConsent, target.getName(), target);
        }
        addToConsent(newConsent, deploymentId, rootDeployment);
        Deployment root = rootDeployment;
        Map<String, ResourceConsentStatus> dependencyStatuses = new LinkedHashMap<>();
        // an application declared by its name and through an alias is reported once, under the id met first
        Set<String> named = new HashSet<>();
        DependencyChainWalker.walk(deploymentService, context, root, List.of(deploymentId, root.getName()), (id, deployment, alias) -> {
            addToConsent(newConsent, id, deployment);
            if (alias != null) {
                addToConsent(newConsent, deployment.getName(), deployment);
            }
            if (deployment instanceof Application dependency && !dependency.getName().equals(root.getName())
                    && !named.contains(dependency.getName())
                    && resourceConsents.coversCall(context, dependency, alias)) {
                named.add(dependency.getName());
                dependencyStatuses.put(id, resourceConsentStatus(context, dependency, true).setApplication(dependency.getName()));
            }
        });
        boolean noneConsentRequired = newConsent.getDeployments().values().stream().noneMatch(Consent.Deployment::isConsentRequired);
        boolean accepted = noneConsentRequired || isAccepted(readConsent(context, deploymentId), newConsent);
        if (!(rootDeployment instanceof Application application)) {
            return accepted && dependencyStatuses.isEmpty() ? ACCEPTED_CONSENT_RESPONSE
                    : new ReviewConsentResponse(accepted ? null : newConsent, accepted, null, dependencyStatuses);
        }
        List<Consent.ResourceEntry> resources = resourceEntriesOf(application);
        if (!resources.isEmpty()) {
            newConsent.setResources(resources);
        }
        boolean mayCall = resourceConsents.coversCall(context, application, rootAlias);
        return new ReviewConsentResponse(newConsent, accepted, resourceConsentStatus(context, application, mayCall), dependencyStatuses);
    }

    private static boolean isAccepted(@Nullable Consent stored, Consent current) {
        return stored != null && Objects.equals(stored.getDeployments(), current.getDeployments());
    }

    /**
     * What covers each declared request entry, and a consented star the list does not declare, for the caller.
     * {@code mayCall}: the user may call the application with their own rights.
     */
    private ResourceConsentStatus resourceConsentStatus(ProxyContext context, Application application, boolean mayCall) {
        List<ResourceDependency> requests = ResourceDependencyValidator.requestsOf(application);
        ResourceCover current = coverOf(context, application, requests);
        boolean adminConsented = current.adminConsented();
        // what the user consented to is shown as stored; it covers only while the user may call the application
        ResourceCover cover = new ResourceCover(adminConsented, mayCall ? current.consent() : null);
        ResourceCover userOnly = new ResourceCover(false, current.consent());
        List<ResourceConsentStatus.Entry> entries = new ArrayList<>();
        ResourceDependency declaredStar = null;
        for (ResourceDependency dependency : requests) {
            String url = ResourceDependencyValidator.readTargetUrl(dependency);
            if (url == null) {
                continue;
            }
            if (ResourceDependencyValidator.isStar(dependency)) {
                declaredStar = dependency;
                entries.add(starEntry(dependency.getAccess(), cover.coverStar(dependency), userOnly.coverStar(dependency))
                        .setRequired(dependency.isRequired()));
                continue;
            }
            entries.add(new ResourceConsentStatus.Entry().setUrl(url).setAccess(dependency.getAccess())
                    .setConsented(userOnly.coverEntry(dependency)).setCovered(cover.coverEntry(dependency))
                    .setRequired(dependency.isRequired()));
        }
        if (declaredStar == null) {
            InitiatorAccess star = userOnly.coverStar(null);
            if (star != null) {
                entries.add(starEntry(star.access(), star, star));
            }
        }
        return new ResourceConsentStatus().setAdminConsented(adminConsented).setEntries(entries);
    }

    /** What covers the application's request entries: the administrator's approval of the list and the user's current consent. */
    private ResourceCover coverOf(ProxyContext context, Application application, List<ResourceDependency> requests) {
        boolean adminConsented = !requests.isEmpty() && adminConsentService.isAdminConsented(application.getName(), requests);
        return new ResourceCover(adminConsented, resourceConsents.findCurrentConsent(context, application));
    }

    /**
     * The ids, as the chain declares them, of the applications the application declares in {@code dependencies} at any depth
     * whose required star nothing covers and a consent of the user would. One that is gone or that the caller cannot see is
     * skipped: its own pass answers for it. Any other failure propagates.
     */
    public List<String> findDependenciesWithoutStarConsent(ProxyContext context, Application application) {
        Alias callingAlias = context.getCallingAlias();
        Set<String> calledIds = callingAlias == null ? Set.of(application.getName()) : Set.of(application.getName(), callingAlias.getName());
        List<String> ids = new ArrayList<>();
        // an application declared by its name and through an alias is named once, under the id met first
        Set<String> named = new HashSet<>();
        DependencyChainWalker.walkSkippingUnseen(deploymentService, context, application, calledIds, (id, deployment, alias) -> {
            if (deployment instanceof Application dependency && !named.contains(dependency.getName())
                    && isStarConsentMissing(context, dependency, alias, () -> coverOf(context, dependency, ResourceDependencyValidator.requestsOf(dependency)))
                    && !isUndeliverable(dependency)) {
                named.add(dependency.getName());
                ids.add(id);
            }
        });
        return ids;
    }

    /**
     * Whether a consent of the user to the star is all that keeps the user from calling the application, by its declaration:
     * one {@code required} star that nothing covers, every other {@code required} entry covered, and the user may call the
     * application with their own rights. Whether the application can take the grants is {@link #isUndeliverable}'s to say.
     * The cover is read only when the first checks pass.
     */
    public boolean isStarConsentMissing(ProxyContext context, Application application, @Nullable Alias alias,
                                        Supplier<ResourceCover> cover) {
        List<ResourceDependency> requests = ResourceDependencyValidator.requestsOf(application);
        List<ResourceDependency> stars = requests.stream().filter(ResourceDependencyValidator::isStar).toList();
        // a second star is a required failure of its own, which a consent would not fix
        if (stars.size() != 1 || !stars.getFirst().isRequired() || !resourceConsents.coversCall(context, application, alias)) {
            return false;
        }
        ResourceCover current = cover.get();
        return current.coverStar(stars.getFirst()) == null
                && requests.stream().filter(entry -> entry != null && entry.isRequired() && !ResourceDependencyValidator.isStar(entry))
                .allMatch(entry -> ResourceDependencyValidator.readTargetUrl(entry) != null && !current.coverEntry(entry).isEmpty());
    }

    /**
     * Whether the application is an MCP application that does not take the per-request key: no consent reaches it. A schema
     * that cannot be read counts as undeliverable, so the dependency is left to its own pass, as before this check, rather
     * than failing the caller's call.
     */
    private boolean isUndeliverable(Application application) {
        Application.Mcp mcp;
        try {
            mcp = applicationSchemaService.resolveMcp(application);
        } catch (Exception e) {
            log.warn("Cannot read the MCP settings of dependency {}; it is not asked about", application.getName(), e);
            return true;
        }
        return mcp != null && !mcp.isForwardPerRequestKey();
    }

    private static ResourceConsentStatus.Entry starEntry(Set<ResourceAccessType> access, @Nullable InitiatorAccess covered,
                                                         @Nullable InitiatorAccess consented) {
        return new ResourceConsentStatus.Entry().setUrl(ResourceDependencyValidator.STAR).setAccess(access)
                .setConsented(consented == null ? Set.of() : consented.access())
                .setCovered(covered == null ? Set.of() : covered.access());
    }

    /** Adds {@code deployment} to the consent under {@code id}. */
    private static void addToConsent(Consent consent, String id, Deployment deployment) {
        consent.getDeployments().computeIfAbsent(id, key -> new Consent.Deployment()).setConsentRequired(isConsentRequired(deployment));
    }

    public void acceptConsent(ProxyContext context, String deploymentId, Consent consent) {
        ResourceDescriptor descriptor = getResourceDescription(context, deploymentId);
        String consentBody = ProxyUtil.convertToString(consent);
        resourceService.putResource(descriptor, consentBody, EtagHeader.ANY);
    }

    public void verifyUserConsent(ProxyContext context, Deployment deployment) {
        verifyUserConsent(context, deployment, isConsentRequired(deployment.getFeatures()));
    }

    public void verifyUserConsent(ProxyContext context, Deployment deployment, KnownInterface requestedInterface) {
        verifyUserConsent(context, deployment, isConsentRequired(deployment.resolveFeatures(requestedInterface)));
    }

    private void verifyUserConsent(ProxyContext context, Deployment deployment, boolean consentRequired) {
        if (!consentRequired) {
            return;
        }
        String currentDeploymentId = deployment.getName();
        List<String> executionPath = context.getApiKeyData().getExecutionPath();
        String rootDeploymentId = getRootDeploymentId(context, deployment);
        Consent consent = readConsent(context, rootDeploymentId);
        if (consent == null) {
            // missing consent
            fail(rootDeploymentId);
        }
        if (executionPath != null) {
            for (String dep : executionPath) {
                if (!consent.getDeployments().containsKey(dep)) {
                    fail(currentDeploymentId);
                }
            }
        }
        Consent.Deployment consentDeployment = consent.getDeployments().get(currentDeploymentId);
        if (consentDeployment == null || !consentDeployment.isConsentRequired()) {
            fail(currentDeploymentId);
        }
    }

    private static List<Consent.ResourceEntry> resourceEntriesOf(Application application) {
        return Consent.toResourceEntries(ResourceDependencyValidator.requestsOf(application));
    }

    private String getRootDeploymentId(ProxyContext context, Deployment current) {
        if (context.getApiKeyData().getPerRequestKey() == null) {
            return current.getName();
        }
        List<String> executionPath = context.getApiKeyData().getExecutionPath();
        if (executionPath == null || executionPath.isEmpty()) {
            throw new IllegalStateException("Execution path is empty for per-request API key");
        }
        return executionPath.getFirst();
    }

    private static void fail(String deploymentId) {
        throw new PermissionDeniedException("User didn't accept consent to call the deployment: " + deploymentId);
    }

    private Consent readConsent(ProxyContext context, String deploymentId) {
        ResourceDescriptor descriptor = getResourceDescription(context, deploymentId);
        String consent = resourceService.getResource(descriptor);
        return ProxyUtil.convertToObject(consent, Consent.class);
    }

    private static boolean isConsentRequired(Deployment deployment) {
        if (isConsentRequired(deployment.getFeatures())) {
            return true;
        }
        // Consent is accepted for a deployment, so the review must include requirements of its interfaces.
        if (deployment.getInterfaces() != null) {
            for (KnownInterface type : KnownInterface.values()) {
                if (isConsentRequired(deployment.resolveFeatures(type))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isConsentRequired(Features features) {
        return features != null && Boolean.TRUE.equals(features.getConsentRequired());
    }

    /**
     * The id is already decoded - a deployment name from the config, or a path parameter the route decoded -
     * so it is not a url and cannot be validated as one.
     */
    private static ResourceDescriptor getResourceDescription(ProxyContext context, String deploymentId) {
        String bucketLocation = BucketBuilder.buildInitiatorBucket(context);
        return ResourceDescriptorFactory.fromEntityPath(ResourceTypes.USER_CONSENT, bucketLocation, bucketLocation, deploymentId);
    }
}
