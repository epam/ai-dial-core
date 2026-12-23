package com.epam.aidial.core.server.service.dependency;

import com.epam.aidial.core.server.config.ConfigState;
import com.epam.aidial.core.server.service.PublicationService;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The policy of an explicit admin: {@code public/}, {@code platform/} and the file configuration, all open to the admin gate that the
 * caller has passed, as they are for every other admin endpoint. The roles of a deployment are not checked. A user bucket is decided as for
 * any other caller, by the right to read from the caller's own bucket and what is shared with them, so admin standing does not widen it;
 * every other location (a review bucket, an app bucket) is unsupported. A folder in a user bucket is the exception: it is not asked for the right
 * to read, for the admin as for any caller.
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
        Set<ResourceDescriptor> allowed = roots.stream().filter(root -> !isInUserBucket(root) && isAdminRoot(root))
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

    /**
     * Says to an admin why {@link #selectAllowedRoots} refused a root: its place is the only reason left, and the place does not hold the type when it is
     * {@code public/} or {@code platform/} and the type is not kept there, or a user bucket and no user bucket holds the type (an Alias, a Model).
     */
    public static String describeRefusedRoot(int index, ResourceDescriptor root) {
        String location = root.getBucketLocation();
        boolean isEligibleLocation = ResourceDescriptor.PUBLIC_LOCATION.equals(location) || ResourceDescriptor.PLATFORM_LOCATION.equals(location);
        boolean isTypeKeptInNoUserBucket = UserAccessPolicy.isInUserBucket(root) && !UserAccessPolicy.isUserBucketType(DependencyTypePolicy.resolveType(root));
        return "resources[" + index + (isEligibleLocation || isTypeKeptInNoUserBucket ? "] is in a location that does not hold its type"
                : "] must be in public/, platform/ or a bucket you may read");
    }

    @Override
    public boolean isSupported(ResourceDescriptor target) {
        return !PublicationService.isReviewBucket(target) && userBuckets.isSupported(target);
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

    @Override
    public boolean isBodyReadable(ResourceDescriptor listed) {
        return true;
    }

    /** A user bucket, where the right to read decides; a review bucket is none, by the rule that grants the admin READ on it. */
    private static boolean isInUserBucket(ResourceDescriptor resource) {
        return UserAccessPolicy.isInUserBucket(resource) && !PublicationService.isReviewBucket(resource);
    }

    private static Set<ResourceDescriptor> selectInUserBuckets(Set<ResourceDescriptor> resources) {
        return resources.stream().filter(AdminAccessPolicy::isInUserBucket).collect(Collectors.toCollection(LinkedHashSet::new));
    }
}
