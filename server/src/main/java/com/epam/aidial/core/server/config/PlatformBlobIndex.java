package com.epam.aidial.core.server.config;

import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.server.security.EntityBucketBinding;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.data.MetadataBase;
import com.epam.aidial.core.storage.data.NodeType;
import com.epam.aidial.core.storage.data.ResourceFolderMetadata;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.google.common.annotations.VisibleForTesting;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.util.concurrent.UncheckedExecutionException;
import lombok.SneakyThrows;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import javax.annotation.Nullable;

/**
 * Where the platform blobs of the indexed types are, by the key that an entity is known by: the {@code $id} that the body of a schema carries
 * (the blob name of a schema is arbitrary), and the short name of a Model, an Application, an Interceptor or a ToolSet (the last segment of the
 * path, because such an entity may lie in a folder). Each value is the blob paths, relative to the folder of the type.
 *
 * <p>An index belongs to the {@link Config} that the store published with it, compared by identity, and is dropped once nothing holds that
 * {@code Config}. A full rebuild of the store hands over the index that it has just seen ({@link #seed}), so the first reader after it
 * scans nothing. A publication that changes some types ({@link #carryForward}) passes on the indexes of the others and leaves the changed
 * ones to be scanned by the first reader, which lists the blobs of that type (and reads the bodies of schemas, one at a time, for their
 * {@code $id}). Readers of one {@code Config} wait for one of them to make the scan. A write that bypasses the store is seen with the next
 * rebuild, as the configuration is.
 */
public final class PlatformBlobIndex {

    /** The types that an index is kept for. */
    private static final Set<ResourceTypes> INDEXED_TYPES = EnumSet.of(ResourceTypes.MODEL, ResourceTypes.APPLICATION,
            ResourceTypes.INTERCEPTOR, ResourceTypes.TOOL_SET, ResourceTypes.APP_TYPE_SCHEMA, ResourceTypes.CATALOG_SCHEMA);
    private static final Set<ResourceTypes> SCHEMA_TYPES = EnumSet.of(ResourceTypes.APP_TYPE_SCHEMA, ResourceTypes.CATALOG_SCHEMA);

    /** The blobs of one page that the scan lists; the bodies are read one by one, not with the page. */
    private static final int SCAN_PAGE_SIZE = 100;

    private final ResourceService resourceService;
    /** A value holds no reference to its key, or the key would never be collected. */
    private final Map<ResourceTypes, Cache<Config, Map<String, List<String>>>> indexesByType = new ConcurrentHashMap<>();

    public PlatformBlobIndex(ResourceService resourceService) {
        this.resourceService = resourceService;
    }

    static boolean isIndexed(ResourceTypes type) {
        return INDEXED_TYPES.contains(type);
    }

    static boolean isSchema(ResourceTypes type) {
        return SCHEMA_TYPES.contains(type);
    }

    static Set<ResourceTypes> listIndexedTypes() {
        return INDEXED_TYPES;
    }

    /**
     * It blocks when the type has to be scanned: call it from a worker thread.
     *
     * @param type   a Model, an Application, an Interceptor, a ToolSet or a schema type
     * @param merged the configuration of the walk, which decides whether an earlier index is still the answer
     * @return the blob paths by schema {@code $id} for a schema type and by short name for any other; read-only
     */
    @SneakyThrows
    public Map<String, List<String>> listBlobPaths(ResourceTypes type, Config merged) {
        try {
            return indexesOf(type).get(merged, () -> scan(type));
        } catch (ExecutionException | UncheckedExecutionException e) {
            throw e.getCause();
        }
    }

    /** Keeps the index that a full rebuild has seen, for the {@code Config} that it publishes. */
    void seed(Config merged, ResourceTypes type, Map<String, List<String>> blobPathsByKey) {
        Map<String, List<String>> index = new HashMap<>();
        blobPathsByKey.forEach((key, blobPaths) -> index.put(key, List.copyOf(blobPaths)));
        indexesOf(type).put(merged, Map.copyOf(index));
    }

    /** Passes on to {@code next} the indexes of the types that a publication did not change. */
    void carryForward(Config previous, Config next, Set<ResourceTypes> changed) {
        for (ResourceTypes type : INDEXED_TYPES) {
            if (changed.contains(type)) {
                continue;
            }
            Map<String, List<String>> index = indexesOf(type).getIfPresent(previous);
            if (index != null) {
                indexesOf(type).put(next, index);
            }
        }
    }

    /** How many indexes are kept, after the ones whose {@code Config} nothing holds any more are dropped. */
    @VisibleForTesting
    long countKeptIndexes() {
        long count = 0;
        for (Cache<Config, Map<String, List<String>>> indexes : indexesByType.values()) {
            indexes.cleanUp();
            count += indexes.size();
        }
        return count;
    }

    private Cache<Config, Map<String, List<String>>> indexesOf(ResourceTypes type) {
        return indexesByType.computeIfAbsent(type, key -> CacheBuilder.newBuilder().weakKeys().build());
    }

    private Map<String, List<String>> scan(ResourceTypes type) {
        if (!EntityBucketBinding.isAllowed(type.urlSegment(), ResourceDescriptor.PLATFORM_BUCKET)) {
            return Map.of(); // entities of this type are never stored in the platform bucket, so there is nothing to scan
        }
        ResourceDescriptor folder = ResourceDescriptorFactory.fromDecoded(type, ResourceDescriptor.PLATFORM_BUCKET,
                ResourceDescriptor.PLATFORM_LOCATION, "");
        Map<String, List<String>> blobPathsByKey = new HashMap<>();
        String nextToken = null;
        do {
            ResourceFolderMetadata page = resourceService.getFolderMetadata(folder, nextToken, SCAN_PAGE_SIZE, true);
            if (page == null) {
                break;
            }
            for (MetadataBase node : page.getItems()) {
                if (node.getNodeType() == NodeType.ITEM) {
                    indexBlob(type, (ResourceItemMetadata) node, blobPathsByKey);
                }
            }
            nextToken = page.getNextToken();
        } while (nextToken != null);
        blobPathsByKey.replaceAll((key, blobPaths) -> List.copyOf(blobPaths));
        return Map.copyOf(blobPathsByKey);
    }

    /** For a schema it reads one body at a time and keeps its {@code $id}, so that the platform schemas are never all in memory together. */
    private void indexBlob(ResourceTypes type, ResourceItemMetadata item, Map<String, List<String>> blobPathsByKey) {
        String blobPath = item.getParentPath() == null ? item.getName()
                : item.getParentPath() + ResourceDescriptor.PATH_SEPARATOR + item.getName();
        String key = isSchema(type) ? readSchemaId(type, blobPath) : item.getName();
        if (key != null) {
            blobPathsByKey.computeIfAbsent(key, id -> new ArrayList<>()).add(blobPath);
        }
    }

    @Nullable
    private String readSchemaId(ResourceTypes type, String blobPath) {
        String body = resourceService.getResource(ResourceDescriptorFactory.fromDecoded(type, ResourceDescriptor.PLATFORM_BUCKET,
                ResourceDescriptor.PLATFORM_LOCATION, blobPath));
        if (body == null) {
            return null;
        }
        try {
            return MergedConfigStore.extractSchemaId(ProxyUtil.MAPPER.readTree(body));
        } catch (JsonProcessingException e) {
            return null;
        }
    }
}
