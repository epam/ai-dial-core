package com.epam.aidial.core.server.service;

import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.Publication;
import com.epam.aidial.core.server.data.orgunit.OrgUnit;
import com.epam.aidial.core.server.data.orgunit.RoleAssignment;
import com.epam.aidial.core.server.security.EncryptionService;
import com.epam.aidial.core.server.util.BucketBuilder;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import com.fasterxml.jackson.core.type.TypeReference;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.tuple.Pair;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import javax.annotation.Nullable;

/**
 * What a unit's role holders may do with publication requests into it: {@code read publications/**} lists and reviews
 * them, {@code read} and {@code write publications/**} together approve and reject them. Nothing here concerns DIAL
 * admins: callers check them first. Everything fails closed: anything unreadable or outside every unit allows nothing.
 */
@RequiredArgsConstructor
public class OrgUnitApprovals {

    private static final String PUBLICATIONS = "publications";
    private static final TypeReference<Map<String, Publication>> PUBLICATIONS_TYPE = new TypeReference<>() {
    };

    private final OrgUnitService orgUnits;
    private final EncryptionService encryption;
    private final ResourceService resources;

    public boolean isEnabled() {
        return orgUnits.isEnabled();
    }

    /**
     * Approve or reject: the caller may read and write publications in every unit the request touches, their own
     * request included. Rules a request still carries, as one filed before its folder became a unit does, are never
     * stored inside a unit.
     */
    public boolean mayDecide(ProxyContext context, Publication publication) {
        if (!isEnabled() || !OrgUnitSubjects.isRoleHolder(context)) {
            return false;
        }
        return grantedInEveryUnit(context, publication, orgUnits.getUnitList().units(), OrgUnitSubjects::heldRoles,
                OrgUnitRoles.READ, OrgUnitRoles.WRITE);
    }

    /**
     * Read the request and its review copies: the caller may read publications in the unit of its target folder and
     * of every target.
     */
    public boolean mayReview(ProxyContext context, Publication publication) {
        return isEnabled() && OrgUnitSubjects.isRoleHolder(context)
                && grantedInEveryUnit(context, publication, orgUnits.getUnitList().units(), OrgUnitSubjects::heldRoles, OrgUnitRoles.READ);
    }

    /**
     * Reads each touched unit's policy once, whatever the number of actions.
     */
    private boolean grantedInEveryUnit(ProxyContext context, Publication publication, Map<String, OrgUnit> units, RolesOf rolesOf,
                                       String... actions) {
        Set<String> touched = unitsOf(units, publication);
        return touched != null && touched.stream().allMatch(key -> {
            Set<String> roles = rolesOf.apply(context, orgUnits.roleAssignmentsOf(key, units.get(key)));
            return Arrays.stream(actions).allMatch(action -> grants(context, roles, action));
        });
    }

    /**
     * Which pending requests, by target folder, belong in the caller's list, from one read of the tree and the
     * policies; null when the caller approves no unit.
     */
    @Nullable
    public Predicate<String> approvedTargetFolders(ProxyContext context) {
        if (!isEnabled() || !OrgUnitSubjects.isRoleHolder(context)) {
            return null;
        }

        Map<String, OrgUnit> units = orgUnits.getUnitList().units();
        Set<String> approved = new HashSet<>();
        orgUnits.roleAssignmentsOfAll(units).forEach((key, assignments) -> {
            if (grants(context, OrgUnitSubjects.heldRoles(context, assignments), OrgUnitRoles.READ)) {
                approved.add(key);
            }
        });
        return approved.isEmpty() ? null : targetFolder -> approved.contains(ownerOfFolder(units, targetFolder));
    }

    /**
     * Whether the folder lies in a unit, where roles decide who reads and read rules have no place.
     */
    public boolean isInsideUnit(@Nullable String targetFolder) {
        return isEnabled() && ownerOfFolder(orgUnits.getUnitList().units(), targetFolder) != null;
    }

    public boolean approvesAnyUnit(ProxyContext context) {
        return isEnabled() && OrgUnitSubjects.isRoleHolder(context) && approvesAnyUnit(context, orgUnits.getUnitList().units(), OrgUnitSubjects::heldRoles);
    }

    /**
     * Reads every unit's policy in one batch rather than one call per unit.
     */
    private boolean approvesAnyUnit(ProxyContext context, Map<String, OrgUnit> units, RolesOf rolesOf) {
        return orgUnits.roleAssignmentsOfAll(units).values().stream()
                .anyMatch(assignments -> grants(context, rolesOf.apply(context, assignments), OrgUnitRoles.READ));
    }

    /**
     * A file or folder in a requester's review bucket, {@code <requester location>publications/<id>/}, while the
     * request is pending and the caller may review it.
     */
    public boolean mayReadReviewCopy(ProxyContext context, ResourceDescriptor resource) {
        return OrgUnitSubjects.isRoleHolder(context) && initiatorMayReadReviewCopy(context, resource);
    }

    /**
     * As {@link #mayReadReviewCopy}, also for an application acting for its user.
     */
    public boolean initiatorMayReadReviewCopy(ProxyContext context, ResourceDescriptor resource) {
        if (!isEnabled() || !PublicationService.isReviewBucket(resource)) {
            return false;
        }

        Pair<String, String> request = PublicationService.decodeReviewBucket(resource.getBucketLocation());
        if (request == null) {
            return false;
        }

        Map<String, OrgUnit> units = orgUnits.getUnitList().units();
        if (!approvesAnyUnit(context, units, OrgUnitSubjects::rolesToReadWith)) {
            return false;
        }

        String requesterLocation = request.getLeft();
        String id = request.getRight();
        String requesterBucket = encryption.encrypt(requesterLocation);
        ResourceDescriptor requests = ResourceDescriptorFactory.fromDecoded(ResourceTypes.PUBLICATION,
                requesterBucket, requesterLocation, PUBLICATIONS);
        Map<String, Publication> publications = ProxyUtil.convertToObject(resources.getResource(requests), PUBLICATIONS_TYPE);
        Publication publication = publications == null ? null
                : publications.get(String.join(ResourceDescriptor.PATH_SEPARATOR, PUBLICATIONS, requesterBucket, id));
        return publication != null && publication.getStatus() == Publication.Status.PENDING
                && grantedInEveryUnit(context, publication, units, OrgUnitSubjects::rolesToReadWith, OrgUnitRoles.READ);
    }

    /**
     * The unit keys of the target folder and of every target; null when any of them lies under no unit or can't be read.
     */
    @Nullable
    private static Set<String> unitsOf(Map<String, OrgUnit> units, Publication publication) {
        Set<String> touched = new HashSet<>();
        touched.add(ownerOfFolder(units, publication.getTargetFolder()));
        for (Publication.Resource resource : publication.getResources()) {
            try {
                touched.add(OrgUnitService.ownerOf(units, ResourceDescriptorFactory.fromPublicUrl(resource.getTargetUrl())));
            } catch (RuntimeException e) {
                return null;
            }
        }
        return touched.contains(null) || touched.contains(OrgUnitService.SHARED_SPACE_KEY) ? null : touched;
    }

    @Nullable
    private static String ownerOfFolder(Map<String, OrgUnit> units, @Nullable String targetFolder) {
        if (targetFolder == null || !targetFolder.startsWith(ResourceDescriptor.PUBLIC_LOCATION)
                || targetFolder.equals(ResourceDescriptor.PUBLIC_LOCATION)) {
            return null;
        }

        try {
            ResourceDescriptor folder = ResourceDescriptorFactory.fromEncoded(ResourceTypes.FILE, ResourceDescriptor.PUBLIC_BUCKET,
                    ResourceDescriptor.PUBLIC_LOCATION, targetFolder.substring(ResourceDescriptor.PUBLIC_LOCATION.length()));
            String key = OrgUnitService.ownerOf(units, folder);
            return key.equals(OrgUnitService.SHARED_SPACE_KEY) ? null : key;
        } catch (RuntimeException e) {
            return null;
        }
    }

    public boolean isRequester(ProxyContext context, Publication publication) {
        String bucket = encryption.encrypt(BucketBuilder.buildInitiatorBucket(context));
        String url = publication.getUrl();
        return url == null || url.startsWith(PUBLICATIONS + ResourceDescriptor.PATH_SEPARATOR + bucket + ResourceDescriptor.PATH_SEPARATOR);
    }

    private static boolean grants(ProxyContext context, Set<String> roles, String action) {
        return OrgUnitRoles.of(context.getConfig()).allows(roles, action, OrgUnitRoles.PUBLICATIONS);
    }

    /**
     * The roles the caller acts with in a unit: {@link OrgUnitSubjects#heldRoles}, which an application never holds, or
     * {@link OrgUnitSubjects#rolesToReadWith} for reading on its user's behalf.
     */
    private interface RolesOf extends BiFunction<ProxyContext, List<RoleAssignment>, Set<String>> {
    }
}
