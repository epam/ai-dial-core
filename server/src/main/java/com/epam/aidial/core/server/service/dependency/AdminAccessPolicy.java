package com.epam.aidial.core.server.service.dependency;

import com.epam.aidial.core.server.config.ConfigState;
import com.epam.aidial.core.server.service.PublicationService;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * The policy of an explicit admin: {@code public/}, {@code platform/} and the file configuration, all open to the admin gate that the
 * caller has passed, as they are for every other admin endpoint, and the roles of a deployment are not checked. A resource in a user bucket
 * is decided by the policy of the same caller as a non-admin, so admin standing does not widen what is listed there. A review bucket is not
 * handed to it, because the right to read that it asks gives an admin every review copy. Every other location is unsupported.
 */
public final class AdminAccessPolicy implements DependencyAccessPolicy {

    private final UserAccessPolicy userBuckets;

    /**
     * @param userBuckets the policy of the same caller as a non-admin; it decides every resource in a user bucket
     */
    public AdminAccessPolicy(UserAccessPolicy userBuckets) {
        this.userBuckets = userBuckets;
    }

    @Override
    public Set<ResourceDescriptor> selectAllowedRoots(Set<ResourceDescriptor> roots) {
        Set<ResourceDescriptor> allowed = new LinkedHashSet<>();
        Set<ResourceDescriptor> inUserBuckets = new LinkedHashSet<>();
        for (ResourceDescriptor root : roots) {
            if (isInUserBucket(root)) {
                inUserBuckets.add(root);
            } else if (DependencyTypePolicy.isRoot(DependencyTypePolicy.resolveType(root)) && !FileConfigEntities.isFile(root)
                    && DependencyTypePolicy.isSupported(root)) {
                allowed.add(root);
            }
        }
        if (!inUserBuckets.isEmpty()) {
            allowed.addAll(userBuckets.selectAllowedRoots(inUserBuckets));
        }
        return allowed;
    }

    @Override
    public boolean isSupported(ResourceDescriptor target) {
        return DependencyTypePolicy.isSupported(target) || isInUserBucket(target);
    }

    @Override
    public Set<ResourceDescriptor> selectListable(Set<ResourceDescriptor> targets, ConfigState configuration) {
        Set<ResourceDescriptor> allowed = new LinkedHashSet<>();
        Set<ResourceDescriptor> inUserBuckets = new LinkedHashSet<>();
        for (ResourceDescriptor target : targets) {
            (isInUserBucket(target) ? inUserBuckets : allowed).add(target);
        }
        if (!inUserBuckets.isEmpty()) {
            allowed.addAll(userBuckets.selectListable(inUserBuckets, configuration));
        }
        return allowed;
    }

    @Override
    public boolean isBodyReadable(ResourceDescriptor listed) {
        return true;
    }

    private static boolean isInUserBucket(ResourceDescriptor resource) {
        return UserAccessPolicy.isUserBucketResource(resource) && !PublicationService.isReviewBucket(resource);
    }
}
