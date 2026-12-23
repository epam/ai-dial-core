package com.epam.aidial.core.server.service.dependency;

import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.server.config.ConfigState;
import com.epam.aidial.core.server.service.PublicationService;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import javax.annotation.Nullable;

/**
 * The policy of a caller who is not an explicit admin. Stored resources (public, own and shared buckets) are listed by the right to read on the
 * caller's own standing; a Model, an Application, a Router, an Alias or a ToolSet of the configuration is listed by its roles; an Interceptor and a schema of
 * the configuration are listed. A global-reader or administrator standing and the grants of a calling key do not widen the list: the right to
 * read is the caller's own, as {@code AccessService.lookupInitiatorPermissions} answers it, so a caller with such a standing is served here too.
 * {@link AdminAccessPolicy} asks this policy for the resources in a user bucket, so an explicit admin is served here for them as well.
 */
public final class UserAccessPolicy implements DependencyAccessPolicy {

    private static final String USER_BUCKET_PREFIX = "Users/";
    private static final String API_KEY_BUCKET_PREFIX = "Keys/";
    /** The types that a user bucket holds and that the walk follows: the others are configuration entities. */
    private static final Set<ResourceTypes> USER_BUCKET_TYPES = Set.of(ResourceTypes.APPLICATION, ResourceTypes.TOOL_SET, ResourceTypes.FILE,
            ResourceTypes.PROMPT, ResourceTypes.SKILL);
    /** The types that have roles of their own: a short name or a platform URL resolves to them whatever the roles are. */
    private static final Set<ResourceTypes> ROLE_CHECKED_TYPES = Set.of(ResourceTypes.MODEL, ResourceTypes.APPLICATION, ResourceTypes.ROUTER,
            ResourceTypes.ALIAS, ResourceTypes.TOOL_SET);

    private final Function<Set<ResourceDescriptor>, Map<ResourceDescriptor, Set<ResourceAccessType>>> initiatorPermissions;
    private final List<String> userRoles;

    public UserAccessPolicy(Function<Set<ResourceDescriptor>, Map<ResourceDescriptor, Set<ResourceAccessType>>> initiatorPermissions,
                            @Nullable List<String> userRoles) {
        this.initiatorPermissions = initiatorPermissions;
        this.userRoles = userRoles == null ? List.of() : userRoles;
    }

    @Override
    public Set<ResourceDescriptor> selectAllowedRoots(Set<ResourceDescriptor> roots) {
        Set<ResourceDescriptor> candidates = new LinkedHashSet<>();
        for (ResourceDescriptor root : roots) {
            if (isRootCandidate(root)) {
                candidates.add(root);
            }
        }
        return candidates.isEmpty() ? Set.of() : selectReadable(candidates);
    }

    private boolean isRootCandidate(ResourceDescriptor root) {
        ResourceTypes type = DependencyTypePolicy.resolveType(root);
        return !root.isFolder() && DependencyTypePolicy.isRoot(type) && isInStoredBucket(root) && isSupported(root);
    }

    @Override
    public boolean isSupported(ResourceDescriptor target) {
        return DependencyTypePolicy.isSupported(target) || isUserBucketResource(target);
    }

    @Override
    public Set<ResourceDescriptor> selectListable(Set<ResourceDescriptor> targets, ConfigState configuration) {
        Set<ResourceDescriptor> byRight = new LinkedHashSet<>();
        Set<ResourceDescriptor> byConfiguration = new LinkedHashSet<>();
        for (ResourceDescriptor target : targets) {
            (isConfiguration(target) ? byConfiguration : byRight).add(target);
        }
        Set<ResourceDescriptor> allowed = new LinkedHashSet<>();
        if (!byRight.isEmpty()) {
            allowed.addAll(selectReadable(byRight));
        }
        for (ResourceDescriptor target : byConfiguration) {
            if (isAdmittedConfigurationEntity(target, configuration)) {
                allowed.add(target);
            }
        }
        return allowed;
    }

    @Override
    public boolean isBodyReadable(ResourceDescriptor listed) {
        return !isConfiguration(listed);
    }

    /** A resource in {@code public/} or in a user bucket: the right to read decides. */
    private static boolean isInStoredBucket(ResourceDescriptor target) {
        String location = target.getBucketLocation();
        return !FileConfigEntities.isFile(target) && (ResourceDescriptor.PUBLIC_LOCATION.equals(location) || isInUserBucket(target));
    }

    /** An entity of the file configuration or of {@code platform/}: the roles decide, where it has any. */
    private static boolean isConfiguration(ResourceDescriptor target) {
        return FileConfigEntities.isFile(target) || ResourceDescriptor.PLATFORM_LOCATION.equals(target.getBucketLocation());
    }

    /** Whether the resource lies in a user bucket or in the bucket of a project key, where the right to read decides. */
    static boolean isInUserBucket(ResourceDescriptor target) {
        String location = target.getBucketLocation();
        return location.startsWith(USER_BUCKET_PREFIX) || location.startsWith(API_KEY_BUCKET_PREFIX);
    }

    /** Whether a user bucket holds resources of this type: a Model, an Interceptor, a Router and an Alias are configuration entities and are in none. */
    static boolean isUserBucketType(ResourceTypes type) {
        return USER_BUCKET_TYPES.contains(type);
    }

    /**
     * A file, a prompt, a skill or an Application in a user bucket or in the bucket of a project key, or a folder of them; the root folder of a
     * bucket is none of these, as it has no name, and neither is a folder in a review bucket, as no right to read is asked for a folder.
     */
    private static boolean isUserBucketResource(ResourceDescriptor target) {
        return isInUserBucket(target) && !target.isRootFolder() && isUserBucketType(DependencyTypePolicy.resolveType(target))
                && !(target.isFolder() && PublicationService.isReviewBucket(target));
    }

    private Set<ResourceDescriptor> selectReadable(Set<ResourceDescriptor> resources) {
        Map<ResourceDescriptor, Set<ResourceAccessType>> permissions = initiatorPermissions.apply(resources);
        Set<ResourceDescriptor> readable = new HashSet<>();
        for (ResourceDescriptor resource : resources) {
            if (permissions.getOrDefault(resource, Set.of()).contains(ResourceAccessType.READ)) {
                readable.add(resource);
            }
        }
        return readable;
    }

    /**
     * A Model, an Application, a Router, an Alias or a ToolSet of the configuration needs a role that admits the caller; an Interceptor and a schema are listed. The
     * roles are those of the entity that the merged configuration holds under the short name, so a platform blob whose short name more than one
     * blob holds is not admitted: which of them that entity is, is not established, and the roles of another blob must not admit this one.
     */
    private boolean isAdmittedConfigurationEntity(ResourceDescriptor target, ConfigState configuration) {
        ResourceTypes type = DependencyTypePolicy.resolveType(target);
        if (!ROLE_CHECKED_TYPES.contains(type)) {
            return true;
        }
        if (FileConfigEntities.isFile(target)) {
            Deployment fileEntity = FileConfigEntities.findDeployment(configuration.fileConfig(), target);
            return fileEntity != null && fileEntity.hasAccess(userRoles);
        }
        if (configuration.platformBlobPaths().listBlobPaths(type, target.getName()).size() > 1) {
            return false;
        }
        Deployment deployment = DependencyTypePolicy.findDeployment(configuration.config(), type, target.getName());
        return deployment != null && deployment.hasAccess(userRoles);
    }
}
