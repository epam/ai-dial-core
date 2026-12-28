package com.epam.aidial.core.server.service.dependency;

import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.AliasTarget;
import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.Interceptor;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.config.ResourceDependency;
import com.epam.aidial.core.config.Router;
import com.epam.aidial.core.config.ToolSet;
import com.epam.aidial.core.server.config.ConfigState;
import com.epam.aidial.core.server.config.InvalidEntityRecord;
import com.epam.aidial.core.server.config.PlatformBlobPathsTestSupport;
import com.epam.aidial.core.server.security.EncryptionService;
import com.epam.aidial.core.server.service.ApplicationSchemaService;
import com.epam.aidial.core.server.service.CatalogSchemaService;
import com.epam.aidial.core.server.service.ReferenceSchema;
import com.epam.aidial.core.server.service.dependency.DiscoveredEdge.EdgeStatus;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.server.validation.CollectionIssue;
import com.epam.aidial.core.server.validation.CollectionIssueKind;
import com.epam.aidial.core.server.validation.DialFileKeyword;
import com.epam.aidial.core.server.validation.DialMetaKeyword;
import com.epam.aidial.core.server.validation.DialResourceKeyKeyword;
import com.epam.aidial.core.server.validation.MarkerCollection.MarkerReference;
import com.epam.aidial.core.server.validation.ReferenceSchemaFactory;
import com.epam.aidial.core.storage.data.MetadataBase;
import com.epam.aidial.core.storage.data.ResourceFolderMetadata;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.epam.aidial.core.metaschemas.MetaSchemaHolder.getMetaschemaBuilder;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
public class DeploymentEdgeDiscoveryTest {

    private static final JsonSchemaFactory SCHEMA_FACTORY = ReferenceSchemaFactory.of(getMetaschemaBuilder()
            .keyword(new DialMetaKeyword())
            .keyword(new DialFileKeyword())
            .keyword(new DialResourceKeyKeyword())
            .build());

    @Mock
    private ApplicationSchemaService schemaService;
    @Mock
    private CatalogSchemaService catalogSchemaService;
    private final JsonSchema referenceSchema = SCHEMA_FACTORY.getSchema("{}");
    @Mock
    private EncryptionService encryptionService;
    @Mock
    private ResourceService resourceService;

    private final Config merged = new Config();
    private final Config file = new Config();
    private final Map<ResourceTypes, Map<String, InvalidEntityRecord>> invalid = new HashMap<>();
    private final Map<ResourceTypes, List<Pair<ResourceItemMetadata, String>>> schemaBlobs = new HashMap<>();

    @BeforeEach
    void setUp() {
        merged.setModels(new LinkedHashMap<>());
        merged.setApplications(new LinkedHashMap<>());
        merged.setToolsets(new LinkedHashMap<>());
        merged.setInterceptors(new LinkedHashMap<>());
        merged.setRouters(new LinkedHashMap<>());
        file.setRouters(new LinkedHashMap<>());
        merged.setAliases(new LinkedHashMap<>());
        file.setAliases(new LinkedHashMap<>());
        file.setModels(new LinkedHashMap<>());
        file.setApplications(new LinkedHashMap<>());
        file.setToolsets(new LinkedHashMap<>());
        file.setInterceptors(new LinkedHashMap<>());
        merged.setApplicationTypeSchemas(new LinkedHashMap<>());
        merged.setCatalogSchemas(new LinkedHashMap<>());
        file.setApplicationTypeSchemas(new LinkedHashMap<>());
        file.setCatalogSchemas(new LinkedHashMap<>());
        lenient().when(schemaService.buildReferenceSchema(any(URI.class), any(Config.class)))
                .thenReturn(new ReferenceSchema(referenceSchema, null));
        lenient().when(catalogSchemaService.buildReferenceSchema(any(URI.class), any(Config.class)))
                .thenReturn(new ReferenceSchema(referenceSchema, null));
        lenient().when(resourceService.getFolderMetadata(any(), any(), anyInt(), eq(true))).thenAnswer(invocation -> {
            ResourceDescriptor folder = invocation.getArgument(0);
            List<MetadataBase> items = schemaBlobs.getOrDefault((ResourceTypes) folder.getType(), List.of()).stream()
                    .map(blob -> (MetadataBase) blob.getKey()).toList();
            return new ResourceFolderMetadata(folder, items, null);
        });
        lenient().when(resourceService.getResource(any(ResourceDescriptor.class))).thenAnswer(invocation -> {
            ResourceDescriptor descriptor = invocation.getArgument(0);
            return schemaBlobs.getOrDefault((ResourceTypes) descriptor.getType(), List.of()).stream()
                    .filter(blob -> blob.getKey().getName().equals(descriptor.getName())).findFirst().map(Pair::getValue).orElse(null);
        });
    }

    /** The platform blob of an entity, as the platform blob paths find it by scanning the folder of its type. */
    private void listPlatformBlob(ResourceTypes type, String name) {
        schemaBlobs.computeIfAbsent(type, t -> new ArrayList<>())
                .add(Pair.of(new ResourceItemMetadata(ResourceDescriptorFactory.fromDecoded(type, "platform", "platform/", name)), "{}"));
    }

    private void givenPlatformModel(String name) {
        merged.getModels().put(name, new Model());
        listPlatformBlob(ResourceTypes.MODEL, name);
    }

    private void givenPlatformInterceptor(String name) {
        merged.getInterceptors().put(name, new Interceptor());
        listPlatformBlob(ResourceTypes.INTERCEPTOR, name);
    }

    private void givenPlatformApplication(String name) {
        merged.getApplications().put(name, new Application());
        listPlatformBlob(ResourceTypes.APPLICATION, name);
    }

    private void givenPlatformToolSet(String name) {
        merged.getToolsets().put(name, new ToolSet());
        listPlatformBlob(ResourceTypes.TOOL_SET, name);
    }

    private void givenPlatformRouter(String name) {
        merged.getRouters().put(name, new Router());
        listPlatformBlob(ResourceTypes.ROUTER, name);
    }

    private void givenPlatformAlias(String name) {
        merged.getAliases().put(name, new Alias());
        listPlatformBlob(ResourceTypes.ALIAS, name);
    }

    private static Alias aliasTargeting(String path) {
        Alias alias = new Alias();
        alias.setTarget(new AliasTarget().setPath(path));
        return alias;
    }

    private static Router routerLinking(String... urls) {
        Router router = new Router();
        List<ResourceDependency> links = new ArrayList<>();
        for (int i = 0; i < urls.length; i++) {
            links.add(new ResourceDependency().setKind(ResourceDependency.KIND).setLinkId("l" + i)
                    .setTarget(new ResourceDependency.Target().setUrl(urls[i])).setAccess(Set.of(ResourceAccessType.READ)).setDelegate(true));
        }
        router.setResourceDependencies(links);
        return router;
    }

    private void givenFileOnlyModel(String name) {
        Model model = new Model();
        merged.getModels().put(name, model);
        file.getModels().put(name, model);
    }

    private static MarkerReference resourceMarker(String pointer, String value) {
        return new MarkerReference(pointer, value);
    }

    private DeploymentEdgeDiscovery newDiscovery() {
        return new DeploymentEdgeDiscovery(new ConfigState(merged, file, invalid, PlatformBlobPathsTestSupport.createScanning(resourceService)), schemaService,
                catalogSchemaService, encryptionService,
                new AdminAccessPolicy(new UserAccessPolicy(targets -> Map.of(), List.of()))::isSupported);
    }

    /**
     * The reference schema of {@link #CATALOG_ID} is a real one, because the markers are collected from the properties by validating them.
     * It also sets the schema id, so the discovery has the {@code /catalog_schema_id} edge of it.
     */
    private void givenSchemaOfCatalogProperties(Deployment deployment, String propertiesJson, Map<String, Object> properties) {
        JsonSchema schema = SCHEMA_FACTORY.getSchema("{\"type\":\"object\",\"properties\":" + propertiesJson + "}");
        when(catalogSchemaService.buildReferenceSchema(URI.create(CATALOG_ID), merged)).thenReturn(new ReferenceSchema(schema, null));
        deployment.setCatalogSchemaId(URI.create(CATALOG_ID));
        deployment.setCatalogProperties(properties);
    }

    /** Catalog properties in which each marker is a string property that carries a marker keyword; a pointer of two segments is a nested object. */
    @SuppressWarnings("unchecked")
    private void givenCatalogMarkers(Deployment deployment, MarkerReference... markers) {
        ObjectNode schemaProperties = JsonNodeFactory.instance.objectNode();
        Map<String, Object> properties = new LinkedHashMap<>();
        for (MarkerReference marker : markers) {
            String[] path = marker.pointer().substring(1).split("/");
            ObjectNode level = schemaProperties;
            Map<String, Object> instance = properties;
            for (int i = 0; i < path.length - 1; i++) {
                if (!level.has(path[i])) {
                    ObjectNode nested = level.putObject(path[i]);
                    nested.put("type", "object");
                    nested.putObject("properties");
                }
                level = (ObjectNode) level.get(path[i]).get("properties");
                instance = (Map<String, Object>) instance.computeIfAbsent(path[i], key -> new LinkedHashMap<String, Object>());
            }
            ObjectNode leaf = level.putObject(path[path.length - 1]);
            leaf.put("type", "string");
            leaf.put("dial:resource", true);
            instance.put(path[path.length - 1], marker.value());
        }
        givenSchemaOfCatalogProperties(deployment, schemaProperties.toString(), properties);
    }

    /**
     * Discovers with {@code markers} as the marked values of the catalog properties. The schema id that carries them is only the vehicle: when
     * the application had none, its edge is left out, because these tests look at the edges of the markers.
     */
    private DiscoveryResult discover(Application application, MarkerReference... markers) {
        if (markers.length == 0) {
            return newDiscovery().discover(application);
        }
        boolean isSchemaIdOwnedByTheMarkers = application.getCatalogSchemaId() == null;
        givenCatalogMarkers(application, markers);
        DiscoveryResult result = newDiscovery().discover(application);
        if (!isSchemaIdOwnedByTheMarkers) {
            return result;
        }
        return new DiscoveryResult(result.edges().stream().filter(edge -> !"/catalog_schema_id".equals(edge.pointer())).toList(), result.issues());
    }

    private static ResourceTypes typeOf(DiscoveredEdge edge) {
        return (ResourceTypes) edge.target().getType();
    }

    private DiscoveredEdge onlyEdgeOf(DiscoveryResult result) {
        assertEquals(1, result.edges().size());
        return result.edges().get(0);
    }

    @Test
    public void testPlatformModelMarkerIsCandidateWithItsPointerAndIdentity() {
        DiscoveredEdge edge = onlyEdgeOf(discover(new Application(), resourceMarker("/tool/id", "models/platform/m")));

        assertEquals("/catalog_properties/tool/id", edge.pointer());
        assertNull(edge.status(), "a candidate: the traversal still has to authorize and read it");
        assertEquals(ResourceTypes.MODEL, typeOf(edge));
        assertEquals("m", edge.target().getName());
        assertEquals("platform/", edge.target().getBucketLocation());
    }


    @Test
    public void testShortNameThatResolvesToPlatformModelIsCandidateWithItsOrigin() {
        givenPlatformModel("gpt-4o");

        DiscoveredEdge edge = onlyEdgeOf(discover(new Application(), resourceMarker("/deployment_id", "gpt-4o")));

        assertNull(edge.status());
        assertEquals(ResourceTypes.MODEL, typeOf(edge));
        assertFalse(FileConfigEntities.isFile(edge.target()));
        assertEquals("models/platform/gpt-4o", edge.target().getUrl());
    }


    @Test
    public void testShortNameOfPlatformModelInFolderIsTargetedAtTheBlobInTheFolder() {
        merged.getModels().put("m", new Model());
        listPlatformBlob(ResourceTypes.MODEL, "team/m");

        DiscoveredEdge edge = onlyEdgeOf(discover(new Application(), resourceMarker("/deployment_id", "m")));

        assertNull(edge.status());
        assertEquals(ResourceTypes.MODEL, typeOf(edge));
        assertEquals("models/platform/team/m", edge.target().getUrl(), "the target is the blob, not a blob of that name at the top of the folder");
    }

    @Test
    public void testShortNameHeldByBlobsInTwoFoldersIsNotResolvedToEither() {
        merged.getModels().put("m", new Model());
        listPlatformBlob(ResourceTypes.MODEL, "a/m");
        listPlatformBlob(ResourceTypes.MODEL, "b/m");

        DiscoveredEdge edge = onlyEdgeOf(discover(new Application(), resourceMarker("/deployment_id", "m")));

        assertEquals(EdgeStatus.ORIGIN_UNKNOWN, edge.status());
        assertNull(edge.target());
    }

    @Test
    public void testShortNameHeldByToolSetAndModelIsListedAsOriginUnknownWithoutTarget() {
        givenPlatformToolSet("shared");
        givenPlatformModel("shared");
        Application application = new Application();
        application.setDependencies(List.of("shared"));

        DiscoveredEdge edge = onlyEdgeOf(discover(application));

        assertEquals(EdgeStatus.ORIGIN_UNKNOWN, edge.status());
        assertNull(edge.target(), "no holder is chosen");
    }

    @Test
    public void testShortNameThatNothingHoldsIsUnresolvedAndCarriesNoRawValue() {
        DiscoveredEdge edge = onlyEdgeOf(discover(new Application(), resourceMarker("/deployment_id", "sk-abc123")));

        assertEquals(EdgeStatus.UNRESOLVED_SHORT_NAME, edge.status());
        assertFalse(edge.toString().contains("sk-abc123"), edge.toString());
    }

    @Test
    public void testMalformedMarkerValueIsUnresolved() {
        DiscoveredEdge edge = onlyEdgeOf(discover(new Application(), resourceMarker("/path", "files/b/a b")));

        assertEquals(EdgeStatus.UNRESOLVED_SHORT_NAME, edge.status());
    }

    @Test
    public void testShortNameOfFileOnlyEntityIsIncludedWithOriginFile() {
        givenFileOnlyModel("file-model");

        DiscoveredEdge edge = onlyEdgeOf(discover(new Application(), resourceMarker("/deployment_id", "file-model")));

        assertNull(edge.status(), "the entity is followed from the file configuration");
        assertTrue(FileConfigEntities.isFile(edge.target()), "the descriptor is the stand-in of a file entity, not a blob");
    }

    @Test
    public void testShortNameWhoseOriginCannotBeEstablishedIsListedAsOriginUnknown() {
        // the merged entity differs from the file one, and no blob holds the name: it comes from nowhere that can be named
        Model other = new Model();
        other.setEndpoint("http://other.invalid");
        merged.getModels().put("m", other);
        file.getModels().put("m", new Model());

        DiscoveredEdge edge = onlyEdgeOf(discover(new Application(), resourceMarker("/deployment_id", "m")));

        assertEquals(EdgeStatus.ORIGIN_UNKNOWN, edge.status());
        assertNull(edge.target());
    }

    @Test
    public void testShortNameOfSkippedEntityIsMissing() {
        invalid.put(ResourceTypes.MODEL, Map.of("models/platform/bad", new InvalidEntityRecord(
                "bad", "models/platform/bad", "missing interceptor", List.of(), "api", null)));

        DiscoveredEdge edge = onlyEdgeOf(discover(new Application(), resourceMarker("/deployment_id", "bad")));

        assertEquals(EdgeStatus.MISSING, edge.status());
    }

    private DiscoveredEdge iconEdge(String iconUrl) {
        Application application = new Application();
        application.setIconUrl(iconUrl);
        return onlyEdgeOf(discover(application));
    }

    @Test
    public void testFilesIconUrlIsSupportedFileEdge() {
        DiscoveredEdge edge = iconEdge("files/public/icons/a.png");

        assertEquals("/icon_url", edge.pointer());
        assertNull(edge.status());
        assertEquals(ResourceTypes.FILE, typeOf(edge));
        assertEquals("public/", edge.target().getBucketLocation());
    }

    @Test
    public void testAbsoluteIconUrlIsExternal() {
        DiscoveredEdge edge = iconEdge("https://example.com/icon.png");

        assertEquals("/icon_url", edge.pointer());
        assertEquals(EdgeStatus.EXTERNAL, edge.status());
        assertNull(edge.target());
    }

    @Test
    public void testFolderIconUrlIsUnsupported() {
        DiscoveredEdge edge = iconEdge("files/public/a/");

        assertEquals("/icon_url", edge.pointer());
        assertEquals(EdgeStatus.UNSUPPORTED, edge.status());
        assertTrue(edge.target().isFolder());
    }

    @Test
    public void testAnyOtherIconUrlIsMissing() {
        for (String value : new String[] {"icon.png", "folder/icon.png", "applications/public/a", "files/public/a/../b", "files/public/a/%2e%2e/b"}) {
            DiscoveredEdge edge = iconEdge(value);

            assertEquals("/icon_url", edge.pointer(), value);
            assertEquals(EdgeStatus.MISSING, edge.status(), value);
            assertNull(edge.target(), value);
        }
    }

    @Test
    public void testTraversalSegmentInReferenceIsMalformed() {
        Application application = new Application();
        application.setDependencies(List.of("applications/public/a/../b", "applications/public/a/%2e%2e/b"));

        List<DiscoveredEdge> edges = discover(application, resourceMarker("/m", "files/public/a/../b")).edges();

        assertEquals(3, edges.size());
        edges.forEach(edge -> {
            assertNull(edge.target(), edge.pointer());
        });
        assertEquals(EdgeStatus.MISSING, edges.get(0).status());
    }

    @Test
    public void testPublicApplicationToolSetPromptAndSkillDependenciesAreCandidatesAndOtherTypesAreUnsupported() {
        List<DiscoveredEdge> edges = discover(new Application(),
                resourceMarker("/app", "applications/public/folder/b__1.0.0"),
                resourceMarker("/toolset", "toolsets/public/t"),
                resourceMarker("/prompt", "prompts/public/p"),
                resourceMarker("/skill", "skills/public/s"),
                resourceMarker("/conversation", "conversations/public/c")).edges();

        assertNull(edges.get(0).status());
        assertEquals("public/", edges.get(0).target().getBucketLocation());
        assertNull(edges.get(1).status(), "a public ToolSet is a candidate; the traversal still has to authorize and read it");
        assertEquals(ResourceTypes.TOOL_SET, typeOf(edges.get(1)));
        assertNull(edges.get(2).status(), "a public Prompt is a candidate; the traversal still has to authorize and read it");
        assertEquals(ResourceTypes.PROMPT, typeOf(edges.get(2)));
        assertNull(edges.get(3).status(), "a public Skill is a candidate; the traversal still has to authorize and read its marker");
        assertEquals(ResourceTypes.SKILL, typeOf(edges.get(3)));
        assertEquals(EdgeStatus.UNSUPPORTED, edges.get(4).status(), "a Conversation is outside the table");
    }


    @Test
    public void testFolderMarkerIsCandidateWhereResourceOfItsTypeIsAndNowhereElse() {
        List<DiscoveredEdge> edges = discover(new Application(), resourceMarker("/public", "files/public/folder/"),
                resourceMarker("/prompts", "prompts/public/a/b/"), resourceMarker("/platform", "models/platform/team/"),
                resourceMarker("/conversations", "conversations/public/folder/")).edges();

        assertNull(edges.get(0).status());
        assertTrue(edges.get(0).target().isFolder());
        assertEquals("files/public/folder/", edges.get(0).target().getUrl());
        assertNull(edges.get(1).status());
        assertEquals(EdgeStatus.UNSUPPORTED, edges.get(2).status(), "platform/ is not a place of folders");
        assertEquals(EdgeStatus.UNSUPPORTED, edges.get(3).status(), "a Conversation is outside the table");
    }

    @Test
    public void testFolderInDependenciesIsCandidate() {
        Application application = new Application();
        application.setDependencies(List.of("files/public/shared/", "files/public/shared"));

        List<DiscoveredEdge> edges = discover(application).edges();

        assertNull(edges.get(0).status());
        assertTrue(edges.get(0).target().isFolder());
        assertFalse(edges.get(1).target().isFolder(), "without the trailing slash it names a file");
    }

    @Test
    public void testInterceptorsAreResolvedAmongInterceptorsOnly() {
        givenPlatformInterceptor("platform-i");
        Interceptor fileInterceptor = new Interceptor();
        merged.getInterceptors().put("file-i", fileInterceptor);
        file.getInterceptors().put("file-i", fileInterceptor);
        givenPlatformModel("a-model");
        Application application = new Application();
        application.setInterceptors(List.of("platform-i", "file-i", "gone", "a-model", "a/b"));

        List<DiscoveredEdge> edges = discover(application).edges();

        assertEquals(List.of("/interceptors/0", "/interceptors/1", "/interceptors/2", "/interceptors/3", "/interceptors/4"),
                edges.stream().map(DiscoveredEdge::pointer).toList());
        assertNull(edges.get(0).status());
        assertEquals(ResourceTypes.INTERCEPTOR, typeOf(edges.get(0)));
        assertNull(edges.get(1).status(), "a file-only interceptor is followed from the file configuration");
        assertEquals(EdgeStatus.MISSING, edges.get(2).status(), "a fixed field, not a marked one");
        assertEquals(EdgeStatus.MISSING, edges.get(3).status(), "a model is not an interceptor");
    }

    @Test
    public void testDependenciesAcceptShortNamesAndUrlsAndMissingOnesAreMissing() {
        givenPlatformApplication("dep-app");
        Application application = new Application();
        application.setDependencies(List.of("dep-app", "applications/platform/other", "applications/public/p__1.0.0", "nobody"));

        List<DiscoveredEdge> edges = discover(application).edges();

        assertEquals("/dependencies/0", edges.get(0).pointer());
        assertNull(edges.get(0).status());
        assertFalse(FileConfigEntities.isFile(edges.get(0).target()));
        assertNull(edges.get(1).status(), "a platform Application by URL");
        assertNull(edges.get(2).status(), "a public Application by URL");
        assertEquals(EdgeStatus.MISSING, edges.get(3).status());
    }

    @Test
    public void testFunctionSourceFolderIsNotExamined() {
        Application application = new Application();
        Application.Function function = new Application.Function();
        function.setSourceFolder("files/deploymentsToken/code/");
        application.setFunction(function);

        assertEquals(List.of(), discover(application).edges(), "the folder gives no reference");
    }

    @Test
    public void testDiscoveryContinuesPastAnIncompleteMarkerCollectionAndReportsIt() {
        givenPlatformInterceptor("i");
        Application application = new Application();
        application.setInterceptors(List.of("i"));
        givenSchemaOfCatalogProperties(application, "{\"m\":{\"type\":\"string\",\"dial:resource\":true},\"other\":{\"type\":\"string\"}}",
                new LinkedHashMap<>(Map.of("m", "models/platform/t", "other", 1)));

        DiscoveryResult result = newDiscovery().discover(application);

        assertEquals(List.of("/interceptors/0", "/catalog_schema_id", "/catalog_properties/m"),
                result.edges().stream().map(DiscoveredEdge::pointer).toList(), "the other references are still discovered");
        assertEquals(List.of(new CollectionIssue(CollectionIssueKind.INSTANCE_INVALID, "/catalog_properties/other")), result.issues());
    }

    @Test
    public void testSchemaIsCheckedOncePerSchemaIdWhateverTheNumberOfApplications() {
        DeploymentEdgeDiscovery discovery = newDiscovery();
        Application first = new Application();
        first.setApplicationTypeSchemaId(URI.create("https://dial.example/schemas/shared"));
        first.setApplicationProperties(Map.of("a", "1"));
        Application second = new Application();
        second.setApplicationTypeSchemaId(URI.create("https://dial.example/schemas/shared"));
        second.setApplicationProperties(Map.of("a", "2"));
        Application other = new Application();
        other.setApplicationTypeSchemaId(URI.create("https://dial.example/schemas/other"));
        other.setApplicationProperties(Map.of("a", "3"));

        discovery.discover(first);
        discovery.discover(second);
        discovery.discover(other);

        verify(schemaService, times(1)).buildReferenceSchema(URI.create("https://dial.example/schemas/shared"), merged);
        verify(schemaService, times(1)).buildReferenceSchema(URI.create("https://dial.example/schemas/other"), merged);
    }

    @Test
    public void testCatalogSchemaIsBuiltOncePerSchemaIdWhateverTheNumberOfDeployments() {
        DeploymentEdgeDiscovery discovery = newDiscovery();
        Application application = new Application();
        Model model = new Model();
        Interceptor interceptor = new Interceptor();
        Application other = new Application();
        for (Deployment deployment : List.of(application, model, interceptor)) {
            deployment.setCatalogSchemaId(URI.create("https://dial.example/catalog/shared"));
            deployment.setCatalogProperties(Map.of("a", "1"));
        }
        other.setCatalogSchemaId(URI.create("https://dial.example/catalog/other"));
        other.setCatalogProperties(Map.of("a", "2"));

        discovery.discover(application);
        discovery.discover(model);
        discovery.discover(interceptor);
        discovery.discover(other);

        verify(catalogSchemaService, times(1)).buildReferenceSchema(URI.create("https://dial.example/catalog/shared"), merged);
        verify(catalogSchemaService, times(1)).buildReferenceSchema(URI.create("https://dial.example/catalog/other"), merged);
    }

    private static final String SCHEMA_ID = "https://dial.example/schemas/quickapps";
    private static final String CATALOG_ID = "https://dial.example/catalog/model";

    private static String schemaBody(String id) {
        return "{\"$id\":\"" + id + "\"}";
    }

    private void givenPlatformSchema(ResourceTypes type, String blobName, String id) {
        String body = schemaBody(id);
        if (type == ResourceTypes.APP_TYPE_SCHEMA) {
            merged.getApplicationTypeSchemas().put(id, body);
        } else {
            merged.getCatalogSchemas().put(id, body);
        }
        givenSchemaBlob(type, blobName, body);
    }

    private void givenSchemaBlob(ResourceTypes type, String blobName, String body) {
        ResourceDescriptor descriptor = ResourceDescriptorFactory.fromDecoded(type, "platform", "platform/", blobName);
        schemaBlobs.computeIfAbsent(type, t -> new ArrayList<>()).add(Pair.of(new ResourceItemMetadata(descriptor), body));
    }

    private static Application applicationWithSchema(String id) {
        Application application = new Application();
        application.setApplicationTypeSchemaId(URI.create(id));
        return application;
    }

    /** The reference schema of {@link #SCHEMA_ID} is a real one, because the markers are collected from the properties by validating them. */
    private void givenSchemaOfApplicationProperties(String propertiesJson) {
        JsonSchema schema = SCHEMA_FACTORY.getSchema("{\"type\":\"object\",\"properties\":" + propertiesJson + "}");
        when(schemaService.buildReferenceSchema(URI.create(SCHEMA_ID), merged)).thenReturn(new ReferenceSchema(schema, null));
    }

    @Test
    public void testPlatformSchemaIsCandidateIdentifiedByItsIdAndLocatedByItsBlob() {
        givenPlatformSchema(ResourceTypes.APP_TYPE_SCHEMA, "blob-name-differs", SCHEMA_ID);

        DiscoveredEdge edge = onlyEdgeOf(discover(applicationWithSchema(SCHEMA_ID)));

        assertEquals("/application_type_schema_id", edge.pointer());
        assertNull(edge.status());
        assertEquals(ResourceTypes.APP_TYPE_SCHEMA, typeOf(edge));
        assertEquals("blob-name-differs", edge.target().getName(), "and located by its blob");
        assertEquals("platform/", edge.target().getBucketLocation());
        assertFalse(FileConfigEntities.isFile(edge.target()));
    }

    @Test
    public void testMissingSchemaIsMissingAndCarriesNoIdentity() {
        DiscoveredEdge edge = onlyEdgeOf(discover(applicationWithSchema(SCHEMA_ID)));

        assertEquals(EdgeStatus.MISSING, edge.status());
        assertNull(edge.target());
        assertFalse(edge.toString().contains("dial.example"), edge.toString());
    }

    @Test
    public void testFileDefinedSchemaIsIncludedWithOriginFileAndTheStandInOfItsId() {
        String body = schemaBody(SCHEMA_ID);
        merged.getApplicationTypeSchemas().put(SCHEMA_ID, body);
        file.getApplicationTypeSchemas().put(SCHEMA_ID, body);

        DiscoveredEdge edge = onlyEdgeOf(discover(applicationWithSchema(SCHEMA_ID)));

        assertNull(edge.status(), "the schema is followed from the file configuration");
        assertTrue(FileConfigEntities.isFile(edge.target()), "a stand-in descriptor, not a blob");
        assertEquals(FileConfigEntities.computeSchemaDigest(SCHEMA_ID), edge.target().getName());
    }

    @Test
    public void testTwoValidSchemaBlobsOfOneIdBesideFileSchemaAreOriginUnknown() {
        String body = schemaBody(SCHEMA_ID);
        merged.getApplicationTypeSchemas().put(SCHEMA_ID, body);
        file.getApplicationTypeSchemas().put(SCHEMA_ID, body);
        givenSchemaBlob(ResourceTypes.APP_TYPE_SCHEMA, "first", body);
        givenSchemaBlob(ResourceTypes.APP_TYPE_SCHEMA, "second", body);

        assertEquals(EdgeStatus.ORIGIN_UNKNOWN, onlyEdgeOf(discover(applicationWithSchema(SCHEMA_ID))).status());
    }

    @Test
    public void testSkippedSchemaBlobIsMissing() {
        givenSchemaBlob(ResourceTypes.APP_TYPE_SCHEMA, "dup", schemaBody(SCHEMA_ID));
        invalid.put(ResourceTypes.APP_TYPE_SCHEMA, Map.of("schemas/platform/dup", new InvalidEntityRecord(
                "dup", "schemas/platform/dup", "duplicate $id", List.of(), "api", null)));

        DiscoveredEdge edge = onlyEdgeOf(discover(applicationWithSchema(SCHEMA_ID)));

        assertEquals(EdgeStatus.MISSING, edge.status());
    }

    @Test
    public void testUnavailableRemoteSchemaIsStillCandidateAndIssueOfTheDiscovery() {
        givenPlatformSchema(ResourceTypes.APP_TYPE_SCHEMA, "b", SCHEMA_ID);
        Application application = applicationWithSchema(SCHEMA_ID);
        application.setApplicationProperties(Map.of("a", "1"));
        when(schemaService.buildReferenceSchema(URI.create(SCHEMA_ID), merged))
                .thenReturn(new ReferenceSchema(null, CollectionIssueKind.SCHEMA_UNAVAILABLE));

        DiscoveryResult result = newDiscovery().discover(application);

        assertNull(onlyEdgeOf(result).status(), "the schema exists and does not depend on itself");
        assertNotNull(onlyEdgeOf(result).target(), "the schema itself was identified");
        assertEquals(List.of(new CollectionIssue(CollectionIssueKind.SCHEMA_UNAVAILABLE, "/application_type_schema_id")), result.issues());
    }

    @Test
    public void testUnavailableCatalogSchemaIsStillCandidateAndIssueOfTheDiscovery() {
        givenPlatformSchema(ResourceTypes.CATALOG_SCHEMA, "catalog-blob", CATALOG_ID);
        Application application = new Application();
        application.setCatalogSchemaId(URI.create(CATALOG_ID));
        application.setCatalogProperties(Map.of("a", "1"));
        when(catalogSchemaService.buildReferenceSchema(URI.create(CATALOG_ID), merged))
                .thenReturn(new ReferenceSchema(null, CollectionIssueKind.SCHEMA_UNAVAILABLE));

        DiscoveryResult result = newDiscovery().discover(application);

        assertNull(onlyEdgeOf(result).status());
        assertEquals(List.of(new CollectionIssue(CollectionIssueKind.SCHEMA_UNAVAILABLE, "/catalog_schema_id")), result.issues());
    }

    @Test
    public void testCatalogSchemaIsNotBuiltForDeploymentWithoutProperties() {
        givenPlatformSchema(ResourceTypes.CATALOG_SCHEMA, "catalog-blob", CATALOG_ID);
        Application withoutProperties = new Application();
        withoutProperties.setCatalogSchemaId(URI.create(CATALOG_ID));
        Application withEmptyProperties = new Application();
        withEmptyProperties.setCatalogSchemaId(URI.create(CATALOG_ID));
        withEmptyProperties.setCatalogProperties(Map.of());
        DeploymentEdgeDiscovery discovery = newDiscovery();

        DiscoveryResult first = discovery.discover(withoutProperties);
        DiscoveryResult second = discovery.discover(withEmptyProperties);

        verify(catalogSchemaService, never()).buildReferenceSchema(any(URI.class), any(Config.class));
        assertNull(onlyEdgeOf(first).status());
        assertNull(onlyEdgeOf(second).status());
        assertEquals(List.of(), first.issues());
        assertEquals(List.of(), second.issues());
    }

    @Test
    public void testSchemaIsNotBuiltForApplicationWithoutProperties() {
        givenPlatformSchema(ResourceTypes.APP_TYPE_SCHEMA, "b", SCHEMA_ID);
        Application withoutProperties = applicationWithSchema(SCHEMA_ID);
        Application withEmptyProperties = applicationWithSchema(SCHEMA_ID);
        withEmptyProperties.setApplicationProperties(Map.of());
        DeploymentEdgeDiscovery discovery = newDiscovery();

        DiscoveryResult first = discovery.discover(withoutProperties);
        DiscoveryResult second = discovery.discover(withEmptyProperties);

        verify(schemaService, never()).buildReferenceSchema(any(URI.class), any(Config.class));
        assertNull(onlyEdgeOf(first).status());
        assertNull(onlyEdgeOf(second).status());
        assertEquals(List.of(), first.issues());
        assertEquals(List.of(), second.issues());
    }


    @Test
    public void testCatalogFilesAreSupportedWithTheirOwnPointer() {
        Application application = new Application();
        givenPlatformSchema(ResourceTypes.CATALOG_SCHEMA, "catalog-blob", CATALOG_ID);
        givenCatalogMarkers(application, new MarkerReference("/badge", "files/public/b.png"));

        List<DiscoveredEdge> edges = newDiscovery().discover(application).edges();

        assertEquals(2, edges.size());
        assertEquals("/catalog_schema_id", edges.get(0).pointer());
        assertEquals("/catalog_properties/badge", edges.get(1).pointer());
        assertNull(edges.get(1).status());
    }

    @Test
    public void testFixedFieldsFollowTheSpecOrderAroundTheSchemaIds() {
        givenPlatformSchema(ResourceTypes.APP_TYPE_SCHEMA, "b", SCHEMA_ID);
        givenPlatformSchema(ResourceTypes.CATALOG_SCHEMA, "c", CATALOG_ID);
        givenPlatformInterceptor("i");
        Application application = applicationWithSchema(SCHEMA_ID);
        application.setCatalogSchemaId(URI.create(CATALOG_ID));
        application.setInterceptors(List.of("i"));
        application.setDependencies(List.of("applications/platform/d"));

        application.setApplicationProperties(Map.of("p", "models/platform/a"));
        givenSchemaOfApplicationProperties("{\"p\":{\"type\":\"string\",\"dial:resource\":true}}");

        List<DiscoveredEdge> edges = discover(application, resourceMarker("/m", "models/platform/t")).edges();

        assertEquals(List.of("/application_type_schema_id", "/interceptors/0", "/dependencies/0", "/catalog_schema_id",
                        "/application_properties/p", "/catalog_properties/m"),
                edges.stream().map(DiscoveredEdge::pointer).toList());
    }

    @Test
    public void testApplicationPropertiesAreScannedAndItsMarkersBecomeEdgesAtTheirPointers() {
        Application application = applicationWithSchema(SCHEMA_ID);
        application.setApplicationProperties(new LinkedHashMap<>(
                Map.of("tool", "models/platform/t", "file", "files/public/a.png", "model", "nope")));
        givenSchemaOfApplicationProperties("{\"tool\":{\"type\":\"string\",\"dial:resource\":true},"
                + "\"file\":{\"type\":\"string\",\"dial:file\":true},\"model\":{\"type\":\"string\",\"dial:resource\":true}}");

        DiscoveryResult result = newDiscovery().discover(application);

        assertEquals(List.of("/application_type_schema_id", "/application_properties/tool", "/application_properties/file",
                "/application_properties/model"), result.edges().stream().map(DiscoveredEdge::pointer).toList());
        assertEquals(ResourceTypes.MODEL, typeOf(result.edges().get(1)));
        assertNull(result.edges().get(1).status());
        assertEquals(ResourceTypes.FILE, typeOf(result.edges().get(2)));
        assertEquals(EdgeStatus.UNRESOLVED_SHORT_NAME, result.edges().get(3).status());
        assertEquals(List.of(), result.issues());
    }

    @Test
    public void testInstanceIssuesOfApplicationPropertiesMakeTheDiscoveryIncompleteAndAreAtTheirPointers() {
        Application application = applicationWithSchema(SCHEMA_ID);
        application.setApplicationProperties(Map.of("x", 1));
        givenSchemaOfApplicationProperties("{\"x\":{\"type\":\"string\"}}");

        DiscoveryResult result = newDiscovery().discover(application);

        assertEquals(List.of(new CollectionIssue(CollectionIssueKind.INSTANCE_INVALID, "/application_properties/x")), result.issues());
    }

    @Test
    public void testSchemaIssueAndCatalogIssuesAreKeptWithPointersIntoTheBody() {
        givenPlatformSchema(ResourceTypes.APP_TYPE_SCHEMA, "b", SCHEMA_ID);
        Application application = applicationWithSchema(SCHEMA_ID);
        application.setApplicationProperties(Map.of("a", "1"));
        when(schemaService.buildReferenceSchema(URI.create(SCHEMA_ID), merged))
                .thenReturn(new ReferenceSchema(null, CollectionIssueKind.SCHEMA_UNAVAILABLE));
        givenSchemaOfCatalogProperties(application, "{\"badge\":{\"type\":\"string\"}}", Map.of("badge", 1));

        DiscoveryResult result = newDiscovery().discover(application);

        assertNull(result.edges().get(0).status());
        assertEquals(List.of(new CollectionIssue(CollectionIssueKind.SCHEMA_UNAVAILABLE, "/application_type_schema_id"),
                new CollectionIssue(CollectionIssueKind.INSTANCE_INVALID, "/catalog_properties/badge")), result.issues());
    }

    @Test
    public void testSchemaNotFoundIsShownByTheSchemaEdgeAndIsNotAnIssueOfTheDiscovery() {
        Application application = applicationWithSchema(SCHEMA_ID);
        application.setApplicationProperties(Map.of("a", "1"));
        when(schemaService.buildReferenceSchema(URI.create(SCHEMA_ID), merged))
                .thenReturn(new ReferenceSchema(null, CollectionIssueKind.SCHEMA_NOT_FOUND));
        application.setCatalogSchemaId(URI.create(CATALOG_ID));
        application.setCatalogProperties(Map.of("a", "1"));
        when(catalogSchemaService.buildReferenceSchema(URI.create(CATALOG_ID), merged))
                .thenReturn(new ReferenceSchema(null, CollectionIssueKind.SCHEMA_NOT_FOUND));

        DiscoveryResult result = newDiscovery().discover(application);

        assertEquals(List.of(EdgeStatus.MISSING, EdgeStatus.MISSING), result.edges().stream().map(DiscoveredEdge::status).toList());
        assertEquals(List.of(), result.issues());
    }

    private static Deployment deploymentOf(ResourceTypes type) {
        return switch (type) {
            case MODEL -> new Model();
            case INTERCEPTOR -> new Interceptor();
            default -> new Application();
        };
    }

    @Test
    public void testRouterReadsItsApplicationTypeSchemaAndMarkersLikeAnApplication() {
        givenPlatformSchema(ResourceTypes.APP_TYPE_SCHEMA, "b", SCHEMA_ID);
        givenPlatformModel("t");
        Router router = new Router();
        router.setApplicationTypeSchemaId(URI.create(SCHEMA_ID));
        router.setApplicationProperties(new LinkedHashMap<>(Map.of("tool", "models/platform/t")));
        givenSchemaOfApplicationProperties("{\"tool\":{\"type\":\"string\",\"dial:resource\":true}}");

        DiscoveryResult result = newDiscovery().discover(router);

        assertEquals(List.of("/application_type_schema_id", "/application_properties/tool"), result.edges().stream().map(DiscoveredEdge::pointer).toList());
        assertEquals(ResourceTypes.APP_TYPE_SCHEMA, typeOf(result.edges().get(0)));
        assertEquals(ResourceTypes.MODEL, typeOf(result.edges().get(1)));
        assertNull(result.edges().get(1).status());
        assertEquals(List.of(), result.issues());
    }

    @Test
    public void testLinkOfRouterToPlatformModelIsEdgeWithItsPointer() {
        givenPlatformModel("m");

        DiscoveredEdge edge = onlyEdgeOf(newDiscovery().discover(routerLinking("models/platform/m")));

        assertEquals("/resource_dependencies/0/target/url", edge.pointer());
        assertNull(edge.status());
        assertEquals(ResourceTypes.MODEL, typeOf(edge));
        assertEquals("models/platform/m", edge.target().getUrl());
    }

    @Test
    public void testLinkToRouterIsEdgeToIt() {
        givenPlatformRouter("r2");

        DiscoveredEdge edge = onlyEdgeOf(newDiscovery().discover(routerLinking("routers/platform/r2")));

        assertNull(edge.status());
        assertEquals(ResourceTypes.ROUTER, typeOf(edge));
        assertEquals("routers/platform/r2", edge.target().getUrl());
    }

    @Test
    public void testLinkToModelThatOnlyTheFileDefinesIsEdgeToTheEntity() {
        givenFileOnlyModel("fm");

        DiscoveredEdge edge = onlyEdgeOf(newDiscovery().discover(routerLinking("models/platform/fm")));

        assertNull(edge.status(), "the link names a deployment of the configuration, so no blob is needed");
        assertTrue(FileConfigEntities.isFile(edge.target()));
        assertEquals(ResourceTypes.MODEL, typeOf(edge));
        assertEquals("fm", edge.target().getName());
    }

    @Test
    public void testLinkToSkippedModelIsMissing() {
        invalid.put(ResourceTypes.MODEL, Map.of("models/platform/bad", new InvalidEntityRecord(
                "bad", "models/platform/bad", "validation", List.of(), "api", null)));

        DiscoveredEdge edge = onlyEdgeOf(newDiscovery().discover(routerLinking("models/platform/bad")));

        assertEquals(EdgeStatus.MISSING, edge.status());
    }

    @Test
    public void testLinkToAliasIsFoundByItsHome() {
        givenPlatformAlias("a");

        List<DiscoveredEdge> edges = newDiscovery().discover(routerLinking("aliases/platform/a", "aliases/public/b")).edges();

        assertEquals(2, edges.size());
        assertNull(edges.get(0).status(), "a platform alias is found by name");
        assertEquals(ResourceTypes.ALIAS, typeOf(edges.get(0)));
        assertEquals("aliases/platform/a", edges.get(0).target().getUrl());
        assertNull(edges.get(1).status(), "a public alias is a stored resource, taken as a URL");
        assertEquals("aliases/public/b", edges.get(1).target().getUrl());
    }

    @Test
    public void testAliasTargetIsFoundByTypeAndName() {
        givenPlatformModel("m");

        DiscoveredEdge edge = onlyEdgeOf(newDiscovery().discover(aliasTargeting("models/m")));

        assertEquals("/target/path", edge.pointer());
        assertNull(edge.status());
        assertEquals(ResourceTypes.MODEL, typeOf(edge));
        assertEquals("models/platform/m", edge.target().getUrl());
    }

    @Test
    public void testAliasTargetThatOnlyTheFileDefinesIsEdgeToTheEntity() {
        givenFileOnlyModel("fm");

        DiscoveredEdge edge = onlyEdgeOf(newDiscovery().discover(aliasTargeting("models/fm")));

        assertNull(edge.status());
        assertTrue(FileConfigEntities.isFile(edge.target()));
        assertEquals("fm", edge.target().getName());
    }

    @Test
    public void testAliasTargetThatIsStoredResourceIsClassifiedAsUrl() {
        DiscoveredEdge edge = onlyEdgeOf(newDiscovery().discover(aliasTargeting("applications/public/team/a")));

        assertNull(edge.status(), "a candidate: the walk still has to authorize and read it");
        assertEquals(ResourceTypes.APPLICATION, typeOf(edge));
        assertEquals("applications/public/team/a", edge.target().getUrl());
    }

    @Test
    public void testAliasTargetThatNamesNothingIsMissing() {
        DiscoveredEdge edge = onlyEdgeOf(newDiscovery().discover(aliasTargeting("models/gone")));

        assertEquals(EdgeStatus.MISSING, edge.status());
    }

    @Test
    public void testAliasTargetOfRouterIsEdgeToIt() {
        givenPlatformRouter("r");

        DiscoveredEdge edge = onlyEdgeOf(newDiscovery().discover(aliasTargeting("routers/r")));

        assertNull(edge.status());
        assertEquals(ResourceTypes.ROUTER, typeOf(edge));
    }

    @Test
    public void testAliasTargetOfAnotherFormIsNotFollowed() {
        givenPlatformAlias("x");

        for (String path : List.of("aliases/platform/x", "aliases/x", "models/public/m", "applications/public/team/", "garbage")) {
            assertEquals(EdgeStatus.UNSUPPORTED, onlyEdgeOf(newDiscovery().discover(aliasTargeting(path))).status(), path);
        }
        assertEquals(EdgeStatus.MISSING, onlyEdgeOf(newDiscovery().discover(new Alias())).status(), "an alias without a target");
    }

    @Test
    public void testAliasReadsOnlyItsTargetAndItsIcon() {
        givenPlatformInterceptor("i");
        givenPlatformApplication("d");
        givenPlatformModel("m");
        Alias alias = aliasTargeting("models/m");
        alias.setInterceptors(List.of("i"));
        alias.setDependencies(List.of("applications/platform/d"));
        alias.setIconUrl("files/public/a/icon.png");

        List<DiscoveredEdge> edges = newDiscovery().discover(alias).edges();

        assertEquals(List.of("/target/path", "/icon_url"), edges.stream().map(DiscoveredEdge::pointer).toList(),
                "the other fields of a Deployment do not apply to an alias");
    }

    @Test
    public void testLinkOfAnotherFormOrWithFolderInItsPathIsNotFollowed() {
        givenPlatformModel("gpt");
        givenPlatformApplication("a");

        List<DiscoveredEdge> edges = newDiscovery().discover(routerLinking("models/platform/team/gpt", "toolsets/platform/t", "models/public/m",
                "applications/platform/team/a")).edges();

        assertEquals(List.of(EdgeStatus.UNSUPPORTED, EdgeStatus.UNSUPPORTED, EdgeStatus.UNSUPPORTED, EdgeStatus.UNSUPPORTED),
                edges.stream().map(DiscoveredEdge::status).toList(), "the name of a longer path is not taken from its last segment");
    }

    @Test
    public void testLinkToDeploymentThatNothingHoldsIsMissing() {
        DiscoveredEdge edge = onlyEdgeOf(newDiscovery().discover(routerLinking("models/platform/gone")));

        assertEquals(EdgeStatus.MISSING, edge.status());
    }

    @Test
    public void testLinkWhoseNameAnotherTypeHoldsIsNotFollowed() {
        givenPlatformApplication("x");

        DiscoveredEdge edge = onlyEdgeOf(newDiscovery().discover(routerLinking("models/platform/x")));

        assertEquals(EdgeStatus.MISSING, edge.status(), "the type of the URL decides: there is no Model x");
    }

    @Test
    public void testLinkWithoutTargetOrWithExternalUrlShortNameOrMalformedUrlIsNotFollowed() {
        Router router = routerLinking("https://example.com/x", "models/platform/m", "m", "models/platform/%ZZ", "");
        router.getResourceDependencies().get(1).setTarget(null);

        List<DiscoveredEdge> edges = newDiscovery().discover(router).edges();

        assertEquals(List.of(EdgeStatus.EXTERNAL, EdgeStatus.MISSING, EdgeStatus.UNSUPPORTED, EdgeStatus.UNSUPPORTED, EdgeStatus.MISSING),
                edges.stream().map(DiscoveredEdge::status).toList());
    }

    @Test
    public void testEntryThatIsNotDelegatedLinkIsNotAnEdge() {
        givenPlatformModel("m");
        Router router = routerLinking("models/platform/m", "models/platform/m", "*");
        router.getResourceDependencies().get(0).setDelegate(false);
        router.getResourceDependencies().get(2).setDelegate(false);
        router.getResourceDependencies().add(null);

        List<DiscoveredEdge> edges = newDiscovery().discover(router).edges();

        assertEquals(List.of("/resource_dependencies/1/target/url"), edges.stream().map(DiscoveredEdge::pointer).toList(),
                "only the entry that is a delegated link is a reference");
        assertNull(edges.get(0).status());
    }

    private static final List<ResourceTypes> OTHER_DEPLOYMENTS = List.of(ResourceTypes.MODEL, ResourceTypes.INTERCEPTOR);

    @Test
    public void testModelAndInterceptorProduceTheEdgesOfEveryKind() {
        givenPlatformInterceptor("i");
        givenPlatformApplication("dep-app");
        givenPlatformSchema(ResourceTypes.CATALOG_SCHEMA, "catalog-blob", CATALOG_ID);
        for (ResourceTypes type : OTHER_DEPLOYMENTS) {
            Deployment deployment = deploymentOf(type);
            deployment.setInterceptors(List.of("i"));
            deployment.setDependencies(List.of("dep-app", "applications/platform/other"));
            deployment.setCatalogSchemaId(URI.create(CATALOG_ID));
            deployment.setIconUrl("files/public/icons/a.png");
            givenCatalogMarkers(deployment, resourceMarker("/tool", "models/platform/t"));

            List<DiscoveredEdge> edges = newDiscovery().discover(deployment).edges();

            assertEquals(List.of("/interceptors/0", "/dependencies/0", "/dependencies/1", "/catalog_schema_id", "/icon_url",
                            "/catalog_properties/tool"),
                    edges.stream().map(DiscoveredEdge::pointer).toList(), type.name());
            assertNull(edges.get(0).status(), type.name());
            assertEquals(ResourceTypes.INTERCEPTOR, typeOf(edges.get(0)), type.name());
            assertFalse(FileConfigEntities.isFile(edges.get(1).target()), type.name());
            assertEquals(ResourceTypes.APPLICATION, typeOf(edges.get(2)), type.name());
            assertEquals(ResourceTypes.CATALOG_SCHEMA, typeOf(edges.get(3)), type.name());
            assertEquals(ResourceTypes.FILE, typeOf(edges.get(4)), type.name());
            assertEquals(ResourceTypes.MODEL, typeOf(edges.get(5)), type.name());
        }
    }
}
