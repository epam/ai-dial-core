package com.epam.aidial.core.server.service;

import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.config.ResourceDependency;
import com.epam.aidial.core.server.data.AuthBucket;
import com.epam.aidial.core.server.security.EncryptionService;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceType;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.util.UrlUtil;
import com.google.common.collect.Sets;

import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import javax.annotation.Nullable;

import static com.epam.aidial.core.storage.http.HttpStatus.BAD_REQUEST;
import static com.epam.aidial.core.storage.http.HttpStatus.FORBIDDEN;

/**
 * Write-time shape rules for the {@code resourceDependencies} section.
 * Declaring needs no permission on the target; the user's reach is checked per request.
 */
public class ResourceDependencyValidator {

    private ResourceDependencyValidator() {
    }

    /** A declaration larger than this is wrong-shaped; it should be folder-scoped links, not a file inventory. */
    public static final int MAX_DECLARED_DEPENDENCIES = 100;

    /**
     * Stands for the initiator's bucket; valid only as the bucket segment. Braces cannot occur in a real bucket
     * (Base58) or a stored name (ResourceDescriptorFactory rejects them), so the token never collides with either.
     */
    private static final String CURRENT_USER_PLACEHOLDER = "{current-user}";

    /** The resource types a declaration may address; internal engine types (credentials, keys, models, …) never are. */
    private static final Set<ResourceTypes> DECLARABLE_RESOURCE_TYPES = Set.of(ResourceTypes.FILE, ResourceTypes.PROMPT,
            ResourceTypes.CONVERSATION, ResourceTypes.APPLICATION, ResourceTypes.TOOL_SET, ResourceTypes.SKILL, ResourceTypes.PROJECT);

    private static final Set<String> DECLARABLE_GROUPS = DECLARABLE_RESOURCE_TYPES.stream()
            .map(ResourceTypes::group).collect(Collectors.toUnmodifiableSet());

    private static final String DECLARABLE_TYPES_LIST = DECLARABLE_GROUPS.stream()
            .sorted().collect(Collectors.joining(", "));

    /** WRITE on these would let an application re-point the caller's deployments, and with them later calls and stored credentials. */
    private static final Set<ResourceTypes> READ_ONLY_RESOURCE_TYPES = Set.of(ResourceTypes.APPLICATION, ResourceTypes.TOOL_SET);

    /** The types a delegated link may target in the platform bucket; a stored alias is linked under the public one. */
    private static final Set<String> LINK_PLATFORM_GROUPS = Set.of(ResourceTypes.MODEL.group(), ResourceTypes.APPLICATION.group(),
            ResourceTypes.ROUTER.group(), ResourceTypes.ALIAS.group());

    private static final String ISSUES_PREFIX = "Invalid resource dependencies: ";

    /** The star: a token for every resource the initiator reaches, not a path or a pattern. */
    public static final String STAR = "*";

    /** The rights the star can give: never {@code SHARE}, and on applications and toolsets only {@code READ}. */
    public static final Set<ResourceAccessType> STAR_RIGHTS = Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE);

    /**
     * @param platform whether the application is of the platform bucket, the only bucket a write may hold delegated
     *                 links in
     */
    public static void validateShape(Application application, boolean platform) {
        String error = findShapeError(application, platform);
        if (error != null) {
            throw new HttpException(BAD_REQUEST, error);
        }
    }

    /** The shape violations as one message, or null when there are none. */
    public static String findShapeError(Application application, boolean platform) {
        return joinIssues(collectShapeIssues(application.getResourceDependencies(), false, platform));
    }

    /** The violations of a router's section, where every entry must be a delegated link, as one message, or null. */
    @Nullable
    public static String findRouterError(@Nullable List<ResourceDependency> section) {
        return joinIssues(collectShapeIssues(section, true, true));
    }

    /**
     * Whether {@code dependency} is a delegated link that passes the link rules: the only entry that grants by the
     * holder's authority. A link that breaks them, in a config-file application, grants nothing.
     */
    public static boolean isValidLink(@Nullable ResourceDependency dependency) {
        return dependency != null && dependency.isDelegate() && ResourceDependency.KIND.equals(dependency.getKind())
                && dependency.getLinkId() != null && !dependency.getLinkId().isBlank()
                && collectLinkIssues("", dependency).isEmpty();
    }

    /** What the star's {@code rights} give on a resource of {@code type}, within {@link #STAR_RIGHTS}. */
    public static Set<ResourceAccessType> starRightsOn(ResourceType type, Set<ResourceAccessType> rights) {
        Set<ResourceAccessType> limit = READ_ONLY_RESOURCE_TYPES.contains(type) ? ResourceAccessType.READ_ONLY : STAR_RIGHTS;
        return Set.copyOf(Sets.intersection(rights, limit));
    }

    /** Whether {@code dependency} targets the star. */
    public static boolean isStar(@Nullable ResourceDependency dependency) {
        return dependency != null && STAR.equals(readTargetUrl(dependency));
    }

    /** The star of {@code requests}: a list holds one, and when a config file holds more, only the first counts; null when none. */
    @Nullable
    public static ResourceDependency firstStar(List<ResourceDependency> requests) {
        return requests.stream().filter(ResourceDependencyValidator::isStar).findFirst().orElse(null);
    }

    /** The rights the star could give: the declared star's grantable access within {@link #STAR_RIGHTS}, or all of them when none is declared. */
    public static Set<ResourceAccessType> starLimit(@Nullable ResourceDependency declaredStar) {
        if (declaredStar == null) {
            return STAR_RIGHTS;
        }
        Set<ResourceAccessType> grantable = grantableAccessOf(declaredStar);
        return grantable == null ? Set.of() : Set.copyOf(Sets.intersection(grantable, STAR_RIGHTS));
    }

    /** The star as the user consented to it, with {@code access}: what an application that declares no star is recorded as using. */
    public static ResourceDependency consentedStar(Set<ResourceAccessType> access) {
        return new ResourceDependency().setKind(ResourceDependency.KIND)
                .setTarget(new ResourceDependency.Target().setUrl(STAR))
                .setAccess(access);
    }

    /** The entries of {@code application} that are requests: every entry but the delegated links, in their order. */
    public static List<ResourceDependency> requestsOf(Application application) {
        List<ResourceDependency> section = application.getResourceDependencies();
        if (section == null || section.isEmpty()) {
            return List.of();
        }
        return section.stream().filter(dependency -> dependency == null || !dependency.isDelegate()).toList();
    }

    @Nullable
    private static String joinIssues(List<String> issues) {
        return issues.isEmpty() ? null : ISSUES_PREFIX + String.join("; ", issues);
    }

    private static List<String> collectShapeIssues(@Nullable List<ResourceDependency> section, boolean router, boolean mayHoldLinks) {
        List<String> issues = new ArrayList<>();
        if (section == null || section.isEmpty()) {
            return issues;
        }
        if (section.size() > MAX_DECLARED_DEPENDENCIES) {
            return List.of("resourceDependencies: the section exceeds " + MAX_DECLARED_DEPENDENCIES + " entries");
        }
        Set<String> seenLinkIds = new HashSet<>();
        boolean starSeen = false;
        for (int i = 0; i < section.size(); i++) {
            ResourceDependency dependency = section.get(i);
            String at = "resourceDependencies[" + i + "]";
            if (dependency == null) {
                issues.add(at + ": entry is null");
                continue;
            }
            if (!ResourceDependency.KIND.equals(dependency.getKind())) {
                issues.add(at + ": kind must be " + ResourceDependency.KIND);
            }
            String linkId = dependency.getLinkId();
            if (linkId == null || linkId.isBlank()) {
                issues.add(at + ": linkId is required");
            } else if (!seenLinkIds.add(linkId)) {
                issues.add(at + ": duplicate linkId '" + linkId + "'");
            }
            if (isStar(dependency)) {
                if (dependency.isDelegate()) {
                    issues.add(at + ": the star is never a delegated link");
                    continue;
                }
                if (starSeen) {
                    issues.add(at + ": a section holds at most one star");
                }
                starSeen = true;
                if (dependency.isRequired()) {
                    issues.add(at + ": required is not allowed on the star");
                }
            }
            if (dependency.isDelegate()) {
                issues.addAll(mayHoldLinks ? collectLinkIssues(at, dependency)
                        : List.of(at + ": a delegated link is allowed only in an application of the platform bucket"));
                continue;
            }
            if (router) {
                issues.add(at + ": a router declares delegated links only");
                continue;
            }
            issues.addAll(collectUrlIssues(at, dependency));
            // An explicit JSON null defeats the field default, so guard for null alongside empty.
            if (dependency.getAccess() == null || dependency.getAccess().isEmpty()) {
                issues.add(at + ": access must not be empty");
            } else if (dependency.getAccess().contains(ResourceAccessType.SHARE)) {
                issues.add(at + ": SHARE is not a dependency right");
            }
        }
        return issues;
    }

    private static List<String> collectUrlIssues(String at, ResourceDependency dependency) {
        String url = readTargetUrl(dependency);
        if (url == null || url.replace(ResourceDescriptor.PATH_SEPARATOR, "").isEmpty()) {
            return List.of(at + ": target.url is required");
        }
        if (!url.equals(url.strip())) {
            return List.of(at + ": target.url must not have surrounding whitespace");
        }
        if (STAR.equals(url)) {
            return List.of();
        }
        try {
            String[] segments = checkTarget(url);
            if (!isAllowedAccess(ResourceTypes.of(UrlUtil.tryDecodePath(segments[0])), dependency.getAccess())) {
                return List.of(at + ": WRITE is not a dependency right on " + segments[0] + ": " + url);
            }
            return List.of();
        } catch (IllegalArgumentException e) {
            return List.of(at + ": " + e.getMessage() + ": " + url);
        }
    }

    private static List<String> collectLinkIssues(String at, ResourceDependency dependency) {
        List<String> issues = new ArrayList<>();
        String url = readTargetUrl(dependency);
        if (url == null) {
            issues.add(at + ": target.url is required");
        } else if (!url.equals(url.strip())) {
            issues.add(at + ": target.url must not have surrounding whitespace");
        } else {
            try {
                checkLinkTarget(url);
            } catch (IllegalArgumentException e) {
                issues.add(at + ": " + e.getMessage() + ": " + url);
            }
        }
        if (!Set.of(ResourceAccessType.READ).equals(dependency.getAccess())) {
            issues.add(at + ": a delegated link has read access only");
        }
        if (dependency.isRequired()) {
            issues.add(at + ": a delegated link is never required");
        }
        return issues;
    }

    /** A link names one deployment by its encoded url: {@code <models|applications|routers|aliases>/platform/<name>} or {@code aliases/public/<name>}. */
    private static void checkLinkTarget(String url) {
        String[] segments = url.split(ResourceDescriptor.PATH_SEPARATOR, -1);
        boolean config = segments.length > 1 && ResourceDescriptor.PLATFORM_BUCKET.equals(segments[1])
                && LINK_PLATFORM_GROUPS.contains(segments[0]);
        boolean storedAlias = segments.length > 1 && ResourceDescriptor.PUBLIC_BUCKET.equals(segments[1])
                && ResourceTypes.ALIAS.group().equals(segments[0]);
        if (!config && !storedAlias) {
            throw new IllegalArgumentException("a delegated link targets <models|applications|routers|aliases>/platform/<name> or aliases/public/<name>");
        }
        // a config name and a stored alias's name hold no '/': a folder or a nested path names no deployment
        if (segments.length != 3 || segments[2].isEmpty()) {
            throw new IllegalArgumentException("a delegated link targets one deployment, not a folder or a path below one");
        }
        parseTarget(() -> ResourceDescriptorFactory.fromAnyUrl(url, null));
    }

    /** Whether {@code access} may be declared on a target of {@code type}; the write side and the read side share the rule. */
    public static boolean isAllowedAccess(ResourceType type, @Nullable Set<ResourceAccessType> access) {
        return access == null || !access.contains(ResourceAccessType.WRITE) || !READ_ONLY_RESOURCE_TYPES.contains(type);
    }

    /**
     * The access set a dependency entry may grant at runtime (READ and/or WRITE, excluding SHARE and unknown types),
     * or null when the entry can never be granted.
     */
    @Nullable
    public static Set<ResourceAccessType> grantableAccessOf(@Nullable ResourceDependency dependency) {
        if (dependency == null || !ResourceDependency.KIND.equals(dependency.getKind())) {
            return null;
        }
        Set<ResourceAccessType> access = dependency.getAccess();
        if (access == null || access.isEmpty()) {
            return null;
        }
        if (access.contains(ResourceAccessType.SHARE)) {
            return null;
        }
        return Collections.unmodifiableSet(EnumSet.copyOf(access));
    }

    /**
     * Read side: the descriptor {@code url} names, {@code {current-user}} standing for the initiator's bucket.
     *
     * @throws IllegalArgumentException when {@code url} is not a declarable target
     */
    public static ResourceDescriptor resolveTarget(String url, @Nullable AuthBucket initiator, EncryptionService encryption) {
        String[] segments = checkTarget(url);
        if (initiator == null && isPlaceholder(segments[1])) {
            throw new IllegalArgumentException("the initiator has no bucket for " + CURRENT_USER_PLACEHOLDER);
        }
        return parseTarget(() -> isPlaceholder(segments[1])
                ? ResourceDescriptorFactory.fromEncoded(ResourceTypes.of(UrlUtil.tryDecodePath(segments[0])),
                        initiator.getUserBucket(), initiator.getUserBucketLocation(), stripTypeAndBucket(url, segments))
                : ResourceDescriptorFactory.fromAnyUrl(url, encryption));
    }

    /**
     * The write-side rules, also applied first on the read side. The bucket is opaque at write time — whose it is,
     * and whether it is reachable, is a request-time question — so it is parsed as an ordinary element under public,
     * which still puts it through the factory's decoding and name rules.
     */
    private static String[] checkTarget(String url) {
        String[] segments = url.split(ResourceDescriptor.PATH_SEPARATOR, -1);
        for (int i = 2; i < segments.length; i++) {
            if (isPlaceholder(segments[i])) {
                throw new IllegalArgumentException("the " + CURRENT_USER_PLACEHOLDER
                        + " placeholder is valid only as the bucket segment (the second segment)");
            }
        }
        String type = UrlUtil.tryDecodePath(segments[0]);
        if ("users".equals(type)) {
            throw new IllegalArgumentException("personal targets are declared as {type}/" + CURRENT_USER_PLACEHOLDER
                    + "/…, not as a concrete users/… url");
        }
        if (!isDeclarable(type)) {
            throw new IllegalArgumentException("target must start with a declarable resource type (" + DECLARABLE_TYPES_LIST + ")");
        }
        if (segments.length < 3) {
            throw new IllegalArgumentException(
                    "target must address a folder or resource within a bucket ({type}/{bucket}/…), not the type root");
        }
        if (url.contains("//")) {
            throw new IllegalArgumentException("target must not contain empty segments");
        }
        String bucketElement = isPlaceholder(segments[1]) ? "" : segments[1] + ResourceDescriptor.PATH_SEPARATOR;
        // factory validates segment structure (names, encoding) but not ownership; a placeholder bucket is opaque
        // at write time, so the url is re-parsed under the public bucket for the structural checks only
        parseTarget(() -> ResourceDescriptorFactory.fromAnyUrl(fakePublicUrl(segments[0], bucketElement,
                stripTypeAndBucket(url, segments)), null));
        return segments;
    }

    private static String fakePublicUrl(String type, String bucketElement, String rest) {
        return type + ResourceDescriptor.PATH_SEPARATOR + ResourceDescriptor.PUBLIC_LOCATION + bucketElement + rest;
    }

    /** Runs the factory call; its failure is reported as not a valid url. */
    private static ResourceDescriptor parseTarget(Supplier<ResourceDescriptor> factoryCall) {
        ResourceDescriptor target;
        try {
            target = factoryCall.get();
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("target is not a valid resource url", e);
        } catch (RuntimeException e) {
            // UrlUtil.decodePath wraps a malformed URI this way; anything else is a defect, not bad input
            if (e.getCause() instanceof URISyntaxException) {
                throw new IllegalArgumentException("target is not a valid resource url", e);
            }
            throw e;
        }
        rejectWildcards(target);
        return target;
    }

    private static void rejectWildcards(ResourceDescriptor target) {
        List<String> elements = new ArrayList<>(target.getParentFolders());
        if (target.getName() != null) {
            elements.add(target.getName());
        }
        for (String element : elements) {
            if (element.contains("*")) {
                throw new IllegalArgumentException("wildcards are not allowed");
            }
        }
    }

    private static boolean isDeclarable(String type) {
        return DECLARABLE_GROUPS.contains(type);
    }

    private static boolean isPlaceholder(String segment) {
        return CURRENT_USER_PLACEHOLDER.equals(UrlUtil.tryDecodePath(segment));
    }

    private static String stripTypeAndBucket(String url, String[] segments) {
        return url.substring(segments[0].length() + segments[1].length() + 2);
    }

    /** The entry's {@code target.url}; null when the entry, its target or the url is missing or empty. */
    @Nullable
    public static String readTargetUrl(@Nullable ResourceDependency dependency) {
        if (dependency == null || dependency.getTarget() == null || dependency.getTarget().getUrl() == null) {
            return null;
        }
        String url = dependency.getTarget().getUrl();
        return url.isEmpty() ? null : url;
    }
}
