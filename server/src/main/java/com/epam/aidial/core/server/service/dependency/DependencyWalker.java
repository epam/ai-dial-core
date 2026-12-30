package com.epam.aidial.core.server.service.dependency;

import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.Router;
import com.epam.aidial.core.server.alias.StoredAliases;
import com.epam.aidial.core.server.config.ConfigState;
import com.epam.aidial.core.server.config.InvalidEntityRecord;
import com.epam.aidial.core.server.config.MergedConfigStore;
import com.epam.aidial.core.server.data.folder.FolderResourceMarker;
import com.epam.aidial.core.server.security.EncryptionService;
import com.epam.aidial.core.server.service.ApplicationSchemaService;
import com.epam.aidial.core.server.service.CatalogSchemaService;
import com.epam.aidial.core.server.service.config.ConfigEntityCodec;
import com.epam.aidial.core.server.service.dependency.DependencyTypePolicy.Content;
import com.epam.aidial.core.server.service.dependency.DiscoveredEdge.EdgeStatus;
import com.epam.aidial.core.server.service.resource.ComplexResourceService;
import com.epam.aidial.core.server.validation.CollectionIssue;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.event.Level;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import javax.annotation.Nullable;

/**
 * Builds the graph of what the selected roots reach through references. The graph is explored once for all roots, keeping only identities and
 * references with their pointers, never a body; the answer is then built from those references, with no read.
 *
 * <p>The {@link DependencyAccessPolicy} decides, once per level, which targets may be listed; the others are left out without a trace, and so
 * is every edge to them. A folder is the exception: the policy only says whether it is a candidate, and it is never read, authorized or
 * looked up; it is named only by a body that the caller may read, as {@link DependencyAccessPolicy#isBodyReadable} says. A reference that is not
 * followed is one log record with the resource key, the pointer and a reason, never the value, at DEBUG when the holder is in a user bucket. The
 * instance holds no state of a walk.
 */
@Slf4j
public final class DependencyWalker {

    private final Supplier<ConfigState> snapshotSource;
    private final ResourceService resourceService;
    private final ApplicationSchemaService applicationSchemaService;
    private final CatalogSchemaService catalogSchemaService;
    private final EncryptionService encryptionService;
    private final ComplexResourceService complexResourceService;
    private final int maxResources;
    private final int maxReferences;

    /**
     * @param snapshotSource what a walk resolves every name against, read once per walk
     * @param settings       {@code maxResources}: the most distinct resources that the roots may reach, the roots included and whether or not a
     *                       resource exists or may be read; {@code maxReferences}: the most references that the resources of a walk may hold
     */
    public DependencyWalker(Supplier<ConfigState> snapshotSource, ResourceService resourceService,
                            ApplicationSchemaService applicationSchemaService, CatalogSchemaService catalogSchemaService,
                            EncryptionService encryptionService, ComplexResourceService complexResourceService, DependencyListSettings settings) {
        this.snapshotSource = snapshotSource;
        this.resourceService = resourceService;
        this.applicationSchemaService = applicationSchemaService;
        this.catalogSchemaService = catalogSchemaService;
        this.encryptionService = encryptionService;
        this.complexResourceService = complexResourceService;
        this.maxResources = settings.maxResources();
        this.maxReferences = settings.maxReferences();
    }

    private boolean isStored(ResourceDescriptor descriptor) {
        if (FileConfigEntities.isFile(descriptor)) {
            return true;
        }
        if (DependencyTypePolicy.resolveType(descriptor) == ResourceTypes.SKILL) {
            FolderResourceMarker marker = complexResourceService.getMarker(descriptor);
            return marker != null && marker.getCurrentVersion() != null && marker.getFileMetadata() != null && !marker.getFileMetadata().isEmpty();
        }
        return resourceService.hasResource(descriptor);
    }

    /**
     * It blocks: call it from a worker thread.
     *
     * @param roots the roots that the policy accepted; the same root named twice is walked once
     * @throws HttpException {@code 404} if a root does not exist
     */
    public DependencyGraphResponse walk(List<ResourceDescriptor> roots, DependencyAccessPolicy policy) {
        List<ResourceDescriptor> distinctRoots = List.copyOf(new LinkedHashSet<>(roots));
        ConfigState configuration = snapshotSource.get();
        DeploymentEdgeDiscovery discovery = new DeploymentEdgeDiscovery(configuration, applicationSchemaService,
                catalogSchemaService, encryptionService, policy::isSupported);
        long begun = System.nanoTime();
        Exploration exploration = new Exploration(discovery, configuration, policy);
        DependencyGraphResponse response = exploration.run(distinctRoots);
        log.info("Dependency list: roots={}, resources={}, edges={}, duration={}ms", distinctRoots.size(), response.nodes().size(),
                response.edges().size(), (System.nanoTime() - begun) / 1_000_000);
        return response;
    }

    private record Referrer(ResourceDescriptor resource, String pointer) {
    }

    /** A pointer as a log argument: it is rendered for the log only when the record is written. */
    private record LoggedPointer(String pointer) {
    }

    /** The stored body of a resource cannot be bound to its type; the message names the resource and holds no value of the body. */
    private static final class UnboundBodyException extends IllegalStateException {
        private UnboundBodyException(String key) {
            super("A stored body cannot be bound to its type (resource=" + key + ")");
        }
    }

    private final class Exploration {
        private final DeploymentEdgeDiscovery discovery;
        /** What discovery resolved against; the policy decides on the same publication. */
        private final ConfigState configuration;
        private final DependencyAccessPolicy policy;
        /**
         * The resources that exist and were examined, in the order reached (the roots first), each with the resources it refers to and the
         * pointers of the references that name each, in the order its references were found. A folder is recorded when it is found, with no
         * references, though it was neither examined nor authorized.
         */
        private final Map<ResourceDescriptor, Map<ResourceDescriptor, List<String>>> references = new LinkedHashMap<>();
        /** The roots and every target met so far, listed by the policy or not: each is examined, or refused, once. */
        private final Set<ResourceDescriptor> seen = new HashSet<>();
        /** The first reference that led to each target, for the log of a target that does not exist. */
        private final Map<ResourceDescriptor, Referrer> referrers = new HashMap<>();
        /** The references of the resources examined so far, as discovery found them, whether or not they are followed. */
        private long referenceCount;

        private Exploration(DeploymentEdgeDiscovery discovery, ConfigState configuration, DependencyAccessPolicy policy) {
            this.discovery = discovery;
            this.configuration = configuration;
            this.policy = policy;
        }

        private DependencyGraphResponse run(List<ResourceDescriptor> roots) {
            seen.addAll(roots);
            checkLimit();
            List<ResourceDescriptor> level = roots;
            boolean isRootLevel = true;
            while (!level.isEmpty()) {
                Set<ResourceDescriptor> fresh = new LinkedHashSet<>();
                for (ResourceDescriptor descriptor : level) {
                    Map<ResourceDescriptor, List<String>> pointersByTarget = examine(descriptor, isRootLevel);
                    if (pointersByTarget == null) {
                        continue;
                    }
                    references.put(descriptor, pointersByTarget);
                    for (ResourceDescriptor target : pointersByTarget.keySet()) {
                        if (!seen.add(target)) {
                            continue;
                        }
                        if (target.isFolder()) {
                            // terminal: not read, not authorized and not queued; the policy only decided, as it found the reference, that it is a candidate
                            references.put(target, Map.of());
                        } else {
                            fresh.add(target);
                        }
                    }
                    checkLimit();
                }
                Set<ResourceDescriptor> listed = fresh.isEmpty() ? Set.of() : policy.selectListable(fresh, configuration);
                level = fresh.stream().filter(listed::contains).toList();
                isRootLevel = false;
            }
            return buildAnswer(roots);
        }

        /** Refuses a walk over the limit of references; {@code pending} are references that a resource declares and that are not counted yet. */
        private void checkReferences(int pending) {
            if (referenceCount + pending > maxReferences) {
                throw new HttpException(HttpStatus.BAD_REQUEST, "The request holds more than " + maxReferences + " references");
            }
        }

        private static int countEntries(@Nullable List<?> list) {
            return list == null ? 0 : list.size();
        }

        /** Refuses a walk that has met more distinct resources than the limit, before any resource that it names is read, checked or authorized. */
        private void checkLimit() {
            if (seen.size() > maxResources) {
                throw new HttpException(HttpStatus.BAD_REQUEST, "The request reaches more than " + maxResources + " resources");
            }
        }

        /**
         * @return the targets that the references of the resource name, each with the pointers of the references that name it, or {@code null}
         *         for a dependency that does not exist
         * @throws HttpException {@code 404} if a root does not exist, {@code 500} if the stored body of a root cannot be bound
         */
        @Nullable
        private Map<ResourceDescriptor, List<String>> examine(ResourceDescriptor descriptor, boolean isRoot) {
            Map<ResourceDescriptor, List<String>> pointersByTarget;
            try {
                pointersByTarget = !isRoot && isSkipped(descriptor) ? null : readTargets(descriptor);
            } catch (UnboundBodyException e) {
                if (isRoot) {
                    logFinding(Level.WARN, descriptor, "Dependency list: the request fails because the stored body of {} cannot be bound to its type");
                    throw new HttpException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to build the dependency list");
                }
                logFinding(Level.WARN, descriptor, "Dependency list: the references of {} are not read: the stored body cannot be bound");
                return Map.of();
            }
            if (pointersByTarget == null) {
                if (isRoot) {
                    throw new HttpException(HttpStatus.NOT_FOUND, "A selected resource does not exist");
                }
                logMissing(descriptor);
            }
            return pointersByTarget;
        }

        /**
         * A platform blob that the merged configuration skipped as invalid is treated as missing, as by its short name: not read, not listed. The
         * skip is recorded under the path of the blob when its body does not parse, and under the short name when a later check refuses the
         * entity, so a blob in a folder is looked up under both, as {@code ShortNameResolver} does.
         */
        private boolean isSkipped(ResourceDescriptor descriptor) {
            if (!ResourceDescriptor.PLATFORM_LOCATION.equals(descriptor.getBucketLocation())) {
                return false;
            }
            ResourceTypes type = DependencyTypePolicy.resolveType(descriptor);
            Map<String, InvalidEntityRecord> invalidOfType = configuration.invalidEntities().getOrDefault(type, Map.of());
            return invalidOfType.containsKey(MergedConfigStore.canonicalId(descriptor))
                    || invalidOfType.containsKey(MergedConfigStore.canonicalId(type, ResourceDescriptor.PLATFORM_BUCKET, descriptor.getName()));
        }

        /**
         * @return the targets of the references of the resource with their pointers, or {@code null} if the resource does not exist
         */
        @Nullable
        private Map<ResourceDescriptor, List<String>> readTargets(ResourceDescriptor descriptor) {
            Content content = DependencyTypePolicy.resolveContent(DependencyTypePolicy.resolveType(descriptor));
            if (content == Content.EXAMINED) {
                Deployment entity = loadDeployment(descriptor);
                return entity == null ? null : listTargets(descriptor, entity);
            }
            return isStored(descriptor) ? Map.of() : null;
        }

        @Nullable
        private Deployment loadDeployment(ResourceDescriptor descriptor) {
            if (FileConfigEntities.isFile(descriptor)) {
                return FileConfigEntities.findDeployment(configuration.fileConfig(), descriptor);
            }
            String text = resourceService.getResource(descriptor);
            if (text == null) {
                return null;
            }
            if (DependencyTypePolicy.resolveType(descriptor) == ResourceTypes.ALIAS && ResourceDescriptor.PUBLIC_LOCATION.equals(descriptor.getBucketLocation())) {
                // a public alias that breaks the rules of a stored alias is ignored at run time, so it does not exist for the walk; a platform
                // alias is read like any entity of the configuration, which accepts what a stored alias may not (a target in a user bucket)
                return StoredAliases.parse(text, true).alias();
            }
            return bindStored(descriptor, text);
        }

        /** The targets that the references name, in the order they were found, each with the pointers of the references that name it. */
        private Map<ResourceDescriptor, List<String>> listTargets(ResourceDescriptor descriptor, Deployment entity) {
            // the declared lists are counted before a reference is classified, so a body with a huge list costs no more than reading it
            if (!(entity instanceof Alias)) {
                checkReferences(countEntries(entity.getInterceptors()) + countEntries(entity.getDependencies())
                        + (entity instanceof Router router ? countEntries(router.getResourceDependencies()) : 0));
            }
            DiscoveryResult found = discovery.discover(entity);
            referenceCount += found.edges().size();
            checkReferences(0);
            for (CollectionIssue issue : found.issues()) {
                logFinding(Level.WARN, descriptor, "Dependency list: the references of {} may be incomplete: {} at {}",
                        DependencyResourceNames.formatReason(issue.kind()), new LoggedPointer(issue.pointer()));
            }
            Map<ResourceDescriptor, List<String>> pointersByTarget = new LinkedHashMap<>();
            boolean isBodyReadable = policy.isBodyReadable(descriptor);
            for (DiscoveredEdge edge : found.edges()) {
                if (edge.status() != null) {
                    recordNotFollowed(descriptor, edge.pointer(), edge.status());
                    continue;
                }
                if (edge.target().isFolder() && !isBodyReadable) {
                    // the URL of the folder is a value of a body that the caller may not read; the reference is valid, so it is no finding
                    continue;
                }
                List<String> pointers = pointersByTarget.computeIfAbsent(edge.target(), target -> new ArrayList<>());
                if (pointers.isEmpty()) {
                    referrers.putIfAbsent(edge.target(), new Referrer(descriptor, edge.pointer()));
                }
                pointers.add(edge.pointer());
            }
            return pointersByTarget;
        }

        /**
         * Binds the stored body to the entity of its type. The exception names the resource only: no cause is kept, because the message of
         * the parser or of the binder can quote a value of the body.
         *
         * @throws UnboundBodyException if the body is not an object of that type
         */
        private Deployment bindStored(ResourceDescriptor descriptor, String text) {
            try {
                JsonNode tree = ConfigEntityCodec.BLOB_MAPPER.readTree(text);
                if (tree.isObject()) {
                    return ConfigEntityCodec.treeToEntity(tree, DependencyTypePolicy.resolveEntityClass(DependencyTypePolicy.resolveType(descriptor)));
                }
            } catch (JsonProcessingException | IllegalArgumentException e) {
                // falls through to the refusal below, without the cause
            }
            throw new UnboundBodyException(DependencyResourceNames.buildKey(descriptor));
        }

        /** Every target that is not a root was named by a reference that was recorded when it was found. */
        private void logMissing(ResourceDescriptor descriptor) {
            Referrer referrer = referrers.get(descriptor);
            logFinding(Level.WARN, referrer.resource(), "Dependency list: a reference is not followed: resource={} pointer={} reason={}",
                    new LoggedPointer(referrer.pointer()), DependencyResourceNames.formatReason(EdgeStatus.MISSING));
        }

        private void recordNotFollowed(ResourceDescriptor from, String pointer, EdgeStatus status) {
            // an external URL is not a resource of the system, so it is not a finding
            Level operatorLevel = status == EdgeStatus.EXTERNAL ? Level.INFO : Level.WARN;
            logFinding(operatorLevel, from, "Dependency list: a reference is not followed: resource={} pointer={} reason={}",
                    new LoggedPointer(pointer), DependencyResourceNames.formatReason(status));
        }

        /**
         * Logs a finding about a resource at {@code operatorLevel}, or at DEBUG when the resource lies in a user bucket: its references are
         * the user's to fix, so a call must not make the operator read them. The key of the resource is the first argument of the message, and
         * it is built only when the record is written.
         */
        private void logFinding(Level operatorLevel, ResourceDescriptor resource, String format, Object... arguments) {
            boolean isUserResource = DependencyResourceNames.PRIVATE.equals(DependencyResourceNames.resolveOrigin(resource));
            Level level = isUserResource ? Level.DEBUG : operatorLevel;
            if (!log.isEnabledForLevel(level)) {
                return;
            }
            Object[] withKey = new Object[arguments.length + 1];
            withKey[0] = DependencyResourceNames.buildKey(resource);
            for (int i = 0; i < arguments.length; i++) {
                withKey[i + 1] = arguments[i] instanceof LoggedPointer logged ? DependencyResourceNames.formatPointer(logged.pointer()) : arguments[i];
            }
            log.atLevel(level).log(format, withKey);
        }

        /**
         * The nodes are the examined resources in the order reached, so the roots come first, and the folders that they name, each right after the
         * first resource that names it. An edge is kept when its target is a node, which leaves out what is missing, skipped or not listed by the
         * policy, as it never was examined. The sources go in the order of the nodes, so sorting the edges of one source by target gives the order
         * of the answer.
         */
        private DependencyGraphResponse buildAnswer(List<ResourceDescriptor> roots) {
            Map<ResourceDescriptor, Integer> idByDescriptor = new HashMap<>();
            List<DependencyNode> nodes = new ArrayList<>();
            for (ResourceDescriptor descriptor : references.keySet()) {
                idByDescriptor.put(descriptor, nodes.size());
                nodes.add(toNode(nodes.size(), descriptor));
            }
            List<DependencyEdge> edges = new ArrayList<>();
            for (Map.Entry<ResourceDescriptor, Map<ResourceDescriptor, List<String>>> source : references.entrySet()) {
                int from = idByDescriptor.get(source.getKey());
                List<DependencyEdge> edgesOfSource = new ArrayList<>();
                for (Map.Entry<ResourceDescriptor, List<String>> target : source.getValue().entrySet()) {
                    Integer to = idByDescriptor.get(target.getKey());
                    if (to != null) {
                        edgesOfSource.add(new DependencyEdge(from, to, target.getValue().stream().sorted().toList()));
                    }
                }
                edgesOfSource.sort(Comparator.comparingInt(DependencyEdge::to));
                edges.addAll(edgesOfSource);
            }
            return new DependencyGraphResponse(roots.stream().map(idByDescriptor::get).toList(), List.copyOf(nodes), List.copyOf(edges));
        }

        private DependencyNode toNode(int id, ResourceDescriptor descriptor) {
            String type = DependencyTypePolicy.resolveTypeName(DependencyTypePolicy.resolveType(descriptor));
            String url = FileConfigEntities.isFile(descriptor) ? null : descriptor.getUrl();
            return new DependencyNode(id, type, url, descriptor.getName(), DependencyResourceNames.resolveOrigin(descriptor));
        }
    }
}
