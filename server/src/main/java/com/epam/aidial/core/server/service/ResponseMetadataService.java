package com.epam.aidial.core.server.service;

import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.ResponseMetadata;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.server.util.ResponseIdUtil;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.data.MetadataBase;
import com.epam.aidial.core.storage.data.NodeType;
import com.epam.aidial.core.storage.data.ResourceFolderMetadata;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import com.epam.aidial.core.storage.util.EtagHeader;
import io.vertx.core.Vertx;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import javax.annotation.Nullable;

@Slf4j
public class ResponseMetadataService {
    private static final int PAGE_SIZE = 1000;
    private static final long DEFAULT_CHECK_PERIOD = 24 * 60 * 60 * 1000;
    private static final long DEFAULT_TTL = 30L * 24 * 60 * 60 * 1000;
    private static final long MAX_START_OFFSET = 4 * 60 * 60 * 1000;

    private final Vertx vertx;
    private final Supplier<String> generator;
    private final ResourceService resourceService;

    public ResponseMetadataService(Vertx vertx, Supplier<String> generator, ResourceService resourceService) {
        this.vertx = vertx;
        this.generator = generator;
        this.resourceService = resourceService;
    }

    public void init(AsyncTaskExecutor taskExecutor) {
        long offset = ThreadLocalRandom.current().nextLong(MAX_START_OFFSET + 1);
        vertx.setPeriodic(offset, DEFAULT_CHECK_PERIOD, ignored -> taskExecutor.submit(this::cleanExpiredMetadata));
    }

    public String saveMetadata(ProxyContext context, ResponseMetadata metadata) {
        String dialId = ResponseIdUtil.createResponseId(context.getDeployment().getName(), generator.get());
        ResourceDescriptor descriptor = ResponseIdUtil.getResponseMetadataDescriptor(dialId);
        resourceService.putResource(descriptor, ProxyUtil.convertToString(metadata), EtagHeader.NEW_ONLY);
        return dialId;
    }

    @Nullable
    public ResponseMetadata getMetadata(String dialId) {
        ResourceDescriptor descriptor = ResponseIdUtil.getResponseMetadataDescriptor(dialId);
        String json = resourceService.getResource(descriptor);
        if (json == null) {
            json = resourceService.getResource(ResponseIdUtil.getResponseMappingDescriptor(dialId));
        }
        return ProxyUtil.convertToObject(json, ResponseMetadata.class);
    }

    public void deleteMetadata(String dialId) {
        resourceService.deleteResource(ResponseIdUtil.getResponseMetadataDescriptor(dialId), EtagHeader.ANY);
        resourceService.deleteResource(ResponseIdUtil.getResponseMappingDescriptor(dialId), EtagHeader.ANY);
    }

    private Void cleanExpiredMetadata() {
        log.debug("Housekeeping: scanning for expired response metadata");
        for (ResourceTypes type : List.of(ResourceTypes.RESPONSE_METADATA, ResourceTypes.RESPONSE_MAPPING)) {
            try {
                ResourceDescriptor root = ResourceDescriptorFactory.fromDecoded(type, type.group(), type.group() + "/", null);
                cleanDeploymentSubfolders(root);
            } catch (Throwable e) {
                log.warn("Housekeeping: failed to clean expired response metadata in {}", type.group(), e);
            }
        }
        return null;
    }

    private void cleanDeploymentSubfolders(ResourceDescriptor root) {
        String token = null;
        do {
            ResourceFolderMetadata folder = resourceService.getFolderMetadata(root, token, PAGE_SIZE, false);
            if (folder == null) {
                break;
            }
            List<? extends MetadataBase> items = folder.getItems();
            if (items != null) {
                for (MetadataBase item : items) {
                    if (item.getNodeType() == NodeType.FOLDER) {
                        cleanItemsInDeploymentFolder(root, item.getName());
                    }
                }
            }
            token = folder.getNextToken();
        } while (token != null);
    }

    private void cleanItemsInDeploymentFolder(ResourceDescriptor root, String deploymentName) {
        ResourceDescriptor subfolder = ResourceDescriptorFactory.fromDecoded(
                root.getType(), root.getBucketName(), root.getBucketLocation(), deploymentName + "/");

        long now = System.currentTimeMillis();
        String token = null;
        do {
            ResourceFolderMetadata folder = resourceService.getFolderMetadata(subfolder, token, PAGE_SIZE, false);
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
                            deleteExpiredItem(subfolder, item.getName());
                        }
                    }
                }
            }
            token = folder.getNextToken();
        } while (token != null);
    }

    private void deleteExpiredItem(ResourceDescriptor subfolder, String uuid) {
        try {
            ResourceDescriptor descriptor = ResourceDescriptorFactory.fromDecoded(
                    subfolder.getType(), subfolder.getBucketName(), subfolder.getBucketLocation(), subfolder.getName() + "/" + uuid);
            resourceService.deleteResource(descriptor, EtagHeader.ANY);
            log.debug("Housekeeping: deleted expired response metadata {}{}", subfolder, uuid);
        } catch (Throwable e) {
            log.warn("Housekeeping: failed to delete expired response metadata {}{}", subfolder, uuid, e);
        }
    }
}
