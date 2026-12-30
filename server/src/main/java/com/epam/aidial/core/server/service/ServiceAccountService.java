package com.epam.aidial.core.server.service;

import com.epam.aidial.core.config.ServiceAccount;
import com.epam.aidial.core.server.service.config.ConfigEntityCodec;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import com.epam.aidial.core.storage.util.EtagHeader;
import com.fasterxml.jackson.core.JsonProcessingException;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.tuple.Pair;

import javax.annotation.Nullable;

/**
 * Stores the records of service accounts in the {@code platform} bucket. Every method blocks on storage, and a write
 * needs the admin bucket locks held by the caller.
 */
@RequiredArgsConstructor
public class ServiceAccountService {

    private final ResourceService resourceService;

    /**
     * @throws HttpException {@code 400} when {@code id} is not of the form {@code sa-<UUID>}
     */
    public static ResourceDescriptor describe(String id) {
        if (!ServiceAccount.isId(id)) {
            throw new HttpException(HttpStatus.BAD_REQUEST, "A service account id must be sa-<UUID> with a lowercase UUID: " + id);
        }
        return ResourceDescriptorFactory.fromDecoded(ResourceTypes.SERVICE_ACCOUNT,
                ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION, id);
    }

    /**
     * @return the record and its etag, or null when none is stored
     * @throws IllegalStateException when the stored record is malformed or its id differs from {@code id}: the rebuild
     *                               skips such a record too
     */
    @Nullable
    public Pair<ResourceItemMetadata, ServiceAccount> get(String id, EtagHeader etag) {
        Pair<ResourceItemMetadata, String> stored = resourceService.getResourceWithMetadata(describe(id), etag);
        if (stored == null) {
            return null;
        }
        ServiceAccount account = read(stored.getValue());
        if (account.getId() != null && !account.getId().equals(id)) {
            throw new IllegalStateException("Stored service account " + id + " is malformed: its id differs from the path");
        }
        account.setId(id);
        return Pair.of(stored.getKey(), account);
    }

    /**
     * Stores a record under its generated id, which no record holds yet.
     */
    public ResourceItemMetadata create(ServiceAccount account, String author) {
        return resourceService.computeResource(describe(account.getId()), EtagHeader.NEW_ONLY, author,
                existing -> ConfigEntityCodec.serializeForBlob(account));
    }

    /**
     * Replaces the stored record of {@code id}, checking {@code etag} against it.
     *
     * @throws HttpException {@code 404} when no record is stored: a write never creates
     */
    public ResourceItemMetadata update(String id, ServiceAccount account, EtagHeader etag, String author) {
        return resourceService.computeResource(describe(id), etag, author, existing -> {
            if (existing == null) {
                throw new HttpException(HttpStatus.NOT_FOUND, "Service account not found: " + id);
            }
            account.setId(id);
            return ConfigEntityCodec.serializeForBlob(account);
        });
    }

    private static ServiceAccount read(String body) {
        try {
            return ConfigEntityCodec.treeToStrictEntity(ConfigEntityCodec.readBlobBody(body), ServiceAccount.class);
        } catch (JsonProcessingException | IllegalArgumentException e) {
            throw new IllegalStateException("Stored service account is malformed", e);
        }
    }
}
