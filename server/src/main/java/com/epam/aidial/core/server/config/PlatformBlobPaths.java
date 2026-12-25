package com.epam.aidial.core.server.config;

import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.data.NodeType;
import com.epam.aidial.core.storage.data.ResourceFolderMetadata;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.google.common.base.Supplier;
import com.google.common.base.Suppliers;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import javax.annotation.Nullable;

/**
 * Where the platform blobs of the indexed types are, by key: the {@code $id} of a schema (its blob name is arbitrary) and the short name of
 * any other entity (the last path segment). A value is the blob paths relative to the folder of the type.
 *
 * <p>Immutable, published in one {@link ConfigState}. A rebuild seeds the paths it has read; a publication that changes some types leaves
 * them to be scanned lazily by the first reader, and a scan that fails is not kept. A scan holds only the {@link ResourceService} and the
 * type, never the state it was made for, or the states of all publications would stay reachable through each other.
 */
public final class PlatformBlobPaths {

    /** The types that paths are kept for. */
    private static final Set<ResourceTypes> INDEXED_TYPES = EnumSet.of(ResourceTypes.MODEL, ResourceTypes.APPLICATION,
            ResourceTypes.INTERCEPTOR, ResourceTypes.ROUTER, ResourceTypes.ALIAS, ResourceTypes.TOOL_SET, ResourceTypes.APP_TYPE_SCHEMA,
            ResourceTypes.CATALOG_SCHEMA);
    private static final Set<ResourceTypes> SCHEMA_TYPES = EnumSet.of(ResourceTypes.APP_TYPE_SCHEMA, ResourceTypes.CATALOG_SCHEMA);

    /** The blobs of one page that the scan lists; the bodies are read one by one, not with the page. */
    private static final int SCAN_PAGE_SIZE = 100;

    private final ResourceService resourceService;
    /** One entry for each indexed type; a value is resolved when it is called for the first time. */
    private final Map<ResourceTypes, Supplier<Map<String, List<String>>>> pathsByType;

    private PlatformBlobPaths(ResourceService resourceService, Map<ResourceTypes, Supplier<Map<String, List<String>>>> pathsByType) {
        this.resourceService = resourceService;
        this.pathsByType = pathsByType;
    }

    static boolean isIndexed(ResourceTypes type) {
        return INDEXED_TYPES.contains(type);
    }

    static boolean isSchema(ResourceTypes type) {
        return SCHEMA_TYPES.contains(type);
    }

    /** The key of a Model, an Application, an Interceptor, a Router, an Alias or a ToolSet: the last segment of its blob path. Every writer of the paths derives it here. */
    static String shortNameKey(String blobPath) {
        return blobPath.substring(blobPath.lastIndexOf(ResourceDescriptor.PATH_SEPARATOR) + 1);
    }

    /** Knows no blob of any type: the state before the first rebuild. */
    public static PlatformBlobPaths createEmpty(ResourceService resourceService) {
        return createSeeded(resourceService, Map.of());
    }

    /**
     * The blobs that a full rebuild has read.
     *
     * @param blobPathsByType the blob paths by key for each type; a type that is not there has no blob
     */
    static PlatformBlobPaths createSeeded(ResourceService resourceService, Map<ResourceTypes, Map<String, List<String>>> blobPathsByType) {
        Map<ResourceTypes, Supplier<Map<String, List<String>>>> pathsByType = new EnumMap<>(ResourceTypes.class);
        for (ResourceTypes type : INDEXED_TYPES) {
            Map<String, List<String>> blobPathsByKey = new HashMap<>();
            blobPathsByType.getOrDefault(type, Map.of()).forEach((key, blobPaths) -> blobPathsByKey.put(key, List.copyOf(blobPaths)));
            pathsByType.put(type, Suppliers.ofInstance(Map.copyOf(blobPathsByKey)));
        }
        return new PlatformBlobPaths(resourceService, pathsByType);
    }

    /**
     * What a publication that changed {@code changed} knows: the paths of the other types as they are, and the changed ones still to be
     * scanned. The state that this is called on is not held by the result.
     */
    PlatformBlobPaths deriveForPublication(Set<ResourceTypes> changed) {
        Map<ResourceTypes, Supplier<Map<String, List<String>>>> nextPathsByType = new EnumMap<>(ResourceTypes.class);
        for (ResourceTypes type : INDEXED_TYPES) {
            nextPathsByType.put(type, changed.contains(type) ? newLazyScan(resourceService, type) : pathsByType.get(type));
        }
        return new PlatformBlobPaths(resourceService, nextPathsByType);
    }

    /**
     * Blocks when the type has to be scanned: call it from a worker thread.
     *
     * @return the blob paths by schema {@code $id} for a schema type and by short name for any other; read-only
     * @throws IllegalArgumentException for a type that has no paths: an answer of "no blob" would let its names resolve to nothing silently
     */
    public Map<String, List<String>> listBlobPaths(ResourceTypes type) {
        Supplier<Map<String, List<String>>> paths = pathsByType.get(type);
        if (paths == null) {
            throw new IllegalArgumentException("Platform blob paths are not kept for the type " + type);
        }
        return paths.get();
    }

    /** The blob paths held under one key, empty when there are none. It blocks as {@link #listBlobPaths(ResourceTypes)} does. */
    public List<String> listBlobPaths(ResourceTypes type, String key) {
        return listBlobPaths(type).getOrDefault(key, List.of());
    }

    /** Static, so that what it holds is the storage and the type and never the state that it is made for. */
    private static Supplier<Map<String, List<String>>> newLazyScan(ResourceService resourceService, ResourceTypes type) {
        return Suppliers.memoize(() -> scan(resourceService, type));
    }

    private static Map<String, List<String>> scan(ResourceService resourceService, ResourceTypes type) {
        ResourceDescriptor folder = ResourceDescriptorFactory.fromDecoded(type, ResourceDescriptor.PLATFORM_BUCKET,
                ResourceDescriptor.PLATFORM_LOCATION, "");
        Map<String, List<String>> blobPathsByKey = new HashMap<>();
        String nextToken = null;
        do {
            ResourceFolderMetadata page = resourceService.getFolderMetadata(folder, nextToken, SCAN_PAGE_SIZE, true);
            if (page == null) {
                break;
            }
            List<ResourceItemMetadata> listed = page.getItems().stream()
                    .filter(node -> node.getNodeType() == NodeType.ITEM)
                    .map(node -> (ResourceItemMetadata) node)
                    .toList();
            for (ResourceItemMetadata item : selectExisting(resourceService, type, listed)) {
                indexBlob(resourceService, type, item, blobPathsByKey);
            }
            nextToken = page.getNextToken();
        } while (nextToken != null);
        blobPathsByKey.replaceAll((key, blobPaths) -> List.copyOf(blobPaths));
        return Map.copyOf(blobPathsByKey);
    }

    /**
     * The listing is of the blob storage, which can still hold a blob whose resource was deleted, while the rebuild never sees such a blob. A
     * schema is read for its {@code $id}, and a deleted one has no body to give it; any other type is asked, without reading the bodies.
     */
    private static List<ResourceItemMetadata> selectExisting(ResourceService resourceService, ResourceTypes type,
                                                             List<ResourceItemMetadata> listed) {
        if (isSchema(type)) {
            return listed;
        }
        Set<String> existing = resourceService.loadMetadata(listed).stream().map(PlatformBlobPaths::blobPathOf).collect(Collectors.toSet());
        return listed.stream().filter(item -> existing.contains(blobPathOf(item))).toList();
    }

    private static String blobPathOf(ResourceItemMetadata item) {
        return MergedConfigStore.relativePath(item.getParentPath(), item.getName());
    }

    /** For a schema it reads one body at a time and keeps its {@code $id}, so that the platform schemas are never all in memory together. */
    private static void indexBlob(ResourceService resourceService, ResourceTypes type, ResourceItemMetadata item,
                                  Map<String, List<String>> blobPathsByKey) {
        String blobPath = blobPathOf(item);
        String key = isSchema(type) ? readSchemaId(resourceService, type, blobPath) : shortNameKey(blobPath);
        if (key != null) {
            blobPathsByKey.computeIfAbsent(key, id -> new ArrayList<>()).add(blobPath);
        }
    }

    @Nullable
    private static String readSchemaId(ResourceService resourceService, ResourceTypes type, String blobPath) {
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
