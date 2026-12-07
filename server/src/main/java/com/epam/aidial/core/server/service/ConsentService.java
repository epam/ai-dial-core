package com.epam.aidial.core.server.service;

import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.Features;
import com.epam.aidial.core.config.InterfaceType;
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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import javax.annotation.Nullable;

public class ConsentService {

    private static final ReviewConsentResponse ACCEPTED_CONSENT_RESPONSE = new ReviewConsentResponse(null, true, null);

    private final DeploymentService deploymentService;

    private final ResourceService resourceService;

    private final UserResourceConsentService resourceConsents;

    private final AdminConsentService adminConsentService;

    public ConsentService(DeploymentService deploymentService, ResourceService resourceService, UserResourceConsentService resourceConsents,
                          AdminConsentService adminConsentService) {
        this.deploymentService = deploymentService;
        this.resourceService = resourceService;
        this.resourceConsents = resourceConsents;
        this.adminConsentService = adminConsentService;
    }

    public ReviewConsentResponse buildConsent(ProxyContext context, String deploymentId) {
        Set<String> seen = new HashSet<>();
        ArrayDeque<String> queue = new ArrayDeque<>();
        queue.offer(deploymentId);
        seen.add(deploymentId);
        Consent newConsent = new Consent();
        boolean noneConsentRequired = true;
        Deployment rootDeployment = null;
        Alias rootAlias = null;
        while (!queue.isEmpty()) {
            String currentDeploymentId = queue.poll();
            Deployment deployment = deploymentService.findDeployment(context, currentDeploymentId);
            if (deployment instanceof Alias alias) {
                // the alias requires what its target requires, and the target pass checks the consent under the
                // target's name; the target is reached through the alias, so it is not looked up by that name
                Deployment target = deploymentService.getAliasService().findTarget(context, alias);
                if (currentDeploymentId.equals(deploymentId)) {
                    // the target pass gets the target's grants, so the user reviews the target's declaration
                    rootDeployment = target;
                    rootAlias = alias;
                }
                noneConsentRequired &= !addToConsent(newConsent, currentDeploymentId, target, queue, seen);
                if (seen.add(target.getName())) {
                    addToConsent(newConsent, target.getName(), target, queue, seen);
                }
            } else {
                if (currentDeploymentId.equals(deploymentId)) {
                    rootDeployment = deployment;
                }
                noneConsentRequired &= !addToConsent(newConsent, currentDeploymentId, deployment, queue, seen);
            }
        }
        boolean accepted = noneConsentRequired || isAccepted(readConsent(context, deploymentId), newConsent);
        if (!(rootDeployment instanceof Application application)) {
            return accepted ? ACCEPTED_CONSENT_RESPONSE : new ReviewConsentResponse(newConsent, false, null);
        }
        List<Consent.ResourceEntry> resources = resourceEntriesOf(application);
        if (!resources.isEmpty()) {
            newConsent.setResources(resources);
        }
        return new ReviewConsentResponse(newConsent, accepted, resourceConsentStatus(context, application, rootAlias));
    }

    private static boolean isAccepted(@Nullable Consent stored, Consent current) {
        return stored != null && Objects.equals(stored.getDeployments(), current.getDeployments());
    }

    /** What covers each declared request entry, and a consented star the list does not declare, for the caller. */
    private ResourceConsentStatus resourceConsentStatus(ProxyContext context, Application application, @Nullable Alias alias) {
        List<ResourceDependency> requests = ResourceDependencyValidator.requestsOf(application);
        boolean adminConsented = !requests.isEmpty() && adminConsentService.isAdminConsented(application.getName(), requests);
        // what the user consented to is shown as stored; it covers only while the user may call the application
        UserResourceConsent consent = resourceConsents.findCurrentConsent(context, application);
        boolean covers = consent != null && resourceConsents.coversCall(context, application, alias);
        ResourceCover cover = new ResourceCover(adminConsented, covers ? consent : null);
        ResourceCover userOnly = new ResourceCover(false, consent);
        List<ResourceConsentStatus.Entry> entries = new ArrayList<>();
        ResourceDependency declaredStar = null;
        for (ResourceDependency dependency : requests) {
            String url = ResourceDependencyValidator.readTargetUrl(dependency);
            if (url == null) {
                continue;
            }
            if (ResourceDependencyValidator.isStar(dependency)) {
                declaredStar = dependency;
                entries.add(starEntry(dependency.getAccess(), cover.coverStar(dependency), userOnly.coverStar(dependency)));
                continue;
            }
            entries.add(new ResourceConsentStatus.Entry().setUrl(url).setAccess(dependency.getAccess())
                    .setConsented(userOnly.coverEntry(dependency)).setCovered(cover.coverEntry(dependency)));
        }
        if (declaredStar == null) {
            InitiatorAccess star = userOnly.coverStar(null);
            if (star != null) {
                entries.add(starEntry(star.access(), star, star));
            }
        }
        return new ResourceConsentStatus().setAdminConsented(adminConsented).setEntries(entries);
    }

    private static ResourceConsentStatus.Entry starEntry(Set<ResourceAccessType> access, @Nullable InitiatorAccess covered,
                                                         @Nullable InitiatorAccess consented) {
        return new ResourceConsentStatus.Entry().setUrl(ResourceDependencyValidator.STAR).setAccess(access)
                .setConsented(consented == null ? Set.of() : consented.access())
                .setCovered(covered == null ? Set.of() : covered.access());
    }

    /**
     * Adds {@code deployment} to the consent under {@code id} and queues its dependencies; returns whether it requires
     * consent.
     */
    private static boolean addToConsent(Consent consent, String id, Deployment deployment, ArrayDeque<String> queue, Set<String> seen) {
        boolean consentRequired = isConsentRequired(deployment);
        consent.getDeployments().computeIfAbsent(id, key -> new Consent.Deployment()).setConsentRequired(consentRequired);
        for (String dependency : deployment.getDependencies()) {
            if (seen.add(dependency)) {
                queue.offer(dependency);
            }
        }
        return consentRequired;
    }

    public void acceptConsent(ProxyContext context, String deploymentId, Consent consent) {
        ResourceDescriptor descriptor = getResourceDescription(context, deploymentId);
        String consentBody = ProxyUtil.convertToString(consent);
        resourceService.putResource(descriptor, consentBody, EtagHeader.ANY);
    }

    public void verifyUserConsent(ProxyContext context, Deployment deployment) {
        verifyUserConsent(context, deployment, isConsentRequired(deployment.getFeatures()));
    }

    public void verifyUserConsent(ProxyContext context, Deployment deployment, InterfaceType requestedInterface) {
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
            for (InterfaceType type : InterfaceType.values()) {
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
