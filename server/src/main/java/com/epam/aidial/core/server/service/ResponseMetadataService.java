package com.epam.aidial.core.server.service;

import com.epam.aidial.core.server.data.ResponseMetadata;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.server.util.ResponseIdUtil;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.data.MetadataBase;
import com.epam.aidial.core.storage.data.NodeType;
import com.epam.aidial.core.storage.data.ResourceFolderMetadata;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import com.epam.aidial.core.storage.util.EtagHeader;
import io.vertx.core.Vertx;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import javax.annotation.Nullable;

@Slf4j
public class ResponseMetadataService {
    private static final int PAGE_SIZE = 1000;
    private static final long DEFAULT_CHECK_PERIOD = 24 * 60 * 60 * 1000;
    private static final long DEFAULT_TTL = 30L * 24 * 60 * 60 * 1000;
    private static final long MAX_START_OFFSET = 4 * 60 * 60 * 1000;

    private final Vertx vertx;
    private final ResourceService resourceService;

    public ResponseMetadataService(Vertx vertx, ResourceService resourceService) {
        this.vertx = vertx;
        this.resourceService = resourceService;
    }

    public void init(AsyncTaskExecutor taskExecutor) {
        long offset = ThreadLocalRandom.current().nextLong(MAX_START_OFFSET + 1);
        vertx.setPeriodic(offset, DEFAULT_CHECK_PERIOD, ignored -> taskExecutor.submit(this::cleanExpiredMetadata));
    }

    /**
     * Writes the record of a response id. It never replaces a record: an id that already has one fails.
     */
    public void saveMetadata(String dialId, ResponseMetadata metadata) {
        resourceService.putResource(ResponseIdUtil.getResponseMetadataDescriptor(dialId), ProxyUtil.convertToString(metadata), EtagHeader.NEW_ONLY);
    }

    /**
     * Writes the record of an id that an interceptor handed out, unless the id already has one: an interceptor that
     * relays the id of the hop behind it hands out an id whose record that hop has written.
     *
     * @return whether the id's record, written now or before, names the same owner and deployment
     */
    public boolean claimMetadata(String dialId, ResponseMetadata metadata) {
        try {
            saveMetadata(dialId, metadata);
            return true;
        } catch (HttpException e) {
            if (e.getStatus() != HttpStatus.PRECONDITION_FAILED) {
                throw e;
            }
        }
        ResponseMetadata existing = getMetadata(dialId);
        return existing != null
                && Objects.equals(existing.getInitiatorBucket(), metadata.getInitiatorBucket())
                && Objects.equals(existing.getDeploymentName(), metadata.getDeploymentName());
    }

    /**
     * @return the record, or null when the id cannot name a record (see {@link ResponseIdUtil#isStorableId}) or has none
     */
    @Nullable
    public ResponseMetadata getMetadata(String dialId) {
        if (!ResponseIdUtil.isStorableId(dialId)) {
            return null;
        }
        String json = resourceService.getResource(ResponseIdUtil.getResponseMetadataDescriptor(dialId));
        return ProxyUtil.convertToObject(json, ResponseMetadata.class);
    }

    public void deleteMetadata(String dialId) {
        resourceService.deleteResource(ResponseIdUtil.getResponseMetadataDescriptor(dialId), EtagHeader.ANY);
    }

    private Void cleanExpiredMetadata() {
        log.debug("Housekeeping: scanning for expired response metadata");
        try {
            ResourceDescriptor root = ResourceDescriptorFactory.fromDecoded(
                    ResourceTypes.RESPONSE_METADATA, ResponseIdUtil.RESPONSE_METADATA_BUCKET,
                    ResponseIdUtil.RESPONSE_METADATA_BUCKET_LOCATION, null);
            long now = System.currentTimeMillis();
            String token = null;
            do {
                ResourceFolderMetadata folder = resourceService.getFolderMetadata(root, token, PAGE_SIZE, true);
                if (folder == null) {
                    break;
                }
                List<? extends MetadataBase> items = folder.getItems();
                if (items != null) {
                    for (MetadataBase item : items) {
                        if (item.getNodeType() == NodeType.ITEM && item instanceof ResourceItemMetadata itemMeta) {
                            Long createdAt = itemMeta.getCreatedAt();
                            if (createdAt == null) {
                                // S3 provides Last-Modified header only
                                createdAt = itemMeta.getUpdatedAt();
                            }
                            if (createdAt != null && createdAt + DEFAULT_TTL < now) {
                                deleteExpiredItem(itemMeta.getDescriptor());
                            }
                        }
                    }
                }
                token = folder.getNextToken();
            } while (token != null);
        } catch (Throwable e) {
            log.warn("Housekeeping: failed to clean expired response metadata", e);
        }
        return null;
    }

    private void deleteExpiredItem(ResourceDescriptor descriptor) {
        try {
            resourceService.deleteResource(descriptor, EtagHeader.ANY);
            log.debug("Housekeeping: deleted expired response metadata {}", descriptor);
        } catch (Throwable e) {
            log.warn("Housekeeping: failed to delete expired response metadata {}", descriptor, e);
        }
    }
}
