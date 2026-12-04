package com.epam.aidial.core.server.service;

import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.server.data.consent.Consent;
import com.epam.aidial.core.server.data.consent.UserResourceConsent;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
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

/**
 * The users' consents to applications' resource entries: one record per user and application, under the user's bucket
 * location, named as the admin-consent record is ({@link AdminConsentService#recordPath}).
 */
@Slf4j
@RequiredArgsConstructor
public class UserResourceConsentService {

    private final ResourceService resourceService;

    @Nullable
    public UserResourceConsent read(String location, String applicationName) {
        ResourceDescriptor descriptor = findDescriptor(location, applicationName);
        return descriptor == null ? null : parse(descriptor, resourceService.getResource(descriptor));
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
     * Removes the record named {@code recordName}, encoded as any resource path, or only its entry for {@code url};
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

    /** One record per user and application; throws when the name builds no valid path (too long, say). */
    public static ResourceDescriptor descriptor(String location, String applicationName) {
        return ResourceDescriptorFactory.fromEntityPath(ResourceTypes.USER_RESOURCE_CONSENT, location, location,
                AdminConsentService.recordPath(applicationName));
    }

    /** Throws when the record of {@code applicationName} would build no valid path, before anything is written. */
    public static void requireRecordPath(String location, String applicationName) {
        descriptor(location, applicationName);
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
    public static UserResourceConsent parse(ResourceDescriptor descriptor, @Nullable String record) {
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

    @Nullable
    private static ResourceDescriptor findDescriptor(String location, String applicationName) {
        try {
            return descriptor(location, applicationName);
        } catch (IllegalArgumentException e) {
            return null;
        }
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
