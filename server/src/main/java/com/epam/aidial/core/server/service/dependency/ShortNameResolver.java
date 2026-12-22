package com.epam.aidial.core.server.service.dependency;

import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.server.config.ConfigState;
import com.epam.aidial.core.server.config.InvalidEntityRecord;
import com.epam.aidial.core.server.config.MergedConfigStore;
import com.epam.aidial.core.server.config.PlatformBlobPaths;
import com.epam.aidial.core.server.service.dependency.ShortNameResolution.Origin;
import com.epam.aidial.core.server.service.dependency.ShortNameResolution.Outcome;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.Nullable;

/**
 * Resolves a short name to the effective entity and says where it came from, from read-only signals: the merged configuration, the file
 * configuration, the platform blob and the skipped entities. It reads one snapshot that the caller passes in, so one instance serves a
 * whole walk.
 */
final class ShortNameResolver {

    private static final List<ResourceTypes> DEPLOYMENT_TYPES = DependencyTypePolicy.listExaminedTypes();
    private static final List<ResourceTypes> INTERCEPTOR_TYPES = List.of(ResourceTypes.INTERCEPTOR);

    private final Config merged;
    private final Map<ResourceTypes, Map<String, InvalidEntityRecord>> invalidEntities;
    @Nullable
    private final Config fileConfig;
    private final PlatformBlobPaths platformBlobPaths;

    ShortNameResolver(ConfigState snapshot) {
        this.merged = snapshot.config();
        this.invalidEntities = snapshot.invalidEntities();
        this.fileConfig = snapshot.fileConfig();
        this.platformBlobPaths = snapshot.platformBlobPaths();
    }

    /**
     * Looks the name up among every type that the walk examines.
     */
    ShortNameResolution resolve(String name) {
        return resolveAmong(DEPLOYMENT_TYPES, name);
    }

    /**
     * Looks the name up among the entities of one type: the type that a URL names, as in the link of a Router, decides, and another type that
     * holds the same name is not looked at.
     */
    ShortNameResolution resolve(ResourceTypes type, String name) {
        return resolveAmong(List.of(type), name);
    }

    /**
     * Looks the name up among the interceptors only.
     */
    ShortNameResolution resolveInterceptor(String name) {
        return resolveAmong(INTERCEPTOR_TYPES, name);
    }

    private ShortNameResolution resolveAmong(List<ResourceTypes> candidates, String name) {
        List<ResourceTypes> holders = candidates.stream().filter(type -> DependencyTypePolicy.findDeployment(merged, type, name) != null).toList();
        Set<ResourceTypes> skipped = findSkipped(candidates, name);

        if (holders.size() > 1) {
            return new ShortNameResolution(Outcome.ORIGIN_UNKNOWN, null, name, null, null);
        }
        if (holders.isEmpty()) {
            return resolveAbsent(candidates, name, skipped);
        }
        return resolveHeld(holders.get(0), name, skipped);
    }

    /**
     * A valid platform blob wins over a file entity of the same type and name, whichever entity the merged map holds, and it needs no file
     * configuration to say so; the file configuration's entity is the origin only when no valid blob exists and the merged map holds an equal
     * one. Anything else leaves the origin unknown. The result carries the path of the blob, because an entity may lie in a folder; blobs of
     * one name in two folders do not say which of them the merged map holds, so none is chosen.
     */
    private ShortNameResolution resolveHeld(ResourceTypes type, String name, Set<ResourceTypes> skipped) {
        List<String> blobPaths = platformBlobPaths.listBlobPaths(type, name);
        if (!blobPaths.isEmpty() && !skipped.contains(type)) {
            if (blobPaths.size() > 1) {
                return new ShortNameResolution(Outcome.ORIGIN_UNKNOWN, type, name, null, null);
            }
            return new ShortNameResolution(Outcome.FOUND, type, name, Origin.PLATFORM, blobPaths.get(0));
        }
        if (fileConfig == null) {
            return new ShortNameResolution(Outcome.ORIGIN_UNKNOWN, type, name, null, null);
        }
        Deployment fileEntity = DependencyTypePolicy.findDeployment(fileConfig, type, name);
        boolean isFileEntity = fileEntity != null && fileEntity.equals(DependencyTypePolicy.findDeployment(merged, type, name));
        if (isFileEntity) {
            return new ShortNameResolution(Outcome.FOUND, type, name, Origin.FILE, null);
        }
        return new ShortNameResolution(Outcome.ORIGIN_UNKNOWN, type, name, null, null);
    }

    private ShortNameResolution resolveAbsent(List<ResourceTypes> candidates, String name, Set<ResourceTypes> skipped) {
        if (!skipped.isEmpty()) {
            return new ShortNameResolution(Outcome.SKIPPED, null, name, null, null);
        }
        boolean hasBlob = candidates.stream().anyMatch(type -> hasPlatformBlob(type, name));
        return new ShortNameResolution(hasBlob ? Outcome.ORIGIN_UNKNOWN : Outcome.NOT_FOUND, null, name, null, null);
    }

    /** A type is skipped by a name when the skipped record is of the blob at the top of the folder of the type or of one of the blobs that lie under that name. */
    private Set<ResourceTypes> findSkipped(List<ResourceTypes> candidates, String name) {
        Set<ResourceTypes> skipped = EnumSet.noneOf(ResourceTypes.class);
        for (ResourceTypes type : candidates) {
            Map<String, InvalidEntityRecord> invalidOfType = invalidEntities.getOrDefault(type, Map.of());
            if (invalidOfType.containsKey(buildPlatformCanonicalId(type, name))
                    || platformBlobPaths.listBlobPaths(type, name).stream().anyMatch(path -> invalidOfType.containsKey(buildPlatformCanonicalId(type, path)))) {
                skipped.add(type);
            }
        }
        return skipped;
    }

    private boolean hasPlatformBlob(ResourceTypes type, String name) {
        return !platformBlobPaths.listBlobPaths(type, name).isEmpty();
    }

    private static String buildPlatformCanonicalId(ResourceTypes type, String name) {
        return MergedConfigStore.canonicalId(type, ResourceDescriptor.PLATFORM_BUCKET, name);
    }
}
