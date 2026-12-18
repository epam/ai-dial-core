package com.epam.aidial.core.server.service.dependency;

import com.epam.aidial.core.server.config.ConfigState;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * The policy of an explicit admin: {@code public/}, {@code platform/} and the file configuration, all open to the admin gate that the
 * caller has passed, as they are for every other admin endpoint. The roles of a deployment are not checked, and every other location (a
 * user bucket, a review bucket, an app bucket) is unsupported.
 */
public final class AdminAccessPolicy implements DependencyAccessPolicy {

    @Override
    public Set<ResourceDescriptor> selectAllowedRoots(Set<ResourceDescriptor> roots) {
        Set<ResourceDescriptor> allowed = new LinkedHashSet<>();
        for (ResourceDescriptor root : roots) {
            if (DependencyTypePolicy.isRoot(DependencyTypePolicy.resolveType(root)) && !FileConfigEntities.isFile(root) && isSupported(root)) {
                allowed.add(root);
            }
        }
        return allowed;
    }

    /** Says to an admin why {@link #selectAllowedRoots} refused a root: its place is the only reason left. */
    public static String describeRefusedRoot(int index, ResourceDescriptor root) {
        String location = root.getBucketLocation();
        boolean isEligibleLocation = ResourceDescriptor.PUBLIC_LOCATION.equals(location) || ResourceDescriptor.PLATFORM_LOCATION.equals(location);
        return "resources[" + index + (isEligibleLocation ? "] is in a location that does not hold its type" : "] must be in public/ or platform/");
    }

    @Override
    public boolean isSupported(ResourceDescriptor target) {
        return DependencyTypePolicy.isSupported(target);
    }

    @Override
    public Set<ResourceDescriptor> selectListable(Set<ResourceDescriptor> targets, ConfigState configuration) {
        return targets;
    }
}
