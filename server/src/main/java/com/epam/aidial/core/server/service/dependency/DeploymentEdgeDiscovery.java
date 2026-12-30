package com.epam.aidial.core.server.service.dependency;

import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.ResourceDependency;
import com.epam.aidial.core.config.Router;
import com.epam.aidial.core.server.alias.AliasTargets;
import com.epam.aidial.core.server.config.ConfigState;
import com.epam.aidial.core.server.security.EncryptionService;
import com.epam.aidial.core.server.service.ApplicationSchemaService;
import com.epam.aidial.core.server.service.CatalogSchemaService;
import com.epam.aidial.core.server.service.ReferenceSchema;
import com.epam.aidial.core.server.service.dependency.DiscoveredEdge.EdgeStatus;
import com.epam.aidial.core.server.service.dependency.ReferenceClassifier.ClassifiedReference;
import com.epam.aidial.core.server.service.dependency.ReferenceClassifier.ReferenceForm;
import com.epam.aidial.core.server.service.dependency.SchemaReferenceResolver.SchemaResolution;
import com.epam.aidial.core.server.service.dependency.ShortNameResolution.Origin;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.server.validation.CollectionIssue;
import com.epam.aidial.core.server.validation.CollectionIssueKind;
import com.epam.aidial.core.server.validation.MarkerCollection;
import com.epam.aidial.core.server.validation.MarkerCollection.MarkerReference;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import javax.annotation.Nullable;

/**
 * Discovers the outgoing references of one Deployment and classifies each, without reading a body, authorizing or checking that a URL-form
 * target exists. Short names go through the resolver, so one walk looks every name up in one generation.
 *
 * <p>Covered: {@code interceptors}, {@code dependencies}, {@code icon_url}, {@code catalog_schema_id}, the markers of {@code catalog_properties}
 * and, for an Application or a Router, its application type schema id and the markers of {@code application_properties}. A Router's
 * {@code resource_dependencies} are delegated links, and each names its target by type and name. An Alias has the references of its
 * {@code target.path} and its {@code icon_url} and no other: the other fields of a Deployment do not apply to it. A schema that cannot be evaluated
 * is still a candidate and is reported as an issue.
 */
final class DeploymentEdgeDiscovery {

    private static final String CATALOG_PROPERTIES_POINTER = "/catalog_properties";
    private static final String APPLICATION_PROPERTIES_POINTER = "/application_properties";
    /** The types that a delegated link of a Router may target in {@code platform/} and that the walk follows. */
    private static final Set<ResourceTypes> LINK_TYPES = Set.of(ResourceTypes.MODEL, ResourceTypes.APPLICATION, ResourceTypes.ROUTER, ResourceTypes.ALIAS);

    private final Config snapshotConfig;
    private final ShortNameResolver resolver;
    private final SchemaReferenceResolver schemaResolver;
    private final ApplicationSchemaService schemaService;
    private final CatalogSchemaService catalogSchemaService;
    private final EncryptionService encryptionService;
    private final Predicate<ResourceDescriptor> supportsTarget;
    // one build per schema id: it can download the document of the runner, and many Applications share one schema
    private final Map<URI, ReferenceSchema> builtSchemas = new HashMap<>();
    // the same for the catalog schemas, which Deployments of every kind share
    private final Map<URI, ReferenceSchema> builtCatalogSchemas = new HashMap<>();

    /**
     * @param snapshot       the configuration that all lookups read, so that one walk sees one generation
     * @param supportsTarget whether a reference to a resource in a location is a candidate at all, which the access policy decides
     */
    DeploymentEdgeDiscovery(ConfigState snapshot, ApplicationSchemaService schemaService,
                            CatalogSchemaService catalogSchemaService, EncryptionService encryptionService,
                            Predicate<ResourceDescriptor> supportsTarget) {
        this.snapshotConfig = snapshot.config();
        this.resolver = new ShortNameResolver(snapshot);
        this.schemaResolver = new SchemaReferenceResolver(snapshot);
        this.schemaService = schemaService;
        this.catalogSchemaService = catalogSchemaService;
        this.encryptionService = encryptionService;
        this.supportsTarget = supportsTarget;
    }

    /**
     * @param deployment only read, never changed
     */
    DiscoveryResult discover(Deployment deployment) {
        if (deployment instanceof Alias alias) {
            return discoverAlias(alias);
        }
        URI typeSchemaId = null;
        Map<String, Object> typeProperties = null;
        if (deployment instanceof Application application) {
            typeSchemaId = application.getApplicationTypeSchemaId();
            typeProperties = application.getApplicationProperties();
        } else if (deployment instanceof Router router) {
            typeSchemaId = router.getApplicationTypeSchemaId();
            typeProperties = router.getApplicationProperties();
        }
        MarkerCollection markers = collectMarkers(typeSchemaId, typeProperties, builtSchemas, schemaService::buildReferenceSchema);
        MarkerCollection catalogMarkers = collectMarkers(deployment.getCatalogSchemaId(), deployment.getCatalogProperties(), builtCatalogSchemas,
                catalogSchemaService::buildReferenceSchema);

        List<DiscoveredEdge> edges = new ArrayList<>();
        List<CollectionIssue> issues = new ArrayList<>();
        if (typeSchemaId != null) {
            addSchemaEdge(edges, issues, "/application_type_schema_id", ResourceTypes.APP_TYPE_SCHEMA, typeSchemaId, markers);
        }
        List<String> interceptors = deployment.getInterceptors();
        for (int i = 0; interceptors != null && i < interceptors.size(); i++) {
            edges.add(classifyInterceptor("/interceptors/" + i, interceptors.get(i)));
        }
        List<String> dependencies = deployment.getDependencies();
        for (int i = 0; dependencies != null && i < dependencies.size(); i++) {
            edges.add(classifyValue("/dependencies/" + i, dependencies.get(i), false));
        }
        List<ResourceDependency> links = deployment instanceof Router router ? router.getResourceDependencies() : null;
        for (int i = 0; links != null && i < links.size(); i++) {
            // only a delegated link is a reference of the Router; a stored body is not validated, so another entry may be there
            if (links.get(i) != null && links.get(i).isDelegate()) {
                edges.add(classifyLink("/resource_dependencies/" + i + "/target/url", links.get(i)));
            }
        }
        if (deployment.getCatalogSchemaId() != null) {
            addSchemaEdge(edges, issues, "/catalog_schema_id", ResourceTypes.CATALOG_SCHEMA, deployment.getCatalogSchemaId(), catalogMarkers);
        }
        if (deployment.getIconUrl() != null && !deployment.getIconUrl().isBlank()) {
            edges.add(classifyIcon(deployment.getIconUrl()));
        }

        addMarkerEdges(edges, markers, APPLICATION_PROPERTIES_POINTER);
        addMarkerEdges(edges, catalogMarkers, CATALOG_PROPERTIES_POINTER);
        addIssues(issues, markers, APPLICATION_PROPERTIES_POINTER);
        addIssues(issues, catalogMarkers, CATALOG_PROPERTIES_POINTER);
        return new DiscoveryResult(List.copyOf(edges), List.copyOf(issues));
    }

    /**
     * Without properties there is nothing to mark, so the schema is not built; a schema is built once per walk, whatever the number of
     * Deployments that share it.
     *
     * @param referenceSchemasById the schemas of one kind already built in this walk; this method adds the ones it builds
     * @param builder              builds the schema of the kind from the configuration of the snapshot
     */
    private MarkerCollection collectMarkers(@Nullable URI schemaId, @Nullable Map<String, Object> properties,
                                            Map<URI, ReferenceSchema> referenceSchemasById,
                                            BiFunction<URI, Config, ReferenceSchema> builder) {
        if (schemaId == null || properties == null || properties.isEmpty()) {
            return MarkerCollection.EMPTY;
        }
        ReferenceSchema built = referenceSchemasById.computeIfAbsent(schemaId, key -> builder.apply(key, snapshotConfig));
        if (built.issue() != null) {
            return MarkerCollection.ofIssue(built.issue());
        }
        return MarkerCollection.collect(built.schema(), properties);
    }

    private static void addIssues(List<CollectionIssue> issues, MarkerCollection collection, String basePointer) {
        for (CollectionIssue issue : collection.issues()) {
            if (issue.kind() == CollectionIssueKind.INSTANCE_INVALID) {
                issues.add(new CollectionIssue(issue.kind(), basePointer + issue.pointer()));
            }
        }
    }

    private void addMarkerEdges(List<DiscoveredEdge> edges, MarkerCollection collection, String basePointer) {
        for (MarkerReference reference : collection.references()) {
            edges.add(classifyValue(basePointer + reference.pointer(), reference.value(), true));
        }
    }

    /**
     * A schema that exists is a candidate whether or not it can be evaluated: it does not depend on itself. One that cannot be evaluated is
     * an issue, because the references under its markers may have been missed.
     */
    private void addSchemaEdge(List<DiscoveredEdge> edges, List<CollectionIssue> issues, String pointer, ResourceTypes type, URI schemaId,
                               MarkerCollection collection) {
        DiscoveredEdge edge = classifySchema(pointer, type, schemaId);
        edges.add(edge);
        boolean isUnavailable = collection.issues().stream().anyMatch(issue -> issue.kind() == CollectionIssueKind.SCHEMA_UNAVAILABLE);
        if (edge.status() == null && isUnavailable) {
            issues.add(new CollectionIssue(CollectionIssueKind.SCHEMA_UNAVAILABLE, pointer));
        }
    }

    private DiscoveredEdge classifySchema(String pointer, ResourceTypes type, URI schemaId) {
        SchemaResolution resolution = schemaResolver.resolve(type, schemaId.toString());
        ResourceDescriptor descriptor = resolution.origin() == Origin.FILE ? FileConfigEntities.newSchemaDescriptor(type, schemaId.toString())
                : resolution.descriptor();
        return switch (resolution.outcome()) {
            case FOUND -> new DiscoveredEdge(pointer, null, descriptor);
            case SKIPPED, NOT_FOUND -> new DiscoveredEdge(pointer, EdgeStatus.MISSING, null);
            case ORIGIN_UNKNOWN -> new DiscoveredEdge(pointer, EdgeStatus.ORIGIN_UNKNOWN, null);
        };
    }

    private DiscoveredEdge classifyInterceptor(String pointer, String value) {
        if (value == null || value.isBlank() || value.indexOf('/') >= 0) {
            return new DiscoveredEdge(pointer, EdgeStatus.MISSING, null);
        }
        return classifyResolution(pointer, resolver.resolveInterceptor(value), EdgeStatus.MISSING);
    }

    private DiscoveredEdge classifyValue(String pointer, String value, boolean isMarked) {
        ClassifiedReference reference = ReferenceClassifier.classify(value, encryptionService);
        EdgeStatus unresolved = isMarked ? EdgeStatus.UNRESOLVED_SHORT_NAME : EdgeStatus.MISSING;
        return switch (reference.form()) {
            case EXTERNAL_URL -> new DiscoveredEdge(pointer, EdgeStatus.EXTERNAL, null);
            case RESOURCE_URL -> classifyDescriptor(pointer, reference.descriptor());
            case SHORT_NAME -> classifyResolution(pointer, resolver.resolve(value), unresolved);
            case MALFORMED -> new DiscoveredEdge(pointer, unresolved, null);
        };
    }

    private DiscoveryResult discoverAlias(Alias alias) {
        List<DiscoveredEdge> edges = new ArrayList<>();
        edges.add(classifyAliasTarget("/target/path", alias.getTarget() == null ? null : alias.getTarget().getPath()));
        if (alias.getIconUrl() != null && !alias.getIconUrl().isBlank()) {
            edges.add(classifyIcon(alias.getIconUrl()));
        }
        return new DiscoveryResult(List.copyOf(edges), List.of());
    }

    /**
     * A path of a deployment of the configuration, {@code <type>/<name>}, is found by its type and name; a path of a stored Application or ToolSet is
     * classified as a URL. A path of another form is not followed, which also keeps a stored alias that targets an alias out of the walk.
     */
    private DiscoveredEdge classifyAliasTarget(String pointer, @Nullable String path) {
        if (path == null || path.isBlank()) {
            return new DiscoveredEdge(pointer, EdgeStatus.MISSING, null);
        }
        AliasTargets.TargetRef deployment = AliasTargets.parse(path);
        if (deployment != null) {
            return classifyResolution(pointer, resolver.resolve(deployment.type(), deployment.name()), EdgeStatus.MISSING);
        }
        boolean isResource = AliasTargets.isResourcePath(path) && (path.startsWith("applications/") || path.startsWith("toolsets/"));
        ClassifiedReference reference = isResource ? ReferenceClassifier.classify(path, encryptionService) : null;
        if (reference == null || reference.form() != ReferenceForm.RESOURCE_URL) {
            return new DiscoveredEdge(pointer, EdgeStatus.UNSUPPORTED, null);
        }
        // an alias calls an Application or a ToolSet, never a folder
        return reference.descriptor().isFolder() ? new DiscoveredEdge(pointer, EdgeStatus.UNSUPPORTED, reference.descriptor())
                : classifyDescriptor(pointer, reference.descriptor());
    }

    /**
     * A delegated link names a deployment of the configuration as {@code <type>/platform/<name>}, which is a stored blob or an entity that only the
     * file configuration defines, so a Model, an Application, a Router or an Alias is found by its type and name and not as the stored resource that
     * the URL would name; a public alias is a stored resource and is a URL. Any other URL, a path below a folder included, is not followed: the
     * configuration allows no other link, and a stored Router is not checked as the configuration is, so the name must not be taken from the last
     * segment of a longer path.
     */
    private DiscoveredEdge classifyLink(String pointer, ResourceDependency link) {
        String url = link.getTarget() == null ? null : link.getTarget().getUrl();
        if (url == null || url.isBlank()) {
            return new DiscoveredEdge(pointer, EdgeStatus.MISSING, null);
        }
        ClassifiedReference reference = ReferenceClassifier.classify(url, encryptionService);
        return switch (reference.form()) {
            case EXTERNAL_URL -> new DiscoveredEdge(pointer, EdgeStatus.EXTERNAL, null);
            case RESOURCE_URL -> classifyLinkTarget(pointer, reference.descriptor());
            case SHORT_NAME, MALFORMED -> new DiscoveredEdge(pointer, EdgeStatus.UNSUPPORTED, null);
        };
    }

    private DiscoveredEdge classifyLinkTarget(String pointer, ResourceDescriptor descriptor) {
        ResourceTypes type = (ResourceTypes) descriptor.getType();
        boolean isOneDeployment = !descriptor.isFolder() && descriptor.getParentPath() == null;
        boolean isConfigurationDeployment = LINK_TYPES.contains(type) && isOneDeployment
                && ResourceDescriptor.PLATFORM_LOCATION.equals(descriptor.getBucketLocation());
        if (type == ResourceTypes.ALIAS && isOneDeployment && ResourceDescriptor.PUBLIC_LOCATION.equals(descriptor.getBucketLocation())) {
            return classifyDescriptor(pointer, descriptor);
        }
        if (!isConfigurationDeployment) {
            return new DiscoveredEdge(pointer, EdgeStatus.UNSUPPORTED, descriptor);
        }
        // unlike a URL, a target found by name does not pass the access policy's isSupported: selectListable decides whether it is listed, as for a short name
        return classifyResolution(pointer, resolver.resolve(type, descriptor.getName()), EdgeStatus.MISSING);
    }

    /** {@code icon_url} is a fixed field: a file of the platform is a file edge, an absolute URL is external, a folder is unsupported, anything else is malformed. */
    private DiscoveredEdge classifyIcon(String value) {
        ClassifiedReference reference = ReferenceClassifier.classify(value, encryptionService);
        if (reference.form() == ReferenceForm.EXTERNAL_URL) {
            return new DiscoveredEdge("/icon_url", EdgeStatus.EXTERNAL, null);
        }
        if (reference.form() == ReferenceForm.RESOURCE_URL && reference.descriptor().getType() == ResourceTypes.FILE) {
            ResourceDescriptor icon = reference.descriptor();
            // an icon is a file: a folder there is unsupported, whatever the policy says of a folder elsewhere
            return icon.isFolder() ? new DiscoveredEdge("/icon_url", EdgeStatus.UNSUPPORTED, icon) : classifyDescriptor("/icon_url", icon);
        }
        return new DiscoveredEdge("/icon_url", EdgeStatus.MISSING, null);
    }

    private DiscoveredEdge classifyDescriptor(String pointer, ResourceDescriptor descriptor) {
        return new DiscoveredEdge(pointer, supportsTarget.test(descriptor) ? null : EdgeStatus.UNSUPPORTED, descriptor);
    }

    private DiscoveredEdge classifyResolution(String pointer, ShortNameResolution resolution, EdgeStatus statusWhenNothingHoldsTheName) {
        return switch (resolution.outcome()) {
            case FOUND -> new DiscoveredEdge(pointer, null,
                    resolution.origin() == Origin.PLATFORM ? resolvePlatformTarget(resolution) : resolveFileTarget(resolution));
            case SKIPPED -> new DiscoveredEdge(pointer, EdgeStatus.MISSING, null);
            case NOT_FOUND -> new DiscoveredEdge(pointer, statusWhenNothingHoldsTheName, null);
            case ORIGIN_UNKNOWN -> new DiscoveredEdge(pointer, EdgeStatus.ORIGIN_UNKNOWN, null);
        };
    }

    private static ResourceDescriptor resolveFileTarget(ShortNameResolution resolution) {
        return FileConfigEntities.newDescriptor(resolution.type(), resolution.name());
    }

    private static ResourceDescriptor resolvePlatformTarget(ShortNameResolution resolution) {
        return ResourceDescriptorFactory.fromDecoded(resolution.type(), ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION,
                resolution.blobPath());
    }
}
