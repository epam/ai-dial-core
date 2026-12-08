package com.epam.aidial.core.server.service;

import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.config.ResourceDependency;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.InitiatorAccess;
import com.epam.aidial.core.server.data.consent.Consent;
import com.epam.aidial.core.server.data.consent.ResourceConsentDecision;
import com.epam.aidial.core.server.data.consent.ResourceConsentList;
import com.epam.aidial.core.server.data.consent.UserResourceConsent;
import com.epam.aidial.core.server.util.BucketBuilder;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.exception.ResourceNotFoundException;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceType;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.tuple.Pair;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.annotation.Nullable;

import static com.epam.aidial.core.storage.http.HttpStatus.BAD_REQUEST;

/**
 * The users' consents to applications' resource entries: one record per user and application, under the user's bucket
 * location, named as the admin-consent record is ({@link AdminConsentService#recordPath}). Resolves the application,
 * checks a decision against its list and stores it, and decides when a consent covers a call.
 */
@Slf4j
@RequiredArgsConstructor
public class UserResourceConsentService {

    private final ResourceService resourceService;

    private final DeploymentService deploymentService;

    /** A decision checked against the application; nothing is written yet. */
    public record Decision(String applicationName, @Nullable Long createdAt, List<Consent.ResourceEntry> entries) {
    }

    /**
     * Checks a user's decision for the application {@code deploymentId} names, or the application an alias there
     * targets, with the caller's own right to call through {@code deploymentId}: 400 for a decision the application
     * does not allow, 403 when the caller may not call, 404 for an id that is not an application.
     */
    public Decision checkDecision(ProxyContext context, String deploymentId, ResourceConsentDecision decision) {
        List<Consent.ResourceEntry> entries = decision.getEntries();
        if (entries == null || entries.isEmpty()) {
            throw new HttpException(BAD_REQUEST, "Resource consent names no entries");
        }
        for (Consent.ResourceEntry entry : entries) {
            if (entry == null || entry.getUrl() == null || entry.getAccess() == null || entry.getAccess().isEmpty()
                    || entry.getAccess().stream().anyMatch(Objects::isNull)) {
                throw new HttpException(BAD_REQUEST, "Resource consent names no rights for: " + (entry == null ? null : entry.getUrl()));
            }
        }
        Application application = consentedApplication(context, deploymentId);
        List<ResourceDependency> requests = ResourceDependencyValidator.requestsOf(application);
        for (Consent.ResourceEntry entry : entries) {
            checkAgainstDeclaration(entry, requests);
        }
        if (findDescriptor(BucketBuilder.buildInitiatorBucket(context), application.getName()) == null) {
            throw new HttpException(BAD_REQUEST, "Id too long for a resource consent record: " + deploymentId);
        }
        return new Decision(application.getName(), application.getCreatedAt(), entries);
    }

    /** The name of the application {@code deploymentId} names, with the caller checks of {@link #checkDecision}: for a No to it. */
    public String checkDecline(ProxyContext context, String deploymentId) {
        return consentedApplication(context, deploymentId).getName();
    }

    public void applyDecision(ProxyContext context, Decision decision) {
        decide(BucketBuilder.buildInitiatorBucket(context), decision.applicationName(), decision.createdAt(), decision.entries());
    }

    /** Removes the caller's record named {@code recordName}, or its entry for {@code url}; returns what was removed. */
    public List<Consent.ResourceEntry> revokeConsent(ProxyContext context, String recordName, @Nullable String url) {
        return revoke(BucketBuilder.buildInitiatorBucket(context), recordName, url);
    }

    /** The caller's records, each marked stale when its application is gone or was re-created since. */
    public ResourceConsentList listConsents(ProxyContext context) {
        List<ResourceConsentList.Item> items = new ArrayList<>();
        for (Map.Entry<String, UserResourceConsent> record : list(BucketBuilder.buildInitiatorBucket(context)).entrySet()) {
            Application application = deploymentService.findApplication(context, record.getKey());
            boolean stale = application == null || !Objects.equals(application.getCreatedAt(), record.getValue().getCreatedAt());
            items.add(new ResourceConsentList.Item(record.getKey(), record.getValue().getEntries(), stale));
        }
        return new ResourceConsentList(items);
    }

    /**
     * The initiator's consent to the application when it covers this call: given for the application's current
     * creation time, and the initiator may call the application along the path of the call ({@link #coversCall}).
     * Null otherwise, and always for an API-key initiator.
     */
    @Nullable
    public UserResourceConsent findCoveringConsent(ProxyContext context, Application application, @Nullable Alias alias) {
        UserResourceConsent consent = findCurrentConsent(context, application);
        return consent != null && coversCall(context, application, alias) ? consent : null;
    }

    /** The initiator's consent as stored for the application's current creation time, whether or not it covers a call. */
    @Nullable
    public UserResourceConsent findCurrentConsent(ProxyContext context, Application application) {
        UserResourceConsent consent = readForInitiator(context, application.getName());
        return consent != null && isCurrent(consent, application) ? consent : null;
    }

    private static boolean isCurrent(UserResourceConsent consent, Application application) {
        return Objects.equals(consent.getCreatedAt(), application.getCreatedAt());
    }

    /**
     * The star of an application that declared no list, or whose declared star was not covered, when the key was issued, as the issue would cover it now. Decided
     * when the key is used: the initiator's record holds {@code *}, is for the application's current creation time, the
     * application's current declaration allows it, and the initiator may call the application ({@link #coversCall})
     * through the alias {@code aliasName} names. Null otherwise, also when that alias no longer exists (deleted or
     * renamed since the key was issued through it); the application is not read without a {@code *} record.
     */
    @Nullable
    public InitiatorAccess findPendingStar(ProxyContext context, String applicationId, @Nullable String aliasName) {
        UserResourceConsent consent = readForInitiator(context, applicationId);
        if (consentedRights(consent, ResourceDependencyValidator.STAR).isEmpty()) {
            return null;
        }
        Application application = deploymentService.findApplication(context, applicationId);
        if (application == null || !isCurrent(consent, application)) {
            return null;
        }
        ResourceDependency declaredStar = ResourceDependencyValidator.firstStar(ResourceDependencyValidator.requestsOf(application));
        InitiatorAccess star = new ResourceCover(false, consent).coverStar(declaredStar);
        if (star == null) {
            return null;
        }
        return isCallable(context, application, aliasName) ? star : null;
    }

    /**
     * Whether the user's consent to the star of the application {@code applicationId}, given by an initiator who may call it
     * (through the alias {@code aliasName}), would give {@code needed} on a resource of {@code type}. False when the
     * application is gone or its declared star cannot give that.
     */
    public boolean wouldStarGive(ProxyContext context, String applicationId, @Nullable String aliasName,
                                 ResourceType type, Set<ResourceAccessType> needed) {
        Application application = deploymentService.findApplication(context, applicationId);
        if (application == null) {
            return false;
        }
        ResourceDependency declaredStar = ResourceDependencyValidator.firstStar(ResourceDependencyValidator.requestsOf(application));
        Set<ResourceAccessType> limit = ResourceDependencyValidator.starLimit(declaredStar);
        return ResourceDependencyValidator.starRightsOn(type, limit).containsAll(needed) && isCallable(context, application, aliasName);
    }

    /** The application {@code applicationId} names when the initiator may call it through the alias {@code aliasName}; null otherwise. */
    @Nullable
    public Application findCallableApplication(ProxyContext context, String applicationId, @Nullable String aliasName) {
        Application application = deploymentService.findApplication(context, applicationId);
        return application != null && isCallable(context, application, aliasName) ? application : null;
    }

    private boolean isCallable(ProxyContext context, Application application, @Nullable String aliasName) {
        Alias alias = null;
        if (aliasName != null) {
            alias = deploymentService.findAlias(context, aliasName);
            if (alias == null) {
                log.info("The alias {} the key was issued through no longer exists, so the star of {} gives nothing", aliasName, application.getName());
                return false;
            }
        }
        return coversCall(context, application, alias);
    }

    /**
     * Whether a consent covers a call of the application: only while the initiator may call it with their own rights,
     * through the alias the call came by when there is one.
     */
    public boolean coversCall(ProxyContext context, Application application, @Nullable Alias alias) {
        return deploymentService.mayInitiatorCall(context, application, alias);
    }

    @Nullable
    public UserResourceConsent read(String location, String applicationName) {
        ResourceDescriptor descriptor = findDescriptor(location, applicationName);
        return descriptor == null ? null : parse(descriptor, resourceService.getResource(descriptor));
    }

    /**
     * The initiator's record for the application; null for an initiator with no bucket of their own, who can hold none:
     * an API key, or a token without a user id or project.
     */
    @Nullable
    public UserResourceConsent readForInitiator(ProxyContext context, String applicationName) {
        if (context.getExtractedClaims() == null || context.getUserId() == null && context.getProject() == null) {
            return null;
        }
        return read(BucketBuilder.buildInitiatorBucket(context), applicationName);
    }

    /**
     * Sets the rights of each URL {@code entries} names, keeping the record's other URLs; a record of another creation
     * time of the application is replaced.
     */
    public void decide(String location, String applicationName, @Nullable Long createdAt, List<Consent.ResourceEntry> entries) {
        ResourceDescriptor descriptor = descriptor(location, applicationName);
        resourceService.computeResource(descriptor, stored -> {
            UserResourceConsent record = parse(descriptor, stored);
            if (record == null || !Objects.equals(record.getCreatedAt(), createdAt)) {
                record = new UserResourceConsent().setCreatedAt(createdAt);
            }
            Map<String, Set<ResourceAccessType>> rights = new LinkedHashMap<>();
            record.getEntries().forEach(entry -> rights.put(entry.getUrl(), entry.getAccess()));
            entries.forEach(entry -> rights.put(entry.getUrl(), EnumSet.copyOf(entry.getAccess())));
            record.setEntries(toEntries(rights));
            return ProxyUtil.convertToString(record);
        });
    }

    /**
     * Removes the record named {@code recordName}, URL-encoded as a path segment, or only its entry for {@code url};
     * returns the entries removed, empty when there were none.
     */
    public List<Consent.ResourceEntry> revoke(String location, String recordName, @Nullable String url) {
        ResourceDescriptor descriptor = findRecordByName(location, recordName);
        if (descriptor == null || descriptor.isFolder()) {
            return List.of();
        }
        List<Consent.ResourceEntry> removed = new ArrayList<>();
        resourceService.computeResource(descriptor, stored -> {
            UserResourceConsent record = parse(descriptor, stored);
            if (record == null) {
                return null;
            }
            if (url == null) {
                removed.addAll(record.getEntries());
                return null;
            }
            List<Consent.ResourceEntry> kept = new ArrayList<>();
            for (Consent.ResourceEntry entry : record.getEntries()) {
                (url.equals(entry.getUrl()) ? removed : kept).add(entry);
            }
            return kept.isEmpty() ? null : ProxyUtil.convertToString(record.setEntries(kept));
        });
        return removed;
    }

    /** Every record of the user, by the name {@code DELETE /v1/consent/{id}} takes. */
    public Map<String, UserResourceConsent> list(String location) {
        ResourceDescriptor folder = ResourceDescriptorFactory.fromDecoded(ResourceTypes.USER_RESOURCE_CONSENT, location, location, null);
        String prefix = folder.getUrl();
        Map<String, UserResourceConsent> records = new LinkedHashMap<>();
        for (Pair<ResourceItemMetadata, String> item : resourceService.listResources(folder, ignored -> {
        })) {
            UserResourceConsent record = parse(item.getKey().getDescriptor(), item.getValue());
            if (record != null) {
                records.put(AdminConsentService.applicationNameOf(item.getKey().getUrl().substring(prefix.length())), record);
            }
        }
        return records;
    }

    /** The record of the user at {@code location} for the application; null when the name builds no valid path (too long, say). */
    @Nullable
    public static ResourceDescriptor findDescriptor(String location, String applicationName) {
        try {
            return descriptor(location, applicationName);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** The rights {@code consent} holds for {@code url}; empty without a consent or an entry. */
    public static Set<ResourceAccessType> consentedRights(@Nullable UserResourceConsent consent, String url) {
        if (consent == null) {
            return Set.of();
        }
        for (Consent.ResourceEntry entry : consent.getEntries()) {
            if (url.equals(entry.getUrl())) {
                return entry.getAccess();
            }
        }
        return Set.of();
    }

    /**
     * The record as stored, without entries that name no URL or rights; null when absent or unreadable, so a damaged
     * record never fails a call and can still be revoked.
     */
    @Nullable
    private static UserResourceConsent parse(ResourceDescriptor descriptor, @Nullable String record) {
        UserResourceConsent consent;
        try {
            consent = ProxyUtil.convertToObject(record, UserResourceConsent.class);
        } catch (IllegalArgumentException e) {
            log.error("Unreadable resource consent record {}, treated as absent", descriptor.getUrl(), e);
            return null;
        }
        if (consent == null) {
            return null;
        }
        List<Consent.ResourceEntry> entries = consent.getEntries() == null ? List.of() : consent.getEntries().stream()
                .filter(entry -> entry != null && entry.getUrl() != null && entry.getAccess() != null && !entry.getAccess().isEmpty())
                .toList();
        return consent.setEntries(new ArrayList<>(entries));
    }

    /** The application {@code deploymentId} names, or an alias's target, reached with the caller's own rights. */
    private Application consentedApplication(ProxyContext context, String deploymentId) {
        Deployment deployment;
        try {
            deployment = deploymentService.findDeployment(context, deploymentId);
        } catch (IllegalArgumentException e) {
            throw new ResourceNotFoundException("Deployment is not an application: " + deploymentId);
        }
        Alias alias = deployment instanceof Alias found ? found : null;
        if (alias != null) {
            deployment = deploymentService.getAliasService().findTarget(context, alias);
        }
        if (!(deployment instanceof Application application)) {
            throw new ResourceNotFoundException("Deployment is not an application: " + deploymentId);
        }
        if (!deploymentService.mayInitiatorCall(context, application, alias)) {
            throw new PermissionDeniedException("Forbidden deployment: " + deploymentId);
        }
        return application;
    }

    /** The star needs no declaration; any other url must match one, and the rights stay within the declared. */
    private static void checkAgainstDeclaration(Consent.ResourceEntry entry, List<ResourceDependency> requests) {
        ResourceDependency declared = requests.stream()
                .filter(dependency -> entry.getUrl().equals(ResourceDependencyValidator.readTargetUrl(dependency)))
                .findFirst().orElse(null);
        if (declared == null) {
            if (ResourceDependencyValidator.STAR.equals(entry.getUrl())) {
                if (!ResourceDependencyValidator.STAR_RIGHTS.containsAll(entry.getAccess())) {
                    throw new HttpException(BAD_REQUEST, "Resource consent asks for more than the application declares: " + entry.getUrl());
                }
                return;
            }
            throw new HttpException(BAD_REQUEST, "Resource consent names an entry the application does not declare: " + entry.getUrl());
        }
        if (declared.getAccess() == null || !declared.getAccess().containsAll(entry.getAccess())) {
            throw new HttpException(BAD_REQUEST, "Resource consent asks for more than the application declares: " + entry.getUrl());
        }
    }

    private static ResourceDescriptor descriptor(String location, String applicationName) {
        return ResourceDescriptorFactory.fromEntityPath(ResourceTypes.USER_RESOURCE_CONSENT, location, location,
                AdminConsentService.recordPath(applicationName));
    }

    @Nullable
    private static ResourceDescriptor findRecordByName(String location, String recordName) {
        try {
            return ResourceDescriptorFactory.fromEntityPath(ResourceTypes.USER_RESOURCE_CONSENT, location, location, recordName);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static List<Consent.ResourceEntry> toEntries(Map<String, Set<ResourceAccessType>> rights) {
        List<Consent.ResourceEntry> entries = new ArrayList<>(rights.size());
        rights.forEach((url, access) -> {
            Consent.ResourceEntry entry = new Consent.ResourceEntry();
            entry.setUrl(url);
            entry.setAccess(access);
            entries.add(entry);
        });
        return entries;
    }
}
