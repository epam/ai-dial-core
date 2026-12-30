package com.epam.aidial.core.server.security;

import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.config.Rule;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.AutoSharedData;
import com.epam.aidial.core.server.data.FileTarget;
import com.epam.aidial.core.server.data.InitiatorAccess;
import com.epam.aidial.core.server.data.consent.UserResourceConsent;
import com.epam.aidial.core.server.data.permission.PerRequestSharedData;
import com.epam.aidial.core.server.log.ResourceDependencyAuditLog;
import com.epam.aidial.core.server.service.AdminConsentService;
import com.epam.aidial.core.server.service.ApplicationSchemaService;
import com.epam.aidial.core.server.service.ApplicationService;
import com.epam.aidial.core.server.service.OrgUnitApprovals;
import com.epam.aidial.core.server.service.OrgUnitGrants;
import com.epam.aidial.core.server.service.PublicationService;
import com.epam.aidial.core.server.service.ResourceDependencyValidator;
import com.epam.aidial.core.server.service.RuleService;
import com.epam.aidial.core.server.service.ShareService;
import com.epam.aidial.core.server.service.UserResourceConsentService;
import com.epam.aidial.core.server.util.BucketBuilder;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.data.MetadataBase;
import com.epam.aidial.core.storage.data.ResourceFolderMetadata;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceType;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.resource.ResourceUtil;
import com.google.common.annotations.VisibleForTesting;
import com.google.common.collect.Sets;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.annotation.Nullable;

@Slf4j
public class AccessService {

    private final EncryptionService encryptionService;
    private final ShareService shareService;
    private final RuleService ruleService;
    private final OrgUnitApprovals orgUnitApprovals;
    private final OrgUnitGrants orgUnitGrants;
    private final List<Rule> adminRules;
    private final List<Rule> globalReaderRules;
    private final boolean adminRulesConfigured;
    private final boolean globalReaderRulesConfigured;

    private final List<String> createCodeAppRoles;

    private final ApplicationSchemaService applicationSchemaService;

    private static final Set<ResourceType> DEPLOYMENT_TYPES = Set.of(ResourceTypes.APPLICATION, ResourceTypes.TOOL_SET);

    private final PermissionRule starRule = this::getStarAccess;

    private final List<PermissionRule> permissionRulesBesidesUnitRoles = List.of(
            AccessService::getOwnResourcesAccess,
            this::getAdminAccess,
            this::getServiceAccountAdminAccess,
            this::getGlobalReaderAccess,
            (resources, context) -> getAutoSharedAccess(resources, context.getApiKeyData()),
            (resources, context) -> getPerRequestPermissions(resources, context.getApiKeyData()),
            AccessService::getAppResourceAccess,
            this::getReviewAccess,
            this::getPublicAccess,
            this::getSharedAccess,
            AccessService::getAppSelfAccess,
            this::getOwnResourcesAccessForChainedSchemaRichApplication,
            // last: it looks the initiator's reach up again
            starRule);

    /**
     * Reach of the request initiator at any call-chain depth: own bucket, admin rights as read, shared, review copies,
     * public, roles in org units with writes. Rules that read the calling per-request key's grants are excluded, so a
     * calling app cannot launder them; global-reader rights do not count.
     */
    private final List<PermissionRule> initiatorPermissionRules = List.of(
            AccessService::getInitiatorResourcesAccess,
            this::getInitiatorAdminAccess,
            this::getSharedAccess,
            this::getInitiatorReviewAccess,
            this::getPublicAccess,
            this::getInitiatorUnitRoleAccess);
    // last, so a check the rules or anything else already satisfies never reads the unit tree
    private final List<PermissionRule> permissionRules = Stream.concat(permissionRulesBesidesUnitRoles.stream(),
            Stream.<PermissionRule>of(this::getUnitRoleAccess)).toList();

    public AccessService(EncryptionService encryptionService,
                         ShareService shareService,
                         RuleService ruleService,
                         OrgUnitApprovals orgUnitApprovals,
                         OrgUnitGrants orgUnitGrants,
                         ApplicationSchemaService applicationSchemaService,
                         JsonObject settings) {
        this.encryptionService = encryptionService;
        this.shareService = shareService;
        this.ruleService = ruleService;
        this.orgUnitApprovals = orgUnitApprovals;
        this.orgUnitGrants = orgUnitGrants;
        this.applicationSchemaService = applicationSchemaService;
        this.adminRules = adminRules(settings);
        this.globalReaderRules = globalReaderRules(settings);
        this.adminRulesConfigured = !this.adminRules.isEmpty();
        this.globalReaderRulesConfigured = !this.globalReaderRules.isEmpty();
        this.createCodeAppRoles = getCreateCodeAppRoles(settings);
    }

    private List<String> getCreateCodeAppRoles(JsonObject settings) {
        JsonArray roles = settings.getJsonArray("createCodeAppRoles");
        if (roles == null) {
            return null;
        }
        List<String> result = new ArrayList<>();
        for (int i = 0; i < roles.size(); i++) {
            result.add(roles.getString(i));
        }
        return result;
    }

    public boolean hasReadAccess(ResourceDescriptor resource, ProxyContext context) {
        Map<ResourceDescriptor, Set<ResourceAccessType>> permissions =
                lookupPermissions(Set.of(resource), context, Set.of(ResourceAccessType.READ));
        return permissions.get(resource).contains(ResourceAccessType.READ);
    }

    public boolean hasWriteAccess(ResourceDescriptor resource, ProxyContext context) {
        Map<ResourceDescriptor, Set<ResourceAccessType>> permissions =
                lookupPermissions(Set.of(resource), context, Set.of(ResourceAccessType.WRITE));
        return permissions.get(resource).contains(ResourceAccessType.WRITE);
    }

    /**
     * Read access from anything but roles in an org unit: what sharing a whole folder with an application needs, as
     * that shares everything below it, child units included.
     */
    public boolean hasReadAccessBesidesUnitRoles(ResourceDescriptor resource, ProxyContext context) {
        return hasReadAccessBesidesUnitRoles(resource, context, Set.of(ResourceAccessType.READ));
    }

    /**
     * @param needed as in {@link #lookupPermissions(Set, ProxyContext, Set, List, Set)}; null where roles are tried next,
     *               so that a caller who reads through a role does not read the master.
     */
    private boolean hasReadAccessBesidesUnitRoles(ResourceDescriptor resource, ProxyContext context, Set<ResourceAccessType> needed) {
        Map<ResourceDescriptor, Set<ResourceAccessType>> permissions = lookupPermissions(Set.of(resource), context,
                Set.of(ResourceAccessType.READ), permissionRulesBesidesUnitRoles, needed);
        return permissions.get(resource).contains(ResourceAccessType.READ);
    }

    /**
     * Read access other than what a role in a unit below gives, which only lists a unit's folder on the way down; an
     * application acting for an admin reads every unit's folder.
     */
    public boolean hasReadAccessBesidesRolesBelow(ResourceDescriptor folder, ProxyContext context) {
        return hasReadAccessBesidesUnitRoles(folder, context, null) || (isInitiatorAdmin(context) && isInUnit(folder))
                || orgUnitGrants.readsWithoutRolesBelow(context, folder)
                || readable(getKeyAccessOnMaster(Set.of(folder), context), folder);
    }

    /**
     * Whether a unit owns the resource, so roles rather than the read rules decide who reads it.
     */
    public boolean isInUnit(ResourceDescriptor resource) {
        return orgUnitGrants.outsideUnits(Set.of(resource)).isEmpty();
    }

    /**
     * Whether the caller may pass a folder on: passing read on a public folder, or a folder that spans units, needs read
     * on everything below it.
     */
    public boolean mayPassOnFolder(ResourceDescriptor folder, ProxyContext context, Set<ResourceAccessType> passed) {
        boolean handsOnContent = folder.isPublic() && passed.contains(ResourceAccessType.READ);
        if (handsOnContent || orgUnitGrants.spansUnit(folder)) {
            return hasReadAccessToEverythingUnder(folder, context);
        }
        return true;
    }

    /**
     * Read on a file, or on a folder and everything below it.
     */
    public boolean hasReadAccessToContentOf(ResourceDescriptor resource, ProxyContext context) {
        return resource.isFolder() ? hasReadAccessToEverythingUnder(resource, context) : hasReadAccess(resource, context);
    }

    /**
     * Read on a folder and everything below it, as attaching a folder hands it all to an application. A folder the
     * caller already received attached was checked when it was attached; otherwise a public folder needs its part under
     * no unit read through the rules, those of every folder below it included, and its part in units read through roles
     * at each of them.
     */
    public boolean hasReadAccessToEverythingUnder(ResourceDescriptor folder, ProxyContext context) {
        if (!folder.isPublic() || hasAdminAccess(context) || hasGlobalReaderAccess(context)) {
            return hasReadAccessBesidesUnitRoles(folder, context);
        }

        Set<ResourceDescriptor> resources = Set.of(folder);
        if (readable(getKeyAccess(resources, context.getApiKeyData()), folder)) {
            return true;
        }
        boolean folderReadable = orgUnitGrants.outsideUnits(resources).isEmpty() || !getPublicAccess(resources, context).isEmpty();
        return (folderReadable && readsEveryPartBelow(folder, context))
                || readable(getKeyAccessOnMaster(resources, context), folder);
    }

    private boolean readsEveryPartBelow(ResourceDescriptor folder, ProxyContext context) {
        return !hasFolderHiddenByRulesBelow(folder, context)
                && (isInitiatorAdmin(context) || orgUnitGrants.readsEveryUnitUnder(context, folder));
    }

    /**
     * Whether the rules hide from the caller a folder below the public folder that no unit owns.
     */
    private boolean hasFolderHiddenByRulesBelow(ResourceDescriptor folder, ProxyContext context) {
        return folder.isPublic() && orgUnitGrants.anyOutsideUnits(ruleService.listForbiddenFolderKeysBelow(context, folder));
    }

    private static boolean readable(Map<ResourceDescriptor, Set<ResourceAccessType>> access, ResourceDescriptor resource) {
        return access.getOrDefault(resource, Set.of()).contains(ResourceAccessType.READ);
    }

    /**
     * Write access from anything but roles in an org unit: what operating a code app needs.
     */
    public boolean hasWriteAccessBesidesUnitRoles(ResourceDescriptor resource, ProxyContext context) {
        Map<ResourceDescriptor, Set<ResourceAccessType>> permissions = lookupPermissions(Set.of(resource), context,
                Set.of(ResourceAccessType.WRITE), permissionRulesBesidesUnitRoles, Set.of(ResourceAccessType.WRITE));
        return permissions.get(resource).contains(ResourceAccessType.WRITE);
    }

    /**
     * Checks if USER has public access to the provided resources: through the read rules outside every org unit, and
     * through roles inside one. This method also checks admin privileges.
     *
     * @param resources - public resources
     * @param context - context
     * @return true - if all provided resources are public and user has permissions to all of them, otherwise - false
     */
    public boolean hasPublicAccess(Set<ResourceDescriptor> resources, ProxyContext context) {
        if (resources.stream().allMatch(ResourceDescriptor::isPublic) && hasAdminAccess(context)) {
            return true;
        }
        Set<ResourceDescriptor> allowed = new HashSet<>(getPublicAccess(resources, context).keySet());
        getUnitRoleAccess(resources, context).forEach((resource, access) -> {
            if (access.contains(ResourceAccessType.READ)) {
                allowed.add(resource);
            }
        });
        return allowed.containsAll(resources);
    }

    public boolean canCreateCodeApps(ProxyContext context) {
        if (context.getApiKeyData().getPerRequestKey() != null || createCodeAppRoles == null) {
            return true;
        }
        List<String> actualUserRoles = context.getUserRoles();
        return !createCodeAppRoles.isEmpty()
                && actualUserRoles.stream().anyMatch(createCodeAppRoles::contains);
    }

    /**
     * The method returns permissions associated with provided resources.
     * Check sequence:
     * <ul>
     *   <li>Own resources</li>
     *   <li>Admin access</li>
     *   <li>Auto shared</li>
     *   <li>App resource</li>
     *   <li>Shared access</li>
     *   <li>Public access</li>
     *   <li>Review resource</li>
     * </ul>
     *
     * @param resources - resources to retrieve permissions for
     * @param context - proxy context
     * @return User permissions to all requested resources
     */
    public Map<ResourceDescriptor, Set<ResourceAccessType>> lookupPermissions(
            Set<ResourceDescriptor> resources, ProxyContext context) {
        return lookupPermissions(resources, context, ResourceAccessType.ALL, permissionRules, Set.of());
    }

    /**
     * The permissions on the resource, for a caller that refuses the request without {@code needed}: all of them, except
     * that a key's star is not asked once the other rules have given {@code needed}, nor when it could not complete
     * {@code needed} with what they gave (it gives at most {@code READ} on applications and toolsets).
     */
    public Set<ResourceAccessType> lookupPermissions(ResourceDescriptor resource, ProxyContext context, Set<ResourceAccessType> needed) {
        return lookupPermissions(Set.of(resource), context, ResourceAccessType.ALL, permissionRules, needed).get(resource);
    }

    private Map<ResourceDescriptor, Set<ResourceAccessType>> lookupPermissions(
            Set<ResourceDescriptor> resources, ProxyContext context, Set<ResourceAccessType> toLookup) {
        return lookupPermissions(resources, context, toLookup, permissionRules, toLookup);
    }

    /**
     * @param needed what the caller refuses the request without; empty when it only reports the permissions. A resource
     *               left with none of the permissions, or without a needed one, is looked up once more in the master's
     *               copy of the caller's per request key. Null when that copy must not count or is not worth a read.
     */
    private Map<ResourceDescriptor, Set<ResourceAccessType>> lookupPermissions(Set<ResourceDescriptor> resources,
            ProxyContext context, Set<ResourceAccessType> toLookup, List<PermissionRule> rules, Set<ResourceAccessType> needed) {
        Map<ResourceDescriptor, Set<ResourceAccessType>> result = new HashMap<>();
        // A path inside a skill or project is looked up as it is, and also holds what its resource holds
        Map<ResourceDescriptor, ResourceDescriptor> owners = Map.of();
        for (ResourceDescriptor resource : resources) {
            if (!resource.getType().isComplex()) {
                continue;
            }
            FileTarget target = ResourceDescriptorFactory.toFileTarget(resource);
            if (target.isComplexFile()) {
                if (owners.isEmpty()) {
                    owners = new HashMap<>();
                }
                owners.put(resource, target.resource());
            }
        }
        Map<ResourceDescriptor, ResourceDescriptor> ownersByPath = owners;
        Set<ResourceDescriptor> remainingResources = new HashSet<>(resources);
        remainingResources.addAll(owners.values());
        for (PermissionRule permissionRule : rules) {
            // the star can only add what the other rules left: it costs a read of the user's record, and gives nothing on
            // a resource the others already give what it could, or what the caller needs, or where it cannot give the rest
            // of what the caller needs; a path inside a skill or project is judged with what its resource holds
            Set<ResourceDescriptor> askedResources = permissionRule == starRule
                    ? remainingResources.stream()
                            .filter(resource -> !isSkippedForStar(heldBeforeStar(result, resource, ownersByPath), resource, needed))
                            .collect(Collectors.toSet())
                    : remainingResources;
            Map<ResourceDescriptor, Set<ResourceAccessType>> rulePermissions =
                    permissionRule.apply(askedResources, context);
            if (permissionRule == starRule) {
                logStarUse(rulePermissions, result, ownersByPath, needed, context);
            }

            // Merge permissions returned by the rule with previously collected permissions
            rulePermissions.forEach((resource, permissions) -> {
                Set<ResourceAccessType> mergedPermissions = result.merge(resource, permissions, Sets::union);
                if (toLookup.equals(mergedPermissions)) {
                    // Remove from further lookup if all requested permissions are collected
                    remainingResources.remove(resource);
                }
            });

            if (remainingResources.isEmpty()) {
                break;
            }
        }
        owners.forEach((path, owner) -> result.merge(path, result.getOrDefault(owner, Set.of()), Sets::union));
        result.keySet().retainAll(resources);
        if (needed != null) {
            Set<ResourceDescriptor> refused = resources.stream()
                    .filter(resource -> {
                        Set<ResourceAccessType> permissions = result.getOrDefault(resource, Set.of());
                        return permissions.isEmpty() || !permissions.containsAll(needed);
                    })
                    .collect(Collectors.toSet());
            if (!refused.isEmpty()) {
                getKeyAccessOnMaster(refused, context).forEach((resource, permissions) -> result.merge(resource, permissions, Sets::union));
            }
        }
        for (ResourceDescriptor resource : resources) {
            result.computeIfAbsent(resource, r -> Set.of());
        }

        return result;
    }

    @Nullable
    private static Set<ResourceAccessType> heldBeforeStar(Map<ResourceDescriptor, Set<ResourceAccessType>> collected, ResourceDescriptor resource,
                                                          Map<ResourceDescriptor, ResourceDescriptor> owners) {
        Set<ResourceAccessType> own = collected.get(resource);
        Set<ResourceAccessType> ownerRights = collected.get(owners.get(resource));
        if (own == null || ownerRights == null) {
            return own == null ? ownerRights : own;
        }
        return Sets.union(own, ownerRights);
    }

    private static boolean isSkippedForStar(@Nullable Set<ResourceAccessType> collected, ResourceDescriptor resource,
                                            @Nullable Set<ResourceAccessType> needed) {
        Set<ResourceAccessType> starRights = ResourceDependencyValidator.starRightsOn(resource.getType(), ResourceDependencyValidator.STAR_RIGHTS);
        Set<ResourceAccessType> held = collected == null ? Set.of() : collected;
        if (collected != null && held.containsAll(starRights)) {
            return true;
        }
        return needed != null && !needed.isEmpty() && (held.containsAll(needed) || !Sets.union(held, starRights).containsAll(needed));
    }

    /**
     * Writes the audit line when a pending star gave a right the other rules had not: once per request, with the rights
     * the star gave on such resources. When the caller names what it needs, only a needed right counts; when it only
     * reports the permissions, any right does.
     */
    private static void logStarUse(Map<ResourceDescriptor, Set<ResourceAccessType>> starPermissions, Map<ResourceDescriptor, Set<ResourceAccessType>> result,
                                   Map<ResourceDescriptor, ResourceDescriptor> owners, @Nullable Set<ResourceAccessType> needed, ProxyContext context) {
        if (!context.getApiKeyData().isPendingStar()) {
            return;
        }
        Set<ResourceAccessType> given = EnumSet.noneOf(ResourceAccessType.class);
        starPermissions.forEach((resource, permissions) -> {
            Set<ResourceAccessType> held = heldBeforeStar(result, resource, owners);
            Set<ResourceAccessType> counted = needed == null || needed.isEmpty() ? permissions : Sets.intersection(permissions, needed);
            if (!Sets.difference(counted, held == null ? Set.of() : held).isEmpty()) {
                given.addAll(permissions);
            }
        });
        if (!given.isEmpty() && context.claimStarUseLog()) {
            ResourceDependencyAuditLog.starUse(context, context.getApiKeyData().getSourceDeployment(), ResourceDependencyValidator.consentedStar(given));
        }
    }

    /**
     * What the caller's per request key grants as the Redis master holds it. The request is authenticated with a copy of
     * the key that may come from a replica, which may be behind an attachment shared a moment ago (the key's own grants
     * are fixed when it is built), so what the rules did not grant is looked up in the master's copy before it is refused.
     */
    private static Map<ResourceDescriptor, Set<ResourceAccessType>> getKeyAccessOnMaster(Set<ResourceDescriptor> resources, ProxyContext context) {
        ApiKeyData apiKeyData = context.loadMasterApiKeyData();
        return apiKeyData == null ? Map.of() : getKeyAccess(resources, apiKeyData);
    }

    private static Map<ResourceDescriptor, Set<ResourceAccessType>> getKeyAccess(Set<ResourceDescriptor> resources, ApiKeyData apiKeyData) {
        Map<ResourceDescriptor, Set<ResourceAccessType>> accessByResource = new HashMap<>(getAutoSharedAccess(resources, apiKeyData));
        getPerRequestPermissions(resources, apiKeyData).forEach((resource, permissions) -> accessByResource.merge(resource, permissions, Sets::union));
        return accessByResource;
    }

    /**
     * What the caller holds on {@code resourcesToCheck} together, for a refusal without {@code needed}, and whether
     * a consent of the user would fix that refusal on {@code askableResource}: both are read off the event loop. A failure
     * of the second read leaves the refusal plain.
     */
    public PermissionLookup lookupPermissionsAndAskable(Set<ResourceDescriptor> resourcesToCheck, ResourceDescriptor askableResource,
                                                        Set<ResourceAccessType> needed, ProxyContext context) {
        Map<ResourceDescriptor, Set<ResourceAccessType>> lookup = lookupPermissions(resourcesToCheck, context, ResourceAccessType.ALL, permissionRules, needed);
        Set<ResourceAccessType> permissions = lookup.values().stream().flatMap(Set::stream)
                .collect(Collectors.toCollection(() -> EnumSet.noneOf(ResourceAccessType.class)));
        boolean consentAskable = false;
        if (!permissions.containsAll(needed)) {
            try {
                consentAskable = isConsentAskable(askableResource, needed, context);
            } catch (RuntimeException e) {
                log.warn("Failed to check whether a consent is askable for resource={}", askableResource.getUrl(), e);
            }
        }
        return new PermissionLookup(permissions, consentAskable);
    }

    /**
     * @param permissions   the rights held on the looked up resources together
     * @param consentAskable whether a consent of the user would give the rights that are missing
     */
    public record PermissionLookup(Set<ResourceAccessType> permissions, boolean consentAskable) {
    }

    /**
     * Permissions the request initiator holds on {@code resources} on their own standing. A folder that spans org units
     * keeps only the rights the initiator's roles give in every one of them, as a grant on it reaches them all; admin
     * rights add read. A folder whose rules hide a folder below it from the initiator counts not at all. Not
     * {@link #mayPassOnFolder}: it also counts the calling key's grants, which an initiator's reach
     * must not.
     */
    public Map<ResourceDescriptor, Set<ResourceAccessType>> lookupInitiatorPermissions(
            Set<ResourceDescriptor> resources, ProxyContext context) {
        Map<ResourceDescriptor, Set<ResourceAccessType>> permissions =
                lookupPermissions(resources, context, ResourceAccessType.ALL, initiatorPermissionRules, null);
        permissions.replaceAll((resource, access) -> restrictToSpannedUnits(resource, access, context));
        return permissions;
    }

    private Set<ResourceAccessType> restrictToSpannedUnits(ResourceDescriptor resource, Set<ResourceAccessType> access, ProxyContext context) {
        if (access.isEmpty() || !resource.isFolder()) {
            return access;
        }
        boolean admin = isInitiatorAdmin(context);
        if (!admin && hasFolderHiddenByRulesBelow(resource, context)) {
            return Set.of();
        }
        // every right for a folder that spans no unit
        Set<ResourceAccessType> spanned = new HashSet<>(orgUnitGrants.accessInEveryUnitUnder(context, resource));
        if (admin) {
            spanned.add(ResourceAccessType.READ);
        }
        return Set.copyOf(Sets.intersection(access, spanned));
    }

    /**
     * What a key's star gives: the initiator's reach now, within the star's rights the covering record still covers;
     * never {@code SHARE}, and no more than {@code READ} on applications and toolsets. A key has a star covered by the
     * administrator when it was issued, or one pending: the user's consent, or none yet, is read on the request.
     */
    @VisibleForTesting
    Map<ResourceDescriptor, Set<ResourceAccessType>> getStarAccess(Set<ResourceDescriptor> resources, ProxyContext context) {
        if (!hasStarKey(context.getApiKeyData()) || context.isOriginalRequest()) {
            return Map.of();
        }
        Set<ResourceDescriptor> starResources = filterStarCandidates(resources, context);
        if (starResources.isEmpty()) {
            return Map.of();
        }
        Set<ResourceAccessType> rights = resolveStarRights(context);
        if (rights.isEmpty()) {
            return Map.of();
        }
        Map<ResourceDescriptor, Set<ResourceAccessType>> result = new HashMap<>();
        lookupInitiatorPermissions(starResources, context).forEach((resource, reach) -> {
            Set<ResourceAccessType> access = ResourceDependencyValidator.starRightsOn(resource.getType(), Sets.intersection(reach, rights));
            if (!access.isEmpty()) {
                result.put(resource, access);
            }
        });
        return result;
    }

    /**
     * Whether the key's star gives anything now: a covered one, or a pending one whose consent, creation time and call
     * right still hold.
     */
    public boolean hasStar(ProxyContext context) {
        ApiKeyData apiKeyData = context.getApiKeyData();
        return apiKeyData.getInitiatorAccess() != null || apiKeyData.isPendingStar() && !resolveStarRights(context).isEmpty();
    }

    /**
     * Whether a consent of the user to the key's application would give the key the {@code needed} rights on {@code resource}:
     * the check that a refusal may ask the user, run only after a refusal. Checks that read nothing come first, the user's
     * reach last.
     */
    @VisibleForTesting
    boolean isConsentAskable(ResourceDescriptor resource, Set<ResourceAccessType> needed, ProxyContext context) {
        if (!isUserWithPendingStar(context)
                || !ResourceDependencyValidator.starRightsOn(resource.getType(), ResourceDependencyValidator.STAR_RIGHTS).containsAll(needed)
                || filterStarCandidates(Set.of(resource), context).isEmpty()
                || resolveStarRights(context).containsAll(needed)) {
            return false;
        }
        ApiKeyData apiKeyData = context.getApiKeyData();
        Set<ResourceAccessType> limit = context.getProxy().getUserResourceConsentService()
                .findStarLimit(context, apiKeyData.getSourceDeployment(), apiKeyData.getAliasName());
        if (limit == null || !ResourceDependencyValidator.starRightsOn(resource.getType(), limit).containsAll(needed)) {
            return false;
        }
        return lookupInitiatorPermissions(Set.of(resource), context).getOrDefault(resource, Set.of()).containsAll(needed);
    }

    /** Whether the key is an application's, called on behalf of a user, whose star is pending. Reads nothing. */
    private static boolean isUserWithPendingStar(ProxyContext context) {
        ApiKeyData apiKeyData = context.getApiKeyData();
        return !context.isOriginalRequest() && UserResourceConsentService.canHoldConsent(context)
                && apiKeyData.isPendingStar() && apiKeyData.getSourceDeployment() != null;
    }

    private static boolean hasStarKey(ApiKeyData apiKeyData) {
        return apiKeyData.getInitiatorAccess() != null || apiKeyData.isPendingStar();
    }

    /**
     * Keeps the resources the star could add to, without reading storage. The rules before the star already run the
     * shared and public rules with the initiator's bucket and claims for a per request key, and the initiator rules give
     * nothing else outside these: the initiator's own bucket, review copies, public resources where org units grant
     * roles, and for an initiator admin public resources and the public application sources.
     */
    private Set<ResourceDescriptor> filterStarCandidates(Set<ResourceDescriptor> resources, ProxyContext context) {
        if (context.getUserId() == null && context.getProject() == null) {
            return Set.of();
        }
        String initiatorBucket = BucketBuilder.buildInitiatorBucket(context);
        boolean isAdmin = isInitiatorAdmin(context);
        boolean areUnitsEnabled = orgUnitGrants.isEnabled();
        return resources.stream()
                .filter(resource -> resource.getBucketLocation().equals(initiatorBucket)
                        || PublicationService.isReviewBucket(resource)
                        || resource.isPublic() && (areUnitsEnabled || isAdmin)
                        || isAdmin && ApplicationService.isPublicApplicationSourceDirectory(resource))
                .collect(Collectors.toSet());
    }

    /** The star's rights within what its covering record still covers, read at most once per request. */
    private static Set<ResourceAccessType> resolveStarRights(ProxyContext context) {
        return context.resolveStarRights(() -> {
            InitiatorAccess star = context.getApiKeyData().getInitiatorAccess();
            return star != null ? readStarRights(context, star) : readPendingStarRights(context);
        });
    }

    /**
     * A user-covered star holds only while the user's record is for the application's current creation time, so a
     * star baked into a key stops working once the application is deleted or re-created. Only a key issued by an older
     * Core carries one: a new key leaves the user's star pending.
     */
    private static Set<ResourceAccessType> readStarRights(ProxyContext context, InitiatorAccess star) {
        String application = context.getApiKeyData().getSourceDeployment();
        if (application == null) {
            return Set.of();
        }
        Set<ResourceAccessType> covered;
        if (star.coveredBy() == InitiatorAccess.CoveredBy.ADMIN) {
            ResourceDescriptor record = AdminConsentService.findAdminConsentDescriptor(application);
            covered = record != null && context.getProxy().getResourceService().hasResource(record) ? star.access() : Set.of();
        } else {
            Application app = context.getProxy().getDeploymentService().findApplication(context, application);
            UserResourceConsent consent = app == null ? null
                    : context.getProxy().getUserResourceConsentService().findCurrentConsent(context, app);
            covered = UserResourceConsentService.consentedRights(consent, ResourceDependencyValidator.STAR);
        }
        return Set.copyOf(Sets.intersection(covered, star.access()));
    }

    private static Set<ResourceAccessType> readPendingStarRights(ProxyContext context) {
        ApiKeyData apiKeyData = context.getApiKeyData();
        if (apiKeyData.getSourceDeployment() == null) {
            return Set.of();
        }
        InitiatorAccess star = context.getProxy().getUserResourceConsentService()
                .findPendingStar(context, apiKeyData.getSourceDeployment(), apiKeyData.getAliasName());
        return star == null ? Set.of() : star.access();
    }

    @VisibleForTesting
    Map<ResourceDescriptor, Set<ResourceAccessType>> getAdminAccess(
            Set<ResourceDescriptor> resources, ProxyContext context) {
        return hasAdminAccess(context) ? adminResourcesAccess(resources, ResourceAccessType.ALL) : Map.of();
    }

    /**
     * What an admin may do in the space of a service account: read and write, never share, since a share names its
     * owner bucket by an encrypted segment that a service account does not have.
     */
    @VisibleForTesting
    Map<ResourceDescriptor, Set<ResourceAccessType>> getServiceAccountAdminAccess(
            Set<ResourceDescriptor> resources, ProxyContext context) {
        Set<ResourceDescriptor> serviceAccountResources = resources.stream()
                .filter(resource -> resource.getBucketLocation().startsWith(BucketBuilder.SERVICE_ACCOUNT_BUCKET_PREFIX))
                .collect(Collectors.toUnmodifiableSet());
        if (serviceAccountResources.isEmpty() || !hasAdminAccess(context)) {
            return Map.of();
        }
        return serviceAccountResources.stream()
                .collect(Collectors.toUnmodifiableMap(Function.identity(), resource -> ResourceAccessType.READ_WRITE));
    }

    /**
     * The initiator's admin rights as read only: writes would change what everyone uses without a review.
     */
    private Map<ResourceDescriptor, Set<ResourceAccessType>> getInitiatorAdminAccess(
            Set<ResourceDescriptor> resources, ProxyContext context) {
        return isInitiatorAdmin(context) ? adminResourcesAccess(resources, ResourceAccessType.READ_ONLY) : Map.of();
    }

    private static Map<ResourceDescriptor, Set<ResourceAccessType>> adminResourcesAccess(
            Set<ResourceDescriptor> resources, Set<ResourceAccessType> access) {
        return resources.stream()
                .filter(resource -> resource.isPublic()
                        || PublicationService.isReviewBucket(resource)
                        || ApplicationService.isPublicApplicationSourceDirectory(resource))
                .collect(Collectors.toUnmodifiableMap(Function.identity(), resource -> access));
    }

    /**
     * At any hop; unlike {@link #hasAdminAccess}, an empty rule set makes no one an admin.
     */
    private boolean isInitiatorAdmin(ProxyContext context) {
        return adminRulesConfigured && RuleMatcher.match(context, adminRules);
    }

    @VisibleForTesting
    Map<ResourceDescriptor, Set<ResourceAccessType>> getGlobalReaderAccess(
            Set<ResourceDescriptor> resources, ProxyContext context) {
        if (hasGlobalReaderAccess(context)) {
            return resources.stream()
                    .collect(Collectors.toUnmodifiableMap(Function.identity(), resource -> ResourceAccessType.READ_ONLY));
        }

        return Map.of();
    }

    /**
     * What the caller's roles grant on the shared-space resources units own; admins already hold everything, and an
     * application acting for an admin reads it all, whatever roles the admin holds.
     */
    private Map<ResourceDescriptor, Set<ResourceAccessType>> getUnitRoleAccess(
            Set<ResourceDescriptor> resources, ProxyContext context) {
        if (!orgUnitGrants.isEnabled() || hasAdminAccess(context)) {
            return Map.of();
        }
        if (isInitiatorAdmin(context)) {
            return orgUnitGrants.insideUnits(resources).stream()
                    .collect(Collectors.toUnmodifiableMap(Function.identity(), resource -> ResourceAccessType.READ_ONLY));
        }
        return orgUnitGrants.access(context, resources);
    }

    /**
     * What the initiator's roles grant on the shared-space resources units own, writes included.
     */
    private Map<ResourceDescriptor, Set<ResourceAccessType>> getInitiatorUnitRoleAccess(
            Set<ResourceDescriptor> resources, ProxyContext context) {
        return orgUnitGrants.isEnabled() ? orgUnitGrants.initiatorAccess(context, resources) : Map.of();
    }

    /**
     * Read through the rules, which decide only what lies under no org unit.
     */
    private Map<ResourceDescriptor, Set<ResourceAccessType>> getPublicAccess(
            Set<ResourceDescriptor> resources, ProxyContext context) {
        return ruleService.getAllowedPublicResources(context, orgUnitGrants.outsideUnits(resources)).stream()
                .collect(Collectors.toUnmodifiableMap(
                        Function.identity(),
                        resource -> ResourceAccessType.READ_ONLY));
    }

    private static Map<ResourceDescriptor, Set<ResourceAccessType>> getAutoSharedAccess(
            Set<ResourceDescriptor> resources, ApiKeyData apiKeyData) {
        Map<ResourceDescriptor, Set<ResourceAccessType>> result = new HashMap<>();
        for (ResourceDescriptor resource : resources) {
            String resourceUrl = resource.getUrl();
            AutoSharedData autoSharedData = apiKeyData.getAttachedFiles().get(resourceUrl);
            if (autoSharedData != null) {
                result.put(resource, autoSharedData.accessTypes());
                continue;
            }
            autoSharedData = apiKeyData.getAttachedPrompts().get(resourceUrl);
            if (autoSharedData != null) {
                result.put(resource, autoSharedData.accessTypes());
                continue;
            }
            autoSharedData = apiKeyData.getAttachedSkills().get(resourceUrl);
            if (autoSharedData != null) {
                result.put(resource, autoSharedData.accessTypes());
                continue;
            }
            autoSharedData = apiKeyData.getAttachedDeployments().get(resourceUrl);
            if (autoSharedData != null) {
                result.put(resource, autoSharedData.accessTypes());
                continue;
            }
            autoSharedData = apiKeyData.getAttachedResourceCredentials().get(resourceUrl);
            if (autoSharedData != null) {
                result.put(resource, autoSharedData.accessTypes());
                continue;
            }
            Set<Map.Entry<String, AutoSharedData>> attachedFolders = apiKeyData
                    .getAttachedFolders().entrySet();
            for (var entry : attachedFolders) {
                String folder = entry.getKey();
                if (resourceUrl.startsWith(folder)) {
                    result.put(resource, entry.getValue().accessTypes());
                    break;
                }
            }
        }

        return result;
    }

    private static Map<ResourceDescriptor, Set<ResourceAccessType>> getPerRequestPermissions(Set<ResourceDescriptor> resources,
                                                                                             ApiKeyData apiKeyData) {
        Map<String, PerRequestSharedData> perRequestSharedResources = apiKeyData.getPerRequestSharedResources();
        Map<ResourceDescriptor, Set<ResourceAccessType>> result = new HashMap<>();
        for (ResourceDescriptor resource : resources) {
            Set<ResourceAccessType> permissions = findPermissions(perRequestSharedResources, resource.getUrl());
            if (!permissions.isEmpty()) {
                result.put(resource, permissions);
            }
        }
        return result;
    }

    /**
     * Union of the rights of every entry covering {@code resourceUrl}: the exact URL and each folder above it.
     */
    private static Set<ResourceAccessType> findPermissions(Map<String, PerRequestSharedData> perRequestSharedResources,
                                                           String resourceUrl) {
        Set<ResourceAccessType> result = new HashSet<>();
        for (Map.Entry<String, PerRequestSharedData> entry : perRequestSharedResources.entrySet()) {
            String permittedUrl = entry.getKey();
            if (permittedUrl.equals(resourceUrl) || (ResourceUtil.isFolder(permittedUrl) && resourceUrl.startsWith(permittedUrl))) {
                result.addAll(entry.getValue().permissions());
            }
        }
        return result;
    }

    private static Map<ResourceDescriptor, Set<ResourceAccessType>> getOwnResourcesAccess(
            Set<ResourceDescriptor> resources, ProxyContext context) {
        return ownBucketAccess(resources, BucketBuilder.buildUserBucket(context));
    }

    private static Map<ResourceDescriptor, Set<ResourceAccessType>> getInitiatorResourcesAccess(
            Set<ResourceDescriptor> resources, ProxyContext context) {
        return ownBucketAccess(resources, BucketBuilder.buildInitiatorBucket(context));
    }

    /**
     * Full rights on the resources in {@code bucketLocation}; callers pass the key holder's or the initiator's bucket.
     */
    private static Map<ResourceDescriptor, Set<ResourceAccessType>> ownBucketAccess(
            Set<ResourceDescriptor> resources, String bucketLocation) {
        Map<ResourceDescriptor, Set<ResourceAccessType>> result = new HashMap<>();
        for (ResourceDescriptor resource : resources) {
            if (resource.getBucketLocation().equals(bucketLocation)) {
                result.put(resource, ResourceAccessType.ALL);
            }
        }

        return result;
    }

    public Map<ResourceDescriptor, Set<ResourceAccessType>> getOwnResourcesAccessForChainedSchemaRichApplication(
            Set<ResourceDescriptor> resources, ProxyContext context) {
        if (!(context.getDeployment() instanceof Application application) || !application.hasApplicationTypeSchemaId()) {
            return Map.of();
        }
        String location = BucketBuilder.buildInitiatorBucket(context);
        Set<ResourceDescriptor> ownResources = resources.stream()
                .filter(resource -> resource.getBucketLocation().equals(location))
                .collect(Collectors.toSet());
        if (ownResources.isEmpty()) {
            return Map.of();
        }

        // Collecting declared resources re-validates the application against its schema, so ask only for the kinds actually requested.
        Set<ResourceDescriptor> declaredResources = new HashSet<>();
        if (ownResources.stream().anyMatch(resource -> resource.getType() == ResourceTypes.FILE)) {
            declaredResources.addAll(applicationSchemaService.getFiles(application));
        }
        if (ownResources.stream().anyMatch(resource -> DEPLOYMENT_TYPES.contains(resource.getType()))) {
            declaredResources.addAll(applicationSchemaService.getDeployments(application));
        }
        if (ownResources.stream().anyMatch(resource -> resource.getType() == ResourceTypes.PROMPT)) {
            declaredResources.addAll(applicationSchemaService.getPrompts(application));
        }
        if (ownResources.stream().anyMatch(resource -> resource.getType() == ResourceTypes.SKILL)) {
            declaredResources.addAll(applicationSchemaService.getSkills(application));
        }

        Map<ResourceDescriptor, Set<ResourceAccessType>> result = new HashMap<>();
        for (ResourceDescriptor resource : ownResources) {
            if (declaredResources.contains(resource)) {
                result.put(resource, ResourceAccessType.READ_ONLY);
            }
        }
        return result;
    }

    public static Map<ResourceDescriptor, Set<ResourceAccessType>> getAppResourceAccess(
            Set<ResourceDescriptor> resources, ProxyContext context) {
        String deployment = context.getSourceDeployment();
        if (deployment == null) {
            return Map.of();
        }
        return getAppResourceAccess(resources, context, deployment);
    }

    public static Map<ResourceDescriptor, Set<ResourceAccessType>> getAppResourceAccess(
            Set<ResourceDescriptor> resources, ProxyContext context, String deployment) {

        if (context.getUserId() == null && context.getProject() == null) {
            return Map.of();
        }

        String appPath = BucketBuilder.APPDATA_PATTERN.formatted(deployment);
        Map<ResourceDescriptor, Set<ResourceAccessType>> result = new HashMap<>();
        String location = BucketBuilder.buildAppDataBucket(context);
        for (ResourceDescriptor resource : resources) {
            if (!resource.getBucketLocation().equals(location)) {
                continue;
            }

            String parentPath = resource.getParentPath();
            String filePath = parentPath == null
                    ? resource.getName()
                    : parentPath + ResourceDescriptor.PATH_SEPARATOR + resource.getName();

            if (filePath != null && filePath.startsWith(appPath)) {
                result.put(resource, ResourceAccessType.ALL);
            }
        }

        return result;
    }

    public static Map<ResourceDescriptor, Set<ResourceAccessType>> getAppSelfAccess(
            Set<ResourceDescriptor> resources, ProxyContext context) {
        if (context.getDecodedSourceDeployment() == null) {
            return Map.of();
        }
        return getAppSelfAccess(resources, context.getDecodedSourceDeployment());
    }

    /**
     * Application makes a call to read own configuration on behalf of user.
     */
    public static Map<ResourceDescriptor, Set<ResourceAccessType>> getAppSelfAccess(Set<ResourceDescriptor> resources, String sourceApp) {
        Map<ResourceDescriptor, Set<ResourceAccessType>> result = new HashMap<>();
        for (ResourceDescriptor resource : resources) {
            if (resource.getType() == ResourceTypes.APPLICATION
                    && !resource.isFolder()
                    &&  resource.getDecodedUrl().equals(sourceApp)) {
                result.put(resource, ResourceAccessType.READ_ONLY);
            }
        }
        return result;
    }

    private Map<ResourceDescriptor, Set<ResourceAccessType>> getSharedAccess(
            Set<ResourceDescriptor> resources, ProxyContext context) {
        if (context.getUserId() == null && context.getProject() == null) {
            return Map.of();
        }
        String actualUserLocation = BucketBuilder.buildInitiatorBucket(context);
        String actualUserBucket = encryptionService.encrypt(actualUserLocation);
        return shareService.getPermissions(actualUserBucket, actualUserLocation, resources);
    }

    private Map<ResourceDescriptor, Set<ResourceAccessType>> getReviewAccess(
            Set<ResourceDescriptor> resources, ProxyContext context) {
        return reviewAccess(resources, context, hasAdminAccess(context), orgUnitApprovals::mayReadReviewCopy);
    }

    private Map<ResourceDescriptor, Set<ResourceAccessType>> getInitiatorReviewAccess(
            Set<ResourceDescriptor> resources, ProxyContext context) {
        return reviewAccess(resources, context, isInitiatorAdmin(context), orgUnitApprovals::initiatorMayReadReviewCopy);
    }

    /**
     * Own review copies, and those the unit roles review.
     */
    private static Map<ResourceDescriptor, Set<ResourceAccessType>> reviewAccess(Set<ResourceDescriptor> resources, ProxyContext context,
            boolean admin, BiPredicate<ProxyContext, ResourceDescriptor> unitReviewer) {
        // admins already hold every review copy, so asking the unit approvers would only cost storage reads
        return resources.stream()
                .filter(resource -> PublicationService.hasReviewAccess(context, resource)
                        || (!admin && unitReviewer.test(context, resource)))
                .collect(Collectors.toUnmodifiableMap(
                        Function.identity(), resource -> ResourceAccessType.READ_ONLY));
    }

    public boolean hasAdminAccess(ProxyContext context) {
        return context.isOriginalRequest()
                && RuleMatcher.match(context, adminRules);
    }

    public boolean hasGlobalReaderAccess(ProxyContext context) {
        return globalReaderRulesConfigured
                && context.isOriginalRequest()
                && RuleMatcher.match(context, globalReaderRules);
    }

    /**
     * Fail-closed admin check for the Configuration/Admin API surface. Unlike {@link #hasAdminAccess}
     * — whose empty rule set is treated by {@link RuleMatcher} as allow-all — this returns
     * {@code false} when {@code access.admin.rules} is unconfigured or empty, so an operator who
     * never configured admin rules denies all config/admin access rather than granting it to everyone.
     */
    public boolean hasExplicitAdminAccess(ProxyContext context) {
        return adminRulesConfigured && hasAdminAccess(context);
    }

    /**
     * Returns {@code true} when {@code bucket} equals the caller's encrypted initiator bucket.
     * Returns {@code false} (does not throw) when no initiator can be resolved — that case is
     * treated as "not the owner" so the surrounding authz dispatch produces 403 rather than 500.
     */
    public boolean isOwnerOf(ProxyContext context, String bucket) {
        try {
            return encryptionService.encrypt(BucketBuilder.buildInitiatorBucket(context)).equals(bucket);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    /**
     * Leaves out of a shared-space listing what the caller may not see: the read rules decide items under no org unit,
     * roles decide items a unit owns. The rules take the listed folder as allowed when they let the caller read it;
     * otherwise every item is checked against the rules of its whole path. A unit's folder read through anything but
     * roles, such as an attachment, lists in full, as that access covers everything below it.
     */
    public void filterForbidden(ProxyContext context, ResourceDescriptor descriptor, MetadataBase metadata) {
        if (descriptor.isPublic() && descriptor.isFolder() && metadata instanceof ResourceFolderMetadata folder
                && !hasAdminAccess(context) && !hasGlobalReaderAccess(context)) {
            if (!orgUnitGrants.isEnabled() || folder.getItems() == null) {
                ruleService.filterForbidden(context, descriptor, folder);
                return;
            }

            List<? extends MetadataBase> items = folder.getItems();
            Map<MetadataBase, ResourceDescriptor> resources = new IdentityHashMap<>();
            for (MetadataBase item : items) {
                resources.put(item, ResourceDescriptorFactory.fromPublicUrl(item.getUrl()));
            }
            if (orgUnitGrants.outsideUnits(Set.of(descriptor)).isEmpty() && hasReadAccessBesidesUnitRoles(descriptor, context, null)) {
                return;
            }
            Set<ResourceDescriptor> all = Set.copyOf(resources.values());
            Set<ResourceDescriptor> outside = orgUnitGrants.outsideUnits(all);
            Set<ResourceDescriptor> allowed = new HashSet<>();
            if (!outside.isEmpty()) {
                if (outside.size() == all.size() && hasReadAccessBesidesUnitRoles(descriptor, context, null)) {
                    ruleService.filterForbidden(context, descriptor, folder);
                    folder.getItems().forEach(item -> allowed.add(resources.get(item)));
                } else {
                    allowed.addAll(ruleService.getAllowedPublicResources(context, outside));
                }
            }
            Set<ResourceDescriptor> inside = new HashSet<>(all);
            inside.removeAll(outside);
            allowed.addAll(isInitiatorAdmin(context) ? orgUnitGrants.insideUnits(inside) : orgUnitGrants.visibleInListing(context, inside));
            folder.setItems(items.stream().filter(item -> allowed.contains(resources.get(item))).toList());
        }
    }

    public void populatePermissions(ProxyContext context, Collection<MetadataBase> metadata) {
        Map<ResourceDescriptor, MetadataBase> allMetadata = new HashMap<>();
        int failed = 0;
        for (MetadataBase meta : metadata) {
            failed += expandMetadata(meta, allMetadata);
        }
        if (failed > 0) {
            log.debug("Unable to expand {} resource metadata item(s)", failed);
        }

        Map<ResourceDescriptor, Set<ResourceAccessType>> permissions = lookupPermissions(allMetadata.keySet(), context);
        allMetadata.forEach((resource, meta) -> meta.setPermissions(permissions.get(resource)));
    }

    /**
     * @return the number of items that could not be expanded, this one and those below it
     */
    private int expandMetadata(MetadataBase metadata, Map<ResourceDescriptor, MetadataBase> result) {
        int failed = 0;
        try {
            ResourceDescriptor resource = ResourceDescriptorFactory.fromAnyUrl(metadata.getUrl(), encryptionService);
            result.put(resource, metadata);
            if (metadata instanceof ResourceFolderMetadata folderMetadata && folderMetadata.getItems() != null) {
                for (MetadataBase item : folderMetadata.getItems()) {
                    failed += expandMetadata(item, result);
                }
            }
        } catch (Exception error) {
            failed++;
        }
        return failed;
    }

    private static List<Rule> adminRules(JsonObject settings) {
        JsonObject admin = settings.getJsonObject("admin");
        if (admin == null) {
            return List.of();
        }
        JsonArray rules = admin.getJsonArray("rules");
        if (rules == null) {
            return List.of();
        }
        List<Rule> list = ProxyUtil.convertToObject(rules.toString(), Rule.LIST_TYPE);
        return (list == null) ? List.of() : list;
    }

    private static List<Rule> globalReaderRules(JsonObject settings) {
        JsonObject globalReader = settings.getJsonObject("globalReader");
        if (globalReader == null) {
            return List.of();
        }
        JsonArray rules = globalReader.getJsonArray("rules");
        if (rules == null) {
            return List.of();
        }
        List<Rule> list = ProxyUtil.convertToObject(rules.toString(), Rule.LIST_TYPE);
        return (list == null) ? List.of() : list;
    }

    private interface PermissionRule extends BiFunction
            <Set<ResourceDescriptor>, ProxyContext, Map<ResourceDescriptor, Set<ResourceAccessType>>> {
    }
}
