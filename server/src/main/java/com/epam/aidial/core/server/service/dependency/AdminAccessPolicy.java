package com.epam.aidial.core.server.service.dependency;

import com.epam.aidial.core.server.config.ConfigState;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The policy of an explicit admin: {@code public/}, {@code platform/} and the file configuration, all open to the admin gate that the
 * caller has passed, as they are for every other admin endpoint. The roles of a deployment are not checked. A user bucket is decided as for
 * any other caller, by the right to read from the caller's own bucket and what is shared with them, so admin standing does not widen it;
 * every other location (a review bucket, an app bucket) is unsupported.
 */
public final class AdminAccessPolicy implements DependencyAccessPolicy {

    private final UserAccessPolicy userBuckets;

    /**
     * @param userBuckets the rule of any other caller, asked for the resources in a user bucket
     */
    public AdminAccessPolicy(UserAccessPolicy userBuckets) {
        this.userBuckets = userBuckets;
    }

    @Override
    public Set<ResourceDescriptor> selectAllowedRoots(Set<ResourceDescriptor> roots) {
        Set<ResourceDescriptor> allowed = roots.stream().filter(root -> !UserAccessPolicy.isInUserBucket(root) && isAdminRoot(root))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Set<ResourceDescriptor> inUserBuckets = selectInUserBuckets(roots);
        if (!inUserBuckets.isEmpty()) {
            allowed.addAll(userBuckets.selectAllowedRoots(inUserBuckets));
        }
        return allowed;
    }

    private boolean isAdminRoot(ResourceDescriptor root) {
        return !root.isFolder() && DependencyTypePolicy.isRoot(DependencyTypePolicy.resolveType(root)) && !FileConfigEntities.isFile(root)
                && isSupported(root);
    }

    @Override
    public boolean isSupported(ResourceDescriptor target) {
        return userBuckets.isSupported(target);
    }

    @Override
    public Set<ResourceDescriptor> selectListable(Set<ResourceDescriptor> targets, ConfigState configuration) {
        Set<ResourceDescriptor> inUserBuckets = selectInUserBuckets(targets);
        Set<ResourceDescriptor> listable = new LinkedHashSet<>(targets);
        if (!inUserBuckets.isEmpty()) {
            listable.removeAll(inUserBuckets);
            listable.addAll(userBuckets.selectListable(inUserBuckets, configuration));
        }
        return listable;
    }

    private static Set<ResourceDescriptor> selectInUserBuckets(Set<ResourceDescriptor> resources) {
        return resources.stream().filter(UserAccessPolicy::isInUserBucket).collect(Collectors.toCollection(LinkedHashSet::new));
    }
}
