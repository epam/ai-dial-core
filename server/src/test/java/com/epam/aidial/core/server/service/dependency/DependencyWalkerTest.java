package com.epam.aidial.core.server.service.dependency;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Interceptor;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.config.Router;
import com.epam.aidial.core.server.config.ConfigState;
import com.epam.aidial.core.server.config.InvalidEntityRecord;
import com.epam.aidial.core.server.config.MergedConfigStore;
import com.epam.aidial.core.server.config.PlatformBlobPaths;
import com.epam.aidial.core.server.config.PlatformBlobPathsTestSupport;
import com.epam.aidial.core.server.security.EncryptionService;
import com.epam.aidial.core.server.service.ApplicationSchemaService;
import com.epam.aidial.core.server.service.CatalogSchemaService;
import com.epam.aidial.core.server.service.ReferenceSchema;
import com.epam.aidial.core.server.service.resource.ComplexResourceService;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.server.validation.DialFileKeyword;
import com.epam.aidial.core.server.validation.DialMetaKeyword;
import com.epam.aidial.core.server.validation.DialResourceKeyKeyword;
import com.epam.aidial.core.server.validation.ReferenceSchemaFactory;
import com.epam.aidial.core.storage.data.MetadataBase;
import com.epam.aidial.core.storage.data.ResourceFolderMetadata;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import static com.epam.aidial.core.metaschemas.MetaSchemaHolder.getMetaschemaBuilder;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * The walk on a fake storage: the answer holds every resource that the roots reach once, whatever the shape of the graph, in breadth first
 * order, and one edge for each pair of resources with every pointer; a resource is read once however many roots reach it; and a reference
 * that is not followed is one log record without its value.
 */
@ExtendWith(MockitoExtension.class)
public class DependencyWalkerTest {

    private static final DependencyAccessPolicy ADMIN = new AdminAccessPolicy(new UserAccessPolicy(targets -> Map.of(), List.of()));
    private static final JsonSchemaFactory CATALOG_SCHEMA_FACTORY = ReferenceSchemaFactory.of(getMetaschemaBuilder()
            .keyword(new DialMetaKeyword())
            .keyword(new DialFileKeyword())
            .keyword(new DialResourceKeyKeyword())
            .build());

    @Mock
    private ResourceService resourceService;
    @Mock
    private ComplexResourceService complexResourceService;
    @Mock
    private ApplicationSchemaService schemaService;
    @Mock
    private CatalogSchemaService catalogSchemaService;
    @Mock
    private EncryptionService encryptionService;

    /** The stored bodies by the URL of the resource, and the URLs of the bodies in the order in which they were read. */
    private final Map<String, String> stored = new HashMap<>();
    private final List<String> reads = new ArrayList<>();
    private final List<String> existenceChecks = new ArrayList<>();
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger walkerLog = (Logger) LoggerFactory.getLogger(DependencyWalker.class);
    private Level originalWalkerLevel;

    @BeforeEach
    void setUp() {
        // a schema that marks nothing, so that a test of an Application with properties and a schema id need not stub it: an unstubbed mock
        // answers null, which discovery would dereference
        ReferenceSchema schemaWithoutMarkers = new ReferenceSchema(CATALOG_SCHEMA_FACTORY.getSchema("{\"type\":\"object\"}"), null);
        lenient().when(schemaService.buildReferenceSchema(any(URI.class), any(Config.class))).thenReturn(schemaWithoutMarkers);
        lenient().when(catalogSchemaService.buildReferenceSchema(any(URI.class), any(Config.class))).thenReturn(schemaWithoutMarkers);
        lenient().when(resourceService.hasResource(any())).thenAnswer(invocation -> {
            String url = ((ResourceDescriptor) invocation.getArgument(0)).getUrl();
            existenceChecks.add(url);
            return stored.containsKey(url);
        });
        lenient().when(resourceService.getResource(any(ResourceDescriptor.class))).thenAnswer(invocation -> {
            String url = ((ResourceDescriptor) invocation.getArgument(0)).getUrl();
            String body = stored.get(url);
            if (body != null) {
                reads.add(url);
            }
            return body;
        });
        // the platform blob paths scan the folder of a type: the stored resources of the platform are what it finds
        lenient().when(resourceService.getFolderMetadata(any(), any(), anyInt(), eq(true))).thenAnswer(invocation -> {
            ResourceDescriptor folder = invocation.getArgument(0);
            String prefix = ((ResourceTypes) folder.getType()).urlSegment() + "/platform/";
            List<MetadataBase> items = stored.keySet().stream().filter(url -> url.startsWith(prefix))
                    .map(url -> (MetadataBase) new ResourceItemMetadata(ResourceDescriptorFactory.fromAnyUrl(url, encryptionService))).toList();
            return new ResourceFolderMetadata(folder, items, null);
        });
        logs.start();
        walkerLog.addAppender(logs);
        originalWalkerLevel = walkerLog.getLevel();
        walkerLog.setLevel(Level.DEBUG);
    }

    @AfterEach
    void detachLog() {
        walkerLog.detachAppender(logs);
        walkerLog.setLevel(originalWalkerLevel);
    }

    /** The admin policy with a filter on what it lists and a hook that runs for every call of a level. */
    private static final class WrappedPolicy implements DependencyAccessPolicy {
        private final DependencyAccessPolicy delegate = new AdminAccessPolicy(new UserAccessPolicy(targets -> Map.of(), List.of()));
        private final UnaryOperator<Set<ResourceDescriptor>> filter;
        private final Runnable onCall;
        /** The configuration that every call of a level was given. */
        private final List<ConfigState> snapshots = new ArrayList<>();

        private WrappedPolicy(UnaryOperator<Set<ResourceDescriptor>> filter, Runnable onCall) {
            this.filter = filter;
            this.onCall = onCall;
        }

        @Override
        public Set<ResourceDescriptor> selectAllowedRoots(Set<ResourceDescriptor> roots) {
            return delegate.selectAllowedRoots(roots);
        }

        @Override
        public boolean isSupported(ResourceDescriptor target) {
            return delegate.isSupported(target);
        }

        @Override
        public Set<ResourceDescriptor> selectListable(Set<ResourceDescriptor> targets, ConfigState configuration) {
            onCall.run();
            snapshots.add(configuration);
            return filter.apply(delegate.selectListable(targets, configuration));
        }

        @Override
        public boolean isBodyReadable(ResourceDescriptor listed) {
            return delegate.isBodyReadable(listed);
        }
    }

    private static ResourceDescriptor descriptor(ResourceTypes type, String bucket, String location, String path) {
        return ResourceDescriptorFactory.fromDecoded(type, bucket, location, path);
    }

    private static ResourceDescriptor platformApp(String name) {
        return descriptor(ResourceTypes.APPLICATION, "platform", "platform/", name);
    }

    /** A name is the Application of that name in the platform, a name that starts with a tilde is a short name, anything else is a URL. */
    private static String urlOf(String name) {
        if (name.startsWith("~")) {
            return name.substring(1);
        }
        return name.contains("/") ? name : "applications/platform/" + name;
    }

    private static String dependencies(String... dependencies) {
        List<String> urls = new ArrayList<>();
        for (String dependency : dependencies) {
            urls.add("\"" + urlOf(dependency) + "\"");
        }
        return "\"dependencies\":[" + String.join(",", urls) + "]";
    }

    private void app(String name, String... dependencies) {
        stored.put("applications/platform/" + name, "{\"endpoint\":\"http://" + name + ".invalid\"," + dependencies(dependencies) + "}");
    }

    private void model(String name, String... dependencies) {
        stored.put("models/platform/" + name,
                "{\"type\":\"chat\",\"displayName\":\"M\",\"endpoint\":\"http://" + name + ".invalid/v1\"," + dependencies(dependencies) + "}");
    }

    private void toolSet(String name, String... dependencies) {
        stored.put("toolsets/platform/" + name, "{\"endpoint\":\"http://" + name + ".invalid/mcp\"," + dependencies(dependencies) + "}");
    }

    private static ResourceDescriptor platformRouter(String name) {
        return descriptor(ResourceTypes.ROUTER, "platform", "platform/", name);
    }

    private static ResourceDescriptor platformAlias(String name) {
        return descriptor(ResourceTypes.ALIAS, "platform", "platform/", name);
    }

    private static ResourceDescriptor publicAlias(String name) {
        return descriptor(ResourceTypes.ALIAS, "public", "public/", name);
    }

    /** A Router whose {@code resource_dependencies} are delegated links to these URLs, as the configuration allows them. */
    private void router(String name, String... linkUrls) {
        stored.put("routers/platform/" + name, RouterTestBodies.routerBody(linkUrls));
    }

    /** A platform alias whose target is this path. */
    private void alias(String name, String targetPath) {
        stored.put("aliases/platform/" + name, "{\"target\":{\"path\":\"" + targetPath + "\"}}");
    }

    private void file(String path) {
        stored.put("files/public/" + path, "bytes");
    }

    private DependencyWalker walker() {
        return walker(Config::new, () -> null);
    }

    private DependencyWalker walker(Supplier<Config> configSource, Supplier<Config> fileConfigSource) {
        return walker(configSource, fileConfigSource, Map.of());
    }

    private DependencyWalker walker(Supplier<Config> configSource, Supplier<Config> fileConfigSource,
                                    Map<ResourceTypes, Map<String, InvalidEntityRecord>> invalidEntities) {
        return walker(configSource, fileConfigSource, invalidEntities,
                new DependencyListSettings(DependencyListSettings.DEFAULT_MAX_RESOURCES, DependencyListSettings.DEFAULT_MAX_REFERENCES));
    }

    private DependencyWalker walker(Supplier<Config> configSource, Supplier<Config> fileConfigSource,
                                    Map<ResourceTypes, Map<String, InvalidEntityRecord>> invalidEntities, DependencyListSettings settings) {
        PlatformBlobPaths platformBlobPaths = PlatformBlobPathsTestSupport.createScanning(resourceService);
        return new DependencyWalker(() -> new ConfigState(configSource.get(), fileConfigSource.get(), invalidEntities, platformBlobPaths),
                resourceService, schemaService, catalogSchemaService, encryptionService, complexResourceService, settings);
    }

    private DependencyWalker walkerWithLimit(int maxResources) {
        return walker(Config::new, () -> null, Map.of(), new DependencyListSettings(maxResources, DependencyListSettings.DEFAULT_MAX_REFERENCES));
    }

    private DependencyWalker walkerWithReferenceLimit(int maxReferences) {
        return walker(Config::new, () -> null, Map.of(), new DependencyListSettings(DependencyListSettings.DEFAULT_MAX_RESOURCES, maxReferences));
    }

    private DependencyGraphResponse walk(String... roots) {
        return walk(walker(), ADMIN, roots);
    }

    private static DependencyGraphResponse walk(DependencyWalker walker, DependencyAccessPolicy policy, String... roots) {
        List<ResourceDescriptor> descriptors = new ArrayList<>();
        for (String root : roots) {
            descriptors.add(platformApp(root));
        }
        return walker.walk(descriptors, policy);
    }

    /** A node as {@code type:name}, which says what it is without a URL. */
    private static String label(DependencyNode node) {
        return node.type() + ":" + node.name();
    }

    /** Every node, in the order of the answer. */
    private static List<String> nodesOf(DependencyGraphResponse response) {
        return response.nodes().stream().map(DependencyWalkerTest::label).toList();
    }

    /** The nodes that are not roots, in the order of the answer: what the roots reach. */
    private static List<String> dependenciesOf(DependencyGraphResponse response) {
        List<String> dependencies = new ArrayList<>();
        for (DependencyNode node : response.nodes()) {
            if (!response.roots().contains(node.id())) {
                dependencies.add(label(node));
            }
        }
        return dependencies;
    }

    /** Each edge as {@code from -> to [pointers]}, in the order of the answer. */
    private static List<String> edgesOf(DependencyGraphResponse response) {
        return response.edges().stream()
                .map(edge -> label(response.nodes().get(edge.from())) + " -> " + label(response.nodes().get(edge.to())) + " " + edge.pointers())
                .toList();
    }

    private List<String> warnings() {
        return logs.list.stream().filter(event -> event.getLevel() == Level.WARN).map(ILoggingEvent::getFormattedMessage).toList();
    }

    @Test
    void testRootNamedTwiceIsOneRootAndOneNode() {
        app("a");

        DependencyGraphResponse response = walk("a", "a");

        assertEquals(List.of(0), response.roots());
        assertEquals(1, response.nodes().size());
    }

    @Test
    void testSeveralRootsAreTheFirstNodesInTheOrderOfTheRequest() {
        app("a");
        app("b");

        DependencyGraphResponse response = walk("b", "a");

        assertEquals(List.of(0, 1), response.roots());
        assertEquals(List.of("applications/platform/b", "applications/platform/a"), response.nodes().stream().map(DependencyNode::url).toList());
    }

    @Test
    void testApplicationWithoutDependenciesIsOneNodeAndNoEdge() {
        app("a");

        DependencyGraphResponse response = walk("a");

        assertEquals(List.of(0), response.roots());
        assertEquals(List.of(new DependencyNode(0, "application", "applications/platform/a", "a", "platform")), response.nodes());
        assertEquals(List.of(), response.edges());
    }

    @Test
    void testTwoRootsWithSharedDependenciesAreSevenNodesAndEightEdges() {
        String schemaId = "https://dial.example/schemas/quick-app";
        stored.put("schemas/platform/quick-app", "{\"$id\":\"" + schemaId + "\"}");
        stored.put("applications/platform/support-bot", "{\"endpoint\":\"http://s.invalid\",\"application_type_schema_id\":\"" + schemaId + "\","
                + "\"interceptors\":[\"pii-filter\"],\"dependencies\":[\"applications/platform/summarizer\"],"
                + "\"icon_url\":\"files/public/team/support-bot/icon.png\"}");
        file("team/support-bot/icon.png");
        stored.put("applications/platform/summarizer", "{\"endpoint\":\"http://m.invalid\",\"application_type_schema_id\":\"" + schemaId + "\","
                + "\"interceptors\":[\"pii-filter\"],\"dependencies\":[\"models/platform/gpt-4o\"],"
                + "\"application_properties\":{\"model\":\"models/platform/gpt-4o\"}}");
        model("gpt-4o");
        JsonSchema applicationSchema = CATALOG_SCHEMA_FACTORY.getSchema(
                "{\"type\":\"object\",\"properties\":{\"model\":{\"type\":\"string\",\"dial:resource\":true}}}");
        lenient().when(schemaService.buildReferenceSchema(any(URI.class), any(Config.class))).thenReturn(new ReferenceSchema(applicationSchema, null));
        Interceptor piiFilter = new Interceptor();
        piiFilter.setDependencies(List.of("gpt-4o-mini"));
        Config merged = new Config();
        Config file = new Config();
        for (Config config : List.of(merged, file)) {
            config.setInterceptors(Map.of("pii-filter", piiFilter));
            config.setModels(Map.of("gpt-4o-mini", new Model()));
            config.setApplicationTypeSchemas(new LinkedHashMap<>());
            config.setCatalogSchemas(new LinkedHashMap<>());
        }
        // the merged configuration holds the schema of the platform blob; the file configuration does not
        merged.getApplicationTypeSchemas().put(schemaId, "{\"$id\":\"" + schemaId + "\"}");

        DependencyGraphResponse response = walk(walker(() -> merged, () -> file), ADMIN, "support-bot", "summarizer");

        assertEquals(List.of(0, 1), response.roots());
        assertEquals(List.of("application:support-bot", "application:summarizer", "application-type-schema:quick-app", "interceptor:pii-filter",
                "file:icon.png", "model:gpt-4o", "model:gpt-4o-mini"), nodesOf(response));
        assertEquals(List.of(
                "application:support-bot -> application:summarizer [/dependencies/0]",
                "application:support-bot -> application-type-schema:quick-app [/application_type_schema_id]",
                "application:support-bot -> interceptor:pii-filter [/interceptors/0]",
                "application:support-bot -> file:icon.png [/icon_url]",
                "application:summarizer -> application-type-schema:quick-app [/application_type_schema_id]",
                "application:summarizer -> interceptor:pii-filter [/interceptors/0]",
                "application:summarizer -> model:gpt-4o [/application_properties/model, /dependencies/0]",
                "interceptor:pii-filter -> model:gpt-4o-mini [/dependencies/0]"), edgesOf(response));
        assertEquals(new DependencyNode(3, "interceptor", null, "pii-filter", "file"), response.nodes().get(3));
        assertEquals(new DependencyNode(4, "file", "files/public/team/support-bot/icon.png", "icon.png", "public"), response.nodes().get(4));
    }

    @Test
    void testPlatformBlobThatTheMergedConfigurationSkippedIsMissingForDependencyAndStillExaminedAsRoot() {
        app("a", "applications/platform/skipped");
        app("skipped", "models/platform/m");
        model("m");
        String canonicalId = MergedConfigStore.canonicalId(ResourceTypes.APPLICATION, "platform", "skipped");
        DependencyWalker walker = walker(Config::new, () -> null, Map.of(ResourceTypes.APPLICATION,
                Map.of(canonicalId, new InvalidEntityRecord("skipped", canonicalId, "validation", List.of(), "api", null))));

        DependencyGraphResponse dependency = walk(walker, ADMIN, "a");
        assertEquals(List.of(), dependenciesOf(dependency));
        assertEquals(List.of(), dependency.edges(), "no edge to what was not listed");
        assertFalse(reads.contains("applications/platform/skipped"), "a skipped blob is not read");
        assertEquals(List.of("model:m"), dependenciesOf(walk(walker, ADMIN, "skipped")), "a selected Application is still examined");
    }

    @Test
    void testSkippedPlatformModelIsMissingForDependencyAndStillExaminedAsRoot() {
        app("a", "models/platform/skipped");
        model("skipped", "interceptors/platform/i");
        stored.put("interceptors/platform/i", "{\"endpoint\":\"http://i.invalid\"}");
        String canonicalId = MergedConfigStore.canonicalId(ResourceTypes.MODEL, "platform", "skipped");
        DependencyWalker walker = walker(Config::new, () -> null, Map.of(ResourceTypes.MODEL,
                Map.of(canonicalId, new InvalidEntityRecord("skipped", canonicalId, "validation", List.of(), "api", null))));

        DependencyGraphResponse dependency = walk(walker, ADMIN, "a");

        assertEquals(List.of(), dependenciesOf(dependency), "reached as a dependency the skipped blob is missing");
        assertFalse(reads.contains("models/platform/skipped"), "and it is not read");

        DependencyGraphResponse root = walker.walk(List.of(descriptor(ResourceTypes.MODEL, "platform", "platform/", "skipped")), ADMIN);

        assertEquals(List.of("model:skipped", "interceptor:i"), nodesOf(root), "named as a root it is examined");
        assertEquals(List.of("model:skipped -> interceptor:i [/dependencies/0]"), edgesOf(root));
    }

    @Test
    void testDependencyWhoseBodyCannotBeBoundIsListedAndDoesNotFailTheWalk() {
        app("a", "broken", "ok");
        stored.put("applications/platform/broken", "not json SECRET-VALUE");
        app("ok");

        DependencyGraphResponse response = walk("a");

        assertEquals(List.of("application:broken", "application:ok"), dependenciesOf(response));
        assertEquals(List.of("application:a -> application:broken [/dependencies/0]", "application:a -> application:ok [/dependencies/1]"),
                edgesOf(response), "listed, with nothing followed through it");
        assertFalse(logs.list.stream().anyMatch(event -> event.getFormattedMessage().contains("SECRET-VALUE")));
    }

    @Test
    void testToolSetIsExaminedAndItsReferencesAreListed() {
        app("a", "toolsets/platform/t");
        toolSet("t", "files/public/icon.png", "models/platform/m");
        file("icon.png");
        model("m");

        DependencyGraphResponse response = walk("a");

        assertEquals(List.of("toolset:t", "file:icon.png", "model:m"), dependenciesOf(response));
        assertEquals(List.of("application:a -> toolset:t [/dependencies/0]", "toolset:t -> file:icon.png [/dependencies/0]",
                "toolset:t -> model:m [/dependencies/1]"), edgesOf(response));
        assertTrue(reads.contains("toolsets/platform/t"), "the body of a ToolSet is read to find its references");
    }

    @Test
    void testRootWhoseBodyCannotBeBoundFailsWithAnInternalErrorAndTheLogNamesTheResourceButNoValue() {
        for (String body : List.of("{ sk-abc123 not json", "[\"sk-abc123\"]", "\"sk-abc123\"", "{\"dependencies\":\"sk-abc123\"}")) {
            stored.put("applications/platform/a", body);

            HttpException failure = assertThrows(HttpException.class, () -> walk("a"), body);

            assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, failure.getStatus());
            assertFalse(failure.getMessage().contains("sk-abc123"), "no value of the body in the message");
            assertNull(failure.getCause(), "no cause, whose message can quote the body");
        }
        assertTrue(warnings().stream().anyMatch(line -> line.contains("application:platform:a") && line.contains("cannot be bound")),
                "the operator is told which resource failed and why: " + warnings());
        assertFalse(warnings().toString().contains("sk-abc123"), "no value of the body in the log");
    }

    @Test
    void testCycleBetweenTwoApplicationsIsTwoNodesAndAnEdgeEachWay() {
        app("a", "b");
        app("b", "a");

        DependencyGraphResponse response = walk("a");

        assertEquals(List.of("application:a", "application:b"), nodesOf(response));
        assertEquals(List.of("application:a -> application:b [/dependencies/0]", "application:b -> application:a [/dependencies/0]"),
                edgesOf(response));
    }

    @Test
    void testCycleBetweenModelAndInterceptorListsEachOnce() {
        app("a", "models/platform/m");
        stored.put("models/platform/m", "{\"type\":\"chat\",\"displayName\":\"M\",\"endpoint\":\"http://m.invalid/v1\","
                + dependencies("interceptors/platform/i") + "}");
        stored.put("interceptors/platform/i", "{\"endpoint\":\"http://i.invalid\"," + dependencies("models/platform/m") + "}");

        DependencyGraphResponse response = walk("a");

        assertEquals(List.of("application:a", "model:m", "interceptor:i"), nodesOf(response));
        assertEquals(List.of("application:a -> model:m [/dependencies/0]", "model:m -> interceptor:i [/dependencies/0]",
                "interceptor:i -> model:m [/dependencies/0]"), edgesOf(response));
    }

    @Test
    void testDiamondIsOneNodeWithTwoEdgesInto() {
        app("root", "left", "right");
        app("left", "models/platform/m");
        app("right", "models/platform/m");
        model("m");

        DependencyGraphResponse response = walk("root");

        assertEquals(List.of("application:root", "application:left", "application:right", "model:m"), nodesOf(response));
        assertEquals(List.of("application:root -> application:left [/dependencies/0]", "application:root -> application:right [/dependencies/1]",
                "application:left -> model:m [/dependencies/0]", "application:right -> model:m [/dependencies/0]"), edgesOf(response));
    }

    @Test
    void testRootThatAnotherRootNeedsIsOneNodeWhateverTheOrderOfTheRequest() {
        app("a", "b");
        app("b", "models/platform/m");
        model("m");

        DependencyGraphResponse namedFirst = walk("a", "b");

        assertEquals(List.of(0, 1), namedFirst.roots());
        assertEquals(List.of("application:a", "application:b", "model:m"), nodesOf(namedFirst));
        assertEquals(List.of("application:a -> application:b [/dependencies/0]", "application:b -> model:m [/dependencies/0]"), edgesOf(namedFirst));

        DependencyGraphResponse namedLast = walk("b", "a");

        assertEquals(List.of(0, 1), namedLast.roots(), "the roots keep their place in the request");
        assertEquals(List.of("application:b", "application:a", "model:m"), nodesOf(namedLast));
        assertEquals(List.of("application:b -> model:m [/dependencies/0]", "application:a -> application:b [/dependencies/0]"), edgesOf(namedLast));
    }

    @Test
    void testResourceThatTwoRootsReachIsOneNodeWhateverThePathAndIsReadOnce() {
        app("first", "models/platform/m");
        app("second", "via");
        app("via", "models/platform/m");
        model("m");

        DependencyGraphResponse response = walk("first", "second");

        assertEquals(1, nodesOf(response).stream().filter("model:m"::equals).count());
        assertEquals(List.of("application:first -> model:m [/dependencies/0]", "application:second -> application:via [/dependencies/0]",
                "application:via -> model:m [/dependencies/0]"), edgesOf(response));
        assertEquals(1, reads.stream().filter("models/platform/m"::equals).count(), "read once: " + reads);
    }

    @Test
    void testOrderIsBreadthFirstInTheOrderOfTheReferences() {
        app("root", "x", "y");
        app("x", "z");
        app("y");
        app("z");

        assertEquals(List.of("application:root", "application:x", "application:y", "application:z"), nodesOf(walk("root")));
    }

    @Test
    void testFolderTakesItsPlaceRightAfterTheResourceThatNamesItAheadOfTheNextLevel() {
        app("root", "x", "files/public/d/", "y");
        app("x", "z");
        app("y");
        app("z");

        assertEquals(List.of("application:root", "file:d", "application:x", "application:y", "application:z"), nodesOf(walk("root")));
    }

    @Test
    void testFolderComesAheadOfLaterSiblingOfTheResourceThatNamesIt() {
        app("root", "x", "y");
        app("x", "files/public/d/");
        app("y");

        assertEquals(List.of("application:root", "application:x", "file:d", "application:y"), nodesOf(walk("root")));
    }

    @Test
    void testFolderOfFirstRootStandsBetweenTheRootsAndRootsNamesThem() {
        app("a", "files/public/d/");
        app("b");

        DependencyGraphResponse response = walk("a", "b");

        assertEquals(List.of("application:a", "file:d", "application:b"), nodesOf(response));
        assertEquals(List.of(0, 2), response.roots(), "the roots are found by roots, not as the first nodes");
    }

    @Test
    void testModelToInterceptorToFile() {
        app("a", "models/platform/m");
        stored.put("models/platform/m", "{\"type\":\"chat\",\"displayName\":\"M\",\"endpoint\":\"http://m.invalid/v1\","
                + "\"icon_url\":\"files/public/a/t.png\"," + dependencies("interceptors/platform/i") + "}");
        stored.put("interceptors/platform/i", "{\"endpoint\":\"http://i.invalid\"}");
        file("a/t.png");

        DependencyGraphResponse response = walk("a");

        assertEquals(List.of("model:m", "interceptor:i", "file:t.png"), dependenciesOf(response));
        assertEquals(List.of("application:a -> model:m [/dependencies/0]", "model:m -> interceptor:i [/dependencies/0]",
                "model:m -> file:t.png [/icon_url]"), edgesOf(response));
        assertEquals(new DependencyNode(3, "file", "files/public/a/t.png", "t.png", "public"), response.nodes().get(3));
    }

    @Test
    void testLeafIsNotExaminedOnlyCheckedForExistence() {
        app("a", "prompts/public/p");
        stored.put("prompts/public/p", "{\"content\":\"" + urlOf("z") + "\"}");
        app("z");

        DependencyGraphResponse response = walk("a");

        assertEquals(List.of("prompt:p"), dependenciesOf(response), "the text of a Prompt names no reference");
        assertFalse(reads.contains("prompts/public/p"), "the body of a leaf is not read: " + reads);
        assertTrue(existenceChecks.contains("prompts/public/p"));
    }

    @Test
    void testMissingDependencyIsNotNodeHasNoEdgeAndIsLoggedWithItsReferrer() {
        app("a", "models/platform/gone", "files/public/gone.png");

        DependencyGraphResponse response = walk("a");

        assertEquals(List.of("application:a"), nodesOf(response));
        assertEquals(List.of(), response.edges());
        assertEquals(2, warnings().size(), warnings().toString());
        assertTrue(warnings().get(0).contains("resource=application:platform:a pointer=/dependencies/0 reason=missing"), warnings().toString());
        assertTrue(warnings().get(1).contains("pointer=/dependencies/1 reason=missing"), warnings().toString());
    }

    @Test
    void testMissingTargetThatSeveralReferencesNameIsLoggedOnceUnderTheFirstOne() {
        app("a", "b", "models/platform/gone");
        app("b", "models/platform/gone", "models/platform/gone");

        DependencyGraphResponse response = walk("a");

        assertEquals(1, warnings().size(), warnings().toString());
        assertTrue(warnings().get(0).contains("resource=application:platform:a pointer=/dependencies/1 reason=missing"), warnings().toString());
        assertEquals(List.of("application:a -> application:b [/dependencies/0]"), edgesOf(response));
    }

    @Test
    void testExternalUrlIsLoggedAtInfoWithItsReasonAndProducesNoNodeAndNoEdge() {
        stored.put("applications/platform/a", "{\"endpoint\":\"http://a.invalid\",\"dependencies\":[\"https://example.com/x\"]}");

        DependencyGraphResponse response = walk("a");

        assertEquals(List.of(), warnings());
        assertEquals(1, response.nodes().size());
        assertEquals(List.of(), response.edges());
        assertTrue(eventsAt(Level.INFO).stream()
                        .anyMatch(message -> message.contains("resource=application:platform:a pointer=/dependencies/0 reason=external")),
                eventsAt(Level.INFO).toString());
    }

    @Test
    void testValueThatDoesNotMatchItsSchemaIsLoggedAsIncompleteWithItsPointerAndNotItsValue() {
        ReferenceSchema schema = new ReferenceSchema(CATALOG_SCHEMA_FACTORY.getSchema(
                "{\"type\":\"object\",\"properties\":{\"x\":{\"type\":\"string\"}}}"), null);
        when(schemaService.buildReferenceSchema(any(URI.class), any(Config.class))).thenReturn(schema);
        stored.put("applications/platform/a", "{\"endpoint\":\"http://a.invalid\",\"application_type_schema_id\":\"https://dial.test/t\","
                + "\"application_properties\":{\"x\":12345}}");

        DependencyGraphResponse response = walk("a");

        assertEquals(List.of(), dependenciesOf(response));
        assertTrue(warnings().stream().anyMatch(message -> message.contains("application:platform:a")
                && message.contains("may be incomplete") && message.contains("instance-invalid at /application_properties/x")), warnings().toString());
        assertFalse(warnings().toString().contains("12345"), "the log holds the pointer and not the value");
    }

    @Test
    void testWalkThatReachesTheMostResourcesIsAnsweredAndOneMoreIsRefusedBeforeItIsRead() {
        int most = 5;
        for (int i = 0; i < most; i++) {
            if (i + 1 < most) {
                app("n" + i, "n" + (i + 1));
            } else {
                app("n" + i);
            }
        }
        DependencyWalker limited = walkerWithLimit(most);

        DependencyGraphResponse response = walk(limited, ADMIN, "n0");

        assertEquals(most, response.nodes().size(), "the root and what it reaches are the most resources");

        reads.clear();
        app("n" + (most - 1), "n" + most);
        app("n" + most);

        HttpException refused = assertThrows(HttpException.class, () -> walk(limited, ADMIN, "n0"));

        assertEquals(HttpStatus.BAD_REQUEST, refused.getStatus());
        assertTrue(refused.getMessage().contains(String.valueOf(most)), refused.getMessage());
        assertEquals(most, reads.size(), "the resource beyond the limit is not read");
    }

    @Test
    void testResourcesThatDoNotExistCountTowardsTheLimit() {
        int limit = 5;
        String[] missing = new String[limit];
        for (int i = 0; i < limit; i++) {
            missing[i] = "gone" + i;
        }
        app("a", missing);

        HttpException refused = assertThrows(HttpException.class, () -> walk(walkerWithLimit(limit), ADMIN, "a"));

        assertEquals(HttpStatus.BAD_REQUEST, refused.getStatus(), "the root and 5 resources that do not exist are 6 resources");
    }

    @Test
    void testResourceThatNamesMoreResourcesThanTheLimitIsRefusedBeforeItsTargetsAreReadOrAuthorized() {
        String[] named = new String[10];
        for (int i = 0; i < named.length; i++) {
            named[i] = "d" + i;
            app(named[i]);
        }
        app("a", named);
        int[] policyCalls = new int[1];
        DependencyAccessPolicy counting = new WrappedPolicy(allowed -> allowed, () -> policyCalls[0]++);

        HttpException refused = assertThrows(HttpException.class, () -> walk(walkerWithLimit(5), counting, "a"));

        assertEquals(HttpStatus.BAD_REQUEST, refused.getStatus());
        assertEquals(1, reads.size(), "only the root is read, none of the ten that it names");
        assertEquals(0, policyCalls[0], "the access policy is not asked about the ten");
    }

    @Test
    void testWalkThatHoldsTheMostReferencesIsAnsweredAndOneMoreIsRefused() {
        app("b");
        app("c");
        app("d");
        app("e");
        app("atLimit", "b", "c", "d", "e");
        app("overLimit", "b", "c", "d", "e", "b");
        DependencyWalker limited = walkerWithReferenceLimit(4);

        assertEquals(5, walk(limited, ADMIN, "atLimit").nodes().size(), "4 references are the most");
        HttpException refused = assertThrows(HttpException.class, () -> walk(limited, ADMIN, "overLimit"));

        assertEquals(HttpStatus.BAD_REQUEST, refused.getStatus());
        assertEquals("The request holds more than 4 references", refused.getMessage());
    }

    @Test
    void testReferencesThatAreNotFollowedCountToo() {
        stored.put("applications/platform/atLimit", "{\"endpoint\":\"http://a.invalid\",\"dependencies\":[\"https://example.com/1\","
                + "\"https://example.com/2\",\"https://example.com/3\"]}");
        stored.put("applications/platform/overLimit", "{\"endpoint\":\"http://a.invalid\",\"dependencies\":[\"https://example.com/1\","
                + "\"https://example.com/2\",\"https://example.com/3\",\"models/platform/gone\"]}");
        DependencyWalker limited = walkerWithReferenceLimit(3);

        assertEquals(1, walk(limited, ADMIN, "atLimit").nodes().size());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(HttpException.class, () -> walk(limited, ADMIN, "overLimit")).getStatus());
    }

    @Test
    void testReferencesOfAllTheResourcesOfWalkAreCountedTogether() {
        app("a", "b", "c");
        app("b", "c", "d");
        app("c");
        app("d");

        HttpException refused = assertThrows(HttpException.class, () -> walk(walkerWithReferenceLimit(3), ADMIN, "a"));

        assertEquals(HttpStatus.BAD_REQUEST, refused.getStatus(), "2 of a and 2 of b are 4 references");
        assertEquals(4, walk(walkerWithReferenceLimit(4), ADMIN, "a").edges().size(), "4 references are answered, as 4 edges");
    }

    @Test
    void testRouterNamedByDeploymentIsListedWithItsReferences() {
        app("a", "~r");
        stored.put("routers/platform/r", "{\"baseUrl\":\"http://r.invalid\",\"icon_url\":\"files/public/icons/r.png\"}");
        file("icons/r.png");
        Config config = new Config();
        config.setRouters(new HashMap<>(Map.of("r", new Router())));

        DependencyGraphResponse response = walk(walker(() -> config, () -> null), ADMIN, "a");

        assertEquals(List.of("application:a", "router:r", "file:r.png"), nodesOf(response));
        assertEquals(new DependencyNode(1, "router", "routers/platform/r", "r", "platform"), response.nodes().get(1));
        assertEquals(List.of("application:a -> router:r [/dependencies/0]", "router:r -> file:r.png [/icon_url]"), edgesOf(response));
    }

    @Test
    void testRoutersThatLinkEachOtherAreOneNodeEach() {
        router("r1", "routers/platform/r2");
        router("r2", "routers/platform/r1");
        Config config = new Config();
        config.setRouters(new HashMap<>(Map.of("r1", new Router(), "r2", new Router())));

        DependencyGraphResponse response = walker(() -> config, () -> null).walk(List.of(platformRouter("r1")), ADMIN);

        assertEquals(List.of("router:r1", "router:r2"), nodesOf(response));
        assertEquals(List.of("router:r1 -> router:r2 [/resource_dependencies/0/target/url]",
                "router:r2 -> router:r1 [/resource_dependencies/0/target/url]"), edgesOf(response));
    }

    @Test
    void testTwoLinksToOneTargetAreOneEdgeWithBothPointers() {
        router("r", "models/platform/m", "models/platform/m");
        model("m");
        Config config = new Config();
        config.setModels(new HashMap<>(Map.of("m", new Model())));

        DependencyGraphResponse response = walker(() -> config, () -> null).walk(List.of(platformRouter("r")), ADMIN);

        assertEquals(List.of("router:r", "model:m"), nodesOf(response));
        assertEquals(List.of("router:r -> model:m [/resource_dependencies/0/target/url, /resource_dependencies/1/target/url]"), edgesOf(response));
    }

    @Test
    void testLinkToModelThatOnlyTheFileDefinesIsNodeWithoutUrl() {
        router("r", "models/platform/fm");
        Config file = new Config();
        file.setModels(new HashMap<>(Map.of("fm", new Model())));

        DependencyGraphResponse response = walker(() -> file, () -> file).walk(List.of(platformRouter("r")), ADMIN);

        assertEquals(new DependencyNode(1, "model", null, "fm", "file"), response.nodes().get(1), "no blob lies at models/platform/fm");
        assertEquals(List.of(new DependencyEdge(0, 1, List.of("/resource_dependencies/0/target/url"))), response.edges());
    }

    @Test
    void testAliasNamedByDeploymentIsListedWithItsTarget() {
        app("a", "~fast");
        alias("fast", "models/m");
        model("m");
        Config config = new Config();
        config.setAliases(new HashMap<>(Map.of("fast", new Alias())));
        config.setModels(new HashMap<>(Map.of("m", new Model())));

        DependencyGraphResponse response = walk(walker(() -> config, () -> null), ADMIN, "a");

        assertEquals(List.of("application:a", "alias:fast", "model:m"), nodesOf(response));
        assertEquals(new DependencyNode(1, "alias", "aliases/platform/fast", "fast", "platform"), response.nodes().get(1));
        assertEquals(List.of("application:a -> alias:fast [/dependencies/0]", "alias:fast -> model:m [/target/path]"), edgesOf(response));
    }

    @Test
    void testRouterLinkedToAliasesListsThemWithTheirTargets() {
        router("r", "aliases/platform/a", "aliases/public/b");
        alias("a", "models/m");
        stored.put("aliases/public/b", "{\"target\":{\"path\":\"models/m\"}}");
        model("m");
        Config config = new Config();
        config.setAliases(new HashMap<>(Map.of("a", new Alias())));
        config.setModels(new HashMap<>(Map.of("m", new Model())));

        DependencyGraphResponse response = walker(() -> config, () -> null).walk(List.of(platformRouter("r")), ADMIN);

        assertEquals(List.of("router:r", "alias:a", "alias:b", "model:m"), nodesOf(response));
        assertEquals(List.of("router:r -> alias:a [/resource_dependencies/0/target/url]", "router:r -> alias:b [/resource_dependencies/1/target/url]",
                "alias:a -> model:m [/target/path]", "alias:b -> model:m [/target/path]"), edgesOf(response));
        assertEquals("public", response.nodes().get(2).origin());
        assertEquals(List.of(), warnings(), "a link to an alias is no longer a finding");
    }

    @Test
    void testAliasWithTargetThatDoesNotExistIsListedAndTheTargetIsLoggedAsMissing() {
        app("a", "~fast");
        alias("fast", "models/gone");
        Config config = new Config();
        config.setAliases(new HashMap<>(Map.of("fast", new Alias())));

        DependencyGraphResponse response = walk(walker(() -> config, () -> null), ADMIN, "a");

        assertEquals(List.of("application:a", "alias:fast"), nodesOf(response));
        assertEquals(1, warnings().size(), warnings().toString());
        assertTrue(warnings().get(0).contains("resource=alias:platform:fast pointer=/target/path reason=missing"), warnings().toString());
    }

    @Test
    void testPublicAliasThatTheRuntimeIgnoresIsNotListed() {
        app("a", "aliases/public/x");
        stored.put("aliases/public/x", "{\"target\":{\"path\":\"routers/r\"}}");

        DependencyGraphResponse response = walk("a");

        assertEquals(List.of("application:a"), nodesOf(response), "a public alias cannot point to a router, so Core ignores it");
        assertEquals(1, warnings().size(), warnings().toString());
        assertTrue(warnings().get(0).contains("reason=missing"), warnings().toString());
    }

    @Test
    void testPublicAliasWithAnUnboundBodyIsMissingAsDependencyAndRoot() {
        app("a", "aliases/public/x");
        for (String body : List.of("{ sk-private-marker not json", "[]", "{\"target\":true}")) {
            stored.put("aliases/public/x", body);
            logs.list.clear();

            DependencyGraphResponse response = walk("a");

            assertEquals(List.of("application:a"), nodesOf(response));
            assertEquals(List.of(), response.edges());
            assertEquals(1, warnings().size(), warnings().toString());
            assertTrue(warnings().get(0).contains("pointer=/dependencies/0 reason=missing"), warnings().toString());

            HttpException refused = assertThrows(HttpException.class, () -> walker().walk(List.of(publicAlias("x")), ADMIN));

            assertEquals(HttpStatus.NOT_FOUND, refused.getStatus());
            assertEquals("A selected resource does not exist", refused.getMessage());
            assertTrue(logs.list.stream().noneMatch(event -> event.getFormattedMessage().contains("sk-private-marker")));
        }
    }

    @Test
    void testAliasFieldsThatAreNotReferencesDoNotCountTowardTheLimit() {
        stored.put("aliases/platform/fast", "{\"target\":{\"path\":\"models/m\"},"
                + "\"dependencies\":[\"https://example.com/1\",\"https://example.com/2\",\"https://example.com/3\"],"
                + "\"interceptors\":[\"i1\",\"i2\",\"i3\"]}");
        model("m");
        Config config = new Config();
        config.setAliases(new HashMap<>(Map.of("fast", new Alias())));
        config.setModels(new HashMap<>(Map.of("m", new Model())));
        DependencyWalker limited = walker(() -> config, () -> null, Map.of(),
                new DependencyListSettings(DependencyListSettings.DEFAULT_MAX_RESOURCES, 2));

        DependencyGraphResponse response = limited.walk(List.of(platformAlias("fast")), ADMIN);

        assertEquals(List.of("alias:fast -> model:m [/target/path]"), edgesOf(response));
        assertEquals(List.of(), warnings());
        assertTrue(eventsAt(Level.INFO).stream().noneMatch(message -> message.contains("reason=external")),
                "ignored dependencies are not classified as external references");

        app("a", "aliases/platform/fast");
        assertEquals(List.of("application:a -> alias:fast [/dependencies/0]", "alias:fast -> model:m [/target/path]"),
                edgesOf(walk(limited, ADMIN, "a")), "ignored fields do not count after an earlier resource's references either");
    }

    @Test
    void testAliasTargetAndIconCountTowardTheReferenceLimit() {
        stored.put("aliases/platform/fast", "{\"target\":{\"path\":\"models/m\"},\"icon_url\":\"files/public/icon.png\"}");
        model("m");
        file("icon.png");
        Config config = new Config();
        config.setModels(new HashMap<>(Map.of("m", new Model())));
        DependencyWalker atLimit = walker(() -> config, () -> null, Map.of(),
                new DependencyListSettings(DependencyListSettings.DEFAULT_MAX_RESOURCES, 2));

        DependencyGraphResponse response = atLimit.walk(List.of(platformAlias("fast")), ADMIN);

        assertEquals(List.of("alias:fast -> model:m [/target/path]", "alias:fast -> file:icon.png [/icon_url]"), edgesOf(response));
        DependencyWalker overLimit = walker(() -> config, () -> null, Map.of(),
                new DependencyListSettings(DependencyListSettings.DEFAULT_MAX_RESOURCES, 1));
        HttpException refused = assertThrows(HttpException.class, () -> overLimit.walk(List.of(platformAlias("fast")), ADMIN));
        assertEquals(HttpStatus.BAD_REQUEST, refused.getStatus());
        assertEquals("The request holds more than 1 references", refused.getMessage());
    }

    @Test
    void testPlatformAliasAsRootListsItsTarget() {
        alias("fast", "models/m");
        model("m");
        Config config = new Config();
        config.setAliases(new HashMap<>(Map.of("fast", new Alias())));
        config.setModels(new HashMap<>(Map.of("m", new Model())));

        DependencyGraphResponse response = walker(() -> config, () -> null).walk(List.of(platformAlias("fast")), ADMIN);

        assertEquals(List.of(0), response.roots());
        assertEquals(new DependencyNode(0, "alias", "aliases/platform/fast", "fast", "platform"), response.nodes().get(0));
        assertEquals(List.of("alias:fast -> model:m [/target/path]"), edgesOf(response));
    }

    @Test
    void testPublicAliasAsRootListsItsTarget() {
        stored.put("aliases/public/b", "{\"target\":{\"path\":\"models/m\"}}");
        model("m");
        Config config = new Config();
        config.setModels(new HashMap<>(Map.of("m", new Model())));

        DependencyGraphResponse response = walker(() -> config, () -> null).walk(List.of(publicAlias("b")), ADMIN);

        assertEquals("public", response.nodes().get(0).origin());
        assertEquals(List.of("alias:b", "model:m"), nodesOf(response));
        assertEquals(List.of("alias:b -> model:m [/target/path]"), edgesOf(response));
    }

    @Test
    void testAliasAsRootThatDoesNotExistIsNotFound() {
        HttpException platform = assertThrows(HttpException.class, () -> walker().walk(List.of(platformAlias("gone")), ADMIN));
        HttpException published = assertThrows(HttpException.class, () -> walker().walk(List.of(publicAlias("gone")), ADMIN));

        assertEquals(HttpStatus.NOT_FOUND, platform.getStatus());
        assertEquals(HttpStatus.NOT_FOUND, published.getStatus());
    }

    @Test
    void testPublicAliasThatTheRuntimeIgnoresAsRootIsNotFound() {
        stored.put("aliases/public/x", "{\"target\":{\"path\":\"routers/r\"}}");

        HttpException refused = assertThrows(HttpException.class, () -> walker().walk(List.of(publicAlias("x")), ADMIN));

        assertEquals(HttpStatus.NOT_FOUND, refused.getStatus(), "a public alias cannot point to a router, so Core ignores it");
    }

    @Test
    void testAliasThatOnlyTheFileDefinesAsRootIsNotFound() {
        Config file = new Config();
        file.setAliases(new HashMap<>(Map.of("fa", new Alias())));

        HttpException refused = assertThrows(HttpException.class, () -> walker(() -> file, () -> file).walk(List.of(platformAlias("fa")), ADMIN));

        assertEquals(HttpStatus.NOT_FOUND, refused.getStatus(), "the entity has no stored resource at the URL");
    }

    @Test
    void testPlatformAliasThatTargetsResourceInUserBucketIsListed() {
        app("a", "~x");
        alias("x", "applications/someBucket/app");
        Config config = new Config();
        config.setAliases(new HashMap<>(Map.of("x", new Alias())));

        DependencyGraphResponse response = walk(walker(() -> config, () -> null), ADMIN, "a");

        assertEquals(List.of("application:a", "alias:x"), nodesOf(response),
                "the configuration accepts a platform alias that targets a resource of a user bucket, so the walk lists it");
    }

    @Test
    void testOtherTypesProduceNoElement() {
        app("a", "plugins/platform/p", "conversations/public/c");

        DependencyGraphResponse response = walk("a");

        assertEquals(List.of("application:a"), nodesOf(response));
        assertEquals(2, warnings().size(), warnings().toString());
        assertTrue(warnings().stream().allMatch(warning -> warning.contains("reason=unsupported")), warnings().toString());
    }

    @Test
    void testEntriesThatAreNotDelegatedLinksProduceNoEdgeAndNoRecord() {
        model("m");
        stored.put("routers/platform/r", RouterTestBodies.routerBodyOf(RouterTestBodies.entry(0, "models/platform/m", null),
                RouterTestBodies.entry(1, "*", false)));
        Config config = new Config();
        config.setModels(new HashMap<>(Map.of("m", new Model())));

        DependencyGraphResponse response = walker(() -> config, () -> null).walk(List.of(platformRouter("r")), ADMIN);

        assertEquals(List.of("router:r"), nodesOf(response));
        assertEquals(List.of(), response.edges());
        assertEquals(List.of(), warnings(), "an entry that is not a link is not a finding");
    }

    @Test
    void testDeclaredLinksOfRouterAreCountedBeforeTheyAreClassified() {
        router("r", "models/platform/g1", "models/platform/g2", "models/platform/g3", "https://example.com/x");

        HttpException refused = assertThrows(HttpException.class, () -> walkerWithReferenceLimit(2).walk(List.of(platformRouter("r")), ADMIN));

        assertEquals(HttpStatus.BAD_REQUEST, refused.getStatus());
        assertEquals(List.of(), warnings(), "no link was classified, so none was logged as missing");
        assertEquals(List.of(), eventsAt(Level.INFO), "nor as external");
        assertEquals(List.of(), existenceChecks, "and nothing it names was checked");
    }

    @Test
    void testDeclaredListIsCountedBeforeAnyReferenceIsClassified() {
        stored.put("applications/platform/a", "{\"endpoint\":\"http://a.invalid\",\"dependencies\":[\"models/platform/g1\",\"models/platform/g2\","
                + "\"models/platform/g3\",\"https://example.com/x\"]}");

        HttpException refused = assertThrows(HttpException.class, () -> walk(walkerWithReferenceLimit(2), ADMIN, "a"));

        assertEquals(HttpStatus.BAD_REQUEST, refused.getStatus());
        assertEquals(List.of(), warnings(), "no reference was classified, so none was logged as missing");
        assertEquals(List.of(), eventsAt(Level.INFO), "nor as external");
        assertEquals(List.of(), existenceChecks, "and nothing it names was checked");
    }

    @Test
    void testReferencesFoundBeyondTheDeclaredListsAreCountedToo() {
        // the targets are files, which are only checked for existence, so no later resource counts the overflow: only this check can
        file("f1.png");
        file("f2.png");
        file("f3.png");
        file("x.png");
        stored.put("applications/platform/a", "{\"endpoint\":\"http://a.invalid\",\"icon_url\":\"files/public/x.png\","
                + dependencies("files/public/f1.png", "files/public/f2.png", "files/public/f3.png") + "}");

        HttpException refused = assertThrows(HttpException.class, () -> walk(walkerWithReferenceLimit(3), ADMIN, "a"));

        assertEquals(HttpStatus.BAD_REQUEST, refused.getStatus(), "3 declared references pass the first check, and the icon is the fourth");
        assertEquals(5, walk(walkerWithReferenceLimit(4), ADMIN, "a").nodes().size());
    }

    @Test
    void testBodyWithoutListsHoldsNoReferences() {
        stored.put("applications/platform/a", "{\"endpoint\":\"http://a.invalid\",\"interceptors\":null,\"dependencies\":null}");

        DependencyGraphResponse response = walk(walkerWithReferenceLimit(1), ADMIN, "a");

        assertEquals(List.of("application:a"), nodesOf(response));
        assertEquals(List.of(), response.edges());
    }

    @Test
    void testPointersAreOfTheNormalizedEntityWhateverTheSpellingOfTheBody() {
        stored.put("applications/platform/a", "{\"endpoint\":\"http://a.invalid\",\"iconUrl\":\"files/public/x.png\"}");
        file("x.png");

        assertEquals(List.of("application:a -> file:x.png [/icon_url]"), edgesOf(walk("a")));
    }

    @Test
    void testApplicationThatNamesItselfHasAnEdgeToItself() {
        app("a", "a");

        DependencyGraphResponse response = walk("a");

        assertEquals(List.of("application:a"), nodesOf(response));
        assertEquals(List.of(new DependencyEdge(0, 0, List.of("/dependencies/0"))), response.edges());
        assertEquals(List.of(), warnings());
    }

    @Test
    void testOneListThatNamesTargetTwiceGivesOneEdgeWithBothPointers() {
        app("a", "b", "b");
        app("b");

        assertEquals(List.of("application:a -> application:b [/dependencies/0, /dependencies/1]"), edgesOf(walk("a")));
    }

    @Test
    void testPlacesInDifferentFieldsGiveOneEdgeWithEveryPointer() {
        stored.put("applications/platform/a", "{\"endpoint\":\"http://a.invalid\",\"icon_url\":\"files/public/x.png\","
                + "\"dependencies\":[\"files/public/x.png\"]}");
        file("x.png");

        assertEquals(List.of("application:a -> file:x.png [/dependencies/0, /icon_url]"), edgesOf(walk("a")));
    }

    @Test
    void testEdgesAreOrderedByFromAndThenToWhateverTheOrderOfTheReferences() {
        app("r", "s", "x");
        app("s", "y", "x");
        app("x");
        app("y");

        DependencyGraphResponse response = walk("r");

        assertEquals(List.of("application:r", "application:s", "application:x", "application:y"), nodesOf(response));
        assertEquals(List.of("application:r -> application:s [/dependencies/0]", "application:r -> application:x [/dependencies/1]",
                "application:s -> application:x [/dependencies/1]", "application:s -> application:y [/dependencies/0]"), edgesOf(response));
    }

    @Test
    void testPointersOfAnEdgeAreOrderedAsTextAndNotByTheOrderInWhichTheyWereFound() {
        Config merged = new Config();
        merged.setInterceptors(Map.of("i", new Interceptor()));
        stored.put("applications/platform/a", "{\"endpoint\":\"http://a.invalid\",\"interceptors\":[\"i\"],"
                + "\"dependencies\":[\"interceptors/platform/i\"]}");
        stored.put("interceptors/platform/i", "{\"endpoint\":\"http://i.invalid\"}");

        DependencyGraphResponse response = walk(walker(() -> merged, () -> null), ADMIN, "a");

        assertEquals(List.of("application:a -> interceptor:i [/dependencies/0, /interceptors/0]"), edgesOf(response),
                "the interceptors of an Application are found before its dependencies");
    }

    @Test
    void testPointersAreComparedAsTextSoIndexTenComesBeforeIndexTwo() {
        String[] same = new String[11];
        for (int i = 0; i < same.length; i++) {
            same[i] = "b";
        }
        app("a", same);
        app("b");

        assertEquals(List.of("/dependencies/0", "/dependencies/1", "/dependencies/10", "/dependencies/2", "/dependencies/3", "/dependencies/4",
                "/dependencies/5", "/dependencies/6", "/dependencies/7", "/dependencies/8", "/dependencies/9"), walk("a").edges().get(0).pointers());
    }

    @Test
    void testPointerOfMarkedPropertyIsExactInAnswerAndRenderedInLog() {
        stored.put("applications/platform/a", "{\"endpoint\":\"http://a.invalid\",\"application_type_schema_id\":\"https://dial.test/t\","
                + "\"application_properties\":{\"a/b~c\":\"models/platform/m\",\"ok\\nline\":\"models/platform/m\",\"bad\\nline\":\"models/platform/gone\"}}");
        model("m");
        ReferenceSchema schema = new ReferenceSchema(CATALOG_SCHEMA_FACTORY.getSchema(
                "{\"type\":\"object\",\"additionalProperties\":{\"type\":\"string\",\"dial:resource\":true}}"), null);
        when(schemaService.buildReferenceSchema(any(URI.class), any(Config.class))).thenReturn(schema);

        DependencyGraphResponse response = walk("a");

        assertEquals(List.of("/application_properties/a~1b~0c", "/application_properties/ok\nline"), response.edges().get(0).pointers());
        assertTrue(warnings().stream().anyMatch(message -> message.contains("pointer=/application_properties/bad{U+000A}line reason=missing")),
                warnings().toString());
        assertFalse(warnings().stream().anyMatch(message -> message.contains("\n")), "a record never holds the line break itself");
    }

    @Test
    void testModelWithFieldOfApplicationIsListedAndNothingItNamesIsFollowed() {
        app("a", "models/platform/m");
        stored.put("models/platform/m", "{\"type\":\"chat\",\"endpoint\":\"http://m.invalid/v1\","
                + "\"application_type_schema_id\":\"https://dial.test/t\",\"dependencies\":[\"applications/platform/hidden\"]}");
        app("hidden");

        DependencyGraphResponse response = walk("a");

        assertEquals(List.of("model:m"), dependenciesOf(response), "the body does not bind to a Model, so it is listed and not followed");
        assertEquals(List.of("application:a -> model:m [/dependencies/0]"), edgesOf(response));
        assertFalse(reads.contains("applications/platform/hidden"));
        assertEquals(1, warnings().size(), warnings().toString());
        assertTrue(warnings().get(0).contains("model:platform:m") && warnings().get(0).contains("cannot be bound"), warnings().toString());
    }

    @Test
    void testRootOfUserWhoseBodyCannotBeBoundIsLoggedAtDebugAndNotForTheOperator() {
        ResourceDescriptor root = userApp("broken", "[\"SECRET-VALUE\"]");

        HttpException failure = assertThrows(HttpException.class, () -> walker().walk(List.of(root), ADMIN));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, failure.getStatus());
        assertEquals(List.of(), warnings(), "the body is the user's to fix, so the operator is not told");
        assertTrue(eventsAt(Level.DEBUG).stream().anyMatch(message -> message.contains("application:private:broken") && message.contains("cannot be bound")),
                eventsAt(Level.DEBUG).toString());
        assertFalse(eventsAt(Level.DEBUG).toString().contains("SECRET-VALUE"));
    }

    @Test
    void testEntityOfTheFileConfigurationHasNoUrlAndOriginFile() {
        app("a", "~fm");
        Config file = new Config();
        file.setModels(Map.of("fm", new Model()));

        DependencyGraphResponse response = walk(walker(() -> file, () -> file), ADMIN, "a");

        assertEquals(new DependencyNode(1, "model", null, "fm", "file"), response.nodes().get(1));
        assertEquals(List.of(new DependencyEdge(0, 1, List.of("/dependencies/0"))), response.edges());
    }

    @Test
    void testSchemaOfTheFileConfigurationHasNoUrlAndIsNamedByTheDigestOfItsId() {
        String schemaId = "https://dial.example/schemas/file-only";
        Config file = new Config();
        file.setApplicationTypeSchemas(new LinkedHashMap<>(Map.of(schemaId, "{\"$id\":\"" + schemaId + "\"}")));
        stored.put("applications/platform/a", "{\"endpoint\":\"http://a.invalid\",\"application_type_schema_id\":\"" + schemaId + "\"}");

        DependencyGraphResponse response = walk(walker(() -> file, () -> file), ADMIN, "a");

        assertEquals(new DependencyNode(1, "application-type-schema", null, FileConfigEntities.computeSchemaDigest(schemaId), "file"),
                response.nodes().get(1));
        assertEquals(List.of(new DependencyEdge(0, 1, List.of("/application_type_schema_id"))), response.edges());
    }

    @Test
    void testVersionedApplicationInPublicHasItsNameAndOrigin() {
        stored.put("applications/public/team/bot__1.0.0", "{\"endpoint\":\"http://bot.invalid\"}");
        ResourceDescriptor root = descriptor(ResourceTypes.APPLICATION, "public", "public/", "team/bot__1.0.0");

        DependencyGraphResponse response = walker().walk(List.of(root), ADMIN);

        assertEquals(List.of(new DependencyNode(0, "application", "applications/public/team/bot__1.0.0", "bot__1.0.0", "public")), response.nodes());
    }

    @Test
    void testResourceInUserBucketHasOriginPrivateAndItsEncryptedUrl() {
        ResourceDescriptor root = userApp("mine", "{\"endpoint\":\"http://mine.invalid\"}");

        DependencyGraphResponse response = walker().walk(List.of(root), ADMIN);

        assertEquals(List.of(new DependencyNode(0, "application", "applications/bucket/mine", "mine", "private")), response.nodes());
    }

    @Test
    void testTokenLikeValueIsLoggedWithItsPointerAndReasonButNotItsValue() {
        stored.put("applications/platform/a", "{\"endpoint\":\"http://a.invalid\",\"catalog_schema_id\":\"https://dial.example/catalog/t\","
                + "\"catalog_properties\":{\"x\":\"sk-abc123\"}}");
        JsonSchema catalogSchema = CATALOG_SCHEMA_FACTORY.getSchema(
                "{\"type\":\"object\",\"properties\":{\"x\":{\"type\":\"string\",\"dial:resource\":true}}}");
        lenient().when(catalogSchemaService.buildReferenceSchema(any(URI.class), any(Config.class)))
                .thenReturn(new ReferenceSchema(catalogSchema, null));

        DependencyGraphResponse response = walk("a");

        List<String> markerWarnings = warnings().stream().filter(warning -> warning.contains("pointer=/catalog_properties/x")).toList();
        assertEquals(List.of(), dependenciesOf(response));
        assertEquals(List.of(), response.edges());
        assertEquals(1, markerWarnings.size(), warnings().toString());
        assertTrue(markerWarnings.get(0).contains("reason=unresolved-short-name"), warnings().toString());
        assertFalse(warnings().toString().contains("sk-abc123"), "the value never reaches the log");
        assertFalse(response.toString().contains("sk-abc123"), "and never the answer");
    }

    @Test
    void testPolicyIsGivenTheConfigurationThatTheWalkResolvedAgainst() {
        app("a", "models/platform/m", "models/platform/n");
        model("m", "models/platform/n");
        model("n");
        Config merged = new Config();
        Config file = new Config();
        Config laterMerged = new Config();
        int[] configReads = {0};
        WrappedPolicy policy = new WrappedPolicy(allowed -> allowed, () -> { });

        walk(walker(() -> configReads[0]++ == 0 ? merged : laterMerged, () -> file), policy, "a");

        assertFalse(policy.snapshots.isEmpty(), "the policy was asked");
        for (ConfigState snapshot : policy.snapshots) {
            assertSame(merged, snapshot.config(), "the configuration that discovery used, not a later one");
            assertSame(file, snapshot.fileConfig());
        }
    }

    @Test
    void testTargetThatPolicyDoesNotListIsLeftOutWithoutTraceAndHasNoEdge() {
        app("a", "models/platform/m", "models/platform/hidden");
        model("m");
        model("hidden");
        DependencyAccessPolicy policy = new WrappedPolicy(allowed -> {
            Set<ResourceDescriptor> kept = new HashSet<>(allowed);
            kept.removeIf(target -> "hidden".equals(target.getName()));
            return kept;
        }, () -> { });

        DependencyGraphResponse response = walk(walker(), policy, "a");

        assertEquals(List.of("model:m"), dependenciesOf(response));
        assertEquals(List.of("application:a -> model:m [/dependencies/0]"), edgesOf(response), "no edge to what is not listed");
        assertFalse(reads.contains("models/platform/hidden"), "a target that is not listed is not read");
        assertEquals(List.of(), warnings(), "and leaves no log record");
    }

    private ResourceDescriptor userApp(String name, String body) {
        stored.put("applications/bucket/" + name, body);
        return descriptor(ResourceTypes.APPLICATION, "bucket", "Users/user/", name);
    }

    private List<String> eventsAt(Level level) {
        return logs.list.stream().filter(event -> event.getLevel() == level).map(ILoggingEvent::getFormattedMessage).toList();
    }

    @Test
    void testFindingsInUserBucketAreDebugAndNotForTheOperator() {
        ResourceDescriptor root = userApp("mine", "{\"endpoint\":\"http://mine.invalid\",\"dependencies\":[\"applications/platform/gone\","
                + "\"models/public/not-supported\",\"https://example.com/x\"]}");

        walker().walk(List.of(root), ADMIN);

        assertEquals(List.of(), warnings(), "a finding about a reference that the user wrote is not for the operator");
        assertEquals(List.of(), eventsAt(Level.INFO).stream().filter(message -> message.contains("external")).toList());
        List<String> debug = eventsAt(Level.DEBUG);
        assertEquals(3, debug.size(), debug.toString());
        String all = String.join(" | ", debug);
        assertTrue(all.contains("resource=application:private:mine pointer=/dependencies/0 reason=missing"), all);
        assertTrue(all.contains("resource=application:private:mine pointer=/dependencies/1 reason=unsupported"), all);
        assertTrue(all.contains("resource=application:private:mine pointer=/dependencies/2"), all);
    }

    @Test
    void testFindingsInPlatformResourceAreWarnedWhoeverReachedThem() {
        model("m", "gone");
        ResourceDescriptor root = userApp("mine", "{\"endpoint\":\"http://mine.invalid\",\"dependencies\":[\"models/platform/m\"]}");

        walker().walk(List.of(root), ADMIN);

        assertEquals(1, warnings().size(), warnings().toString());
        assertTrue(warnings().get(0).contains("resource=model:platform:m pointer=/dependencies/0 reason=missing"), warnings().toString());
    }

    @Test
    void testRootThatDoesNotExistEndsTheWalkWithNotFound() {
        HttpException failure = assertThrows(HttpException.class, () -> walk("gone"));

        assertEquals(HttpStatus.NOT_FOUND, failure.getStatus());
        assertEquals("A selected resource does not exist", failure.getMessage());
    }

    @Test
    void testModelThatDoesNotExistAsRootEndsTheWalkWithNotFound() {
        ResourceDescriptor gone = descriptor(ResourceTypes.MODEL, "platform", "platform/", "gone");

        HttpException failure = assertThrows(HttpException.class, () -> walker().walk(List.of(gone), ADMIN));

        assertEquals(HttpStatus.NOT_FOUND, failure.getStatus());
        assertEquals("A selected resource does not exist", failure.getMessage());
    }

    @Test
    void testModelInterceptorAndToolSetAsRootsAreWalkedLikeDependenciesOfTheirType() {
        model("m", "interceptors/platform/i");
        stored.put("interceptors/platform/i", "{\"endpoint\":\"http://i.invalid\"}");
        toolSet("t", "files/public/icon.png");
        file("icon.png");
        List<ResourceDescriptor> roots = List.of(descriptor(ResourceTypes.MODEL, "platform", "platform/", "m"),
                descriptor(ResourceTypes.INTERCEPTOR, "platform", "platform/", "i"),
                descriptor(ResourceTypes.TOOL_SET, "platform", "platform/", "t"));

        DependencyGraphResponse response = walker().walk(roots, ADMIN);

        assertEquals(List.of(0, 1, 2), response.roots());
        assertEquals(List.of("model:m", "interceptor:i", "toolset:t", "file:icon.png"), nodesOf(response));
        assertEquals(List.of("model:m -> interceptor:i [/dependencies/0]", "toolset:t -> file:icon.png [/dependencies/0]"), edgesOf(response));
    }

    /**
     * Two roots reach 50 resources through a diamond and a cycle: 16 Applications that both roots depend on, 16 that depend back on them,
     * and 16 Files. A resource is read once, a leaf is only checked for existence, and the policy is asked once per level.
     */
    @Test
    void testOneReadPerResourceOneCheckPerLeafAndOnePolicyCallPerLevel() {
        List<String> first = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            first.add("m" + i);
            app("m" + i, "n" + i);
            app("n" + i, "m" + i, "files/public/f" + i);
            file("f" + i);
        }
        app("r1", first.toArray(new String[0]));
        app("r2", first.toArray(new String[0]));
        int[] policyCalls = {0};
        DependencyAccessPolicy counting = new WrappedPolicy(allowed -> allowed, () -> policyCalls[0]++);

        DependencyGraphResponse response = walk(walker(), counting, "r1", "r2");

        assertEquals(34, reads.size(), "every Application once: " + reads);
        assertEquals(34, new HashSet<>(reads).size());
        assertEquals(16, existenceChecks.stream().filter(url -> url.startsWith("files/")).count(), "every File once");
        assertEquals(3, policyCalls[0], "the levels are the m, the n and the files");
        assertEquals(50, response.nodes().size(), "two roots, 16 m, 16 n and 16 files, each once");
        assertEquals(80, response.edges().size(), "32 from the roots, 16 m to n, 16 n to m and 16 n to files");
    }

    /** The admin policy over a user policy that reads every resource and records the size of each lookup. */
    private static AdminAccessPolicy adminReadingEverything(List<Integer> lookups) {
        return new AdminAccessPolicy(new UserAccessPolicy(targets -> {
            lookups.add(targets.size());
            Map<ResourceDescriptor, Set<ResourceAccessType>> permissions = new HashMap<>();
            targets.forEach(target -> permissions.put(target, ResourceAccessType.READ_ONLY));
            return permissions;
        }, List.of()));
    }

    @Test
    void testAdminWalkOfUserBucketAsksTheRightToReadOncePerLevelForTheUserBucketTargetsOnly() {
        when(encryptionService.decrypt("bucket")).thenReturn("Users/user/");
        model("m");
        file("p.png");
        stored.put("files/bucket/a.png", "bytes");
        stored.put("files/bucket/b.png", "bytes");
        stored.put("applications/bucket/helper", "{\"endpoint\":\"http://helper.invalid\",\"dependencies\":[\"files/bucket/b.png\"]}");
        ResourceDescriptor root = userApp("mine", "{\"endpoint\":\"http://mine.invalid\",\"dependencies\":[\"files/bucket/a.png\","
                + "\"applications/bucket/helper\",\"models/platform/m\",\"files/public/p.png\"]}");
        List<Integer> lookups = new ArrayList<>();

        DependencyGraphResponse response = walker().walk(List.of(root), adminReadingEverything(lookups));

        assertEquals(List.of("file:a.png", "application:helper", "model:m", "file:p.png", "file:b.png"), dependenciesOf(response));
        assertEquals(List.of(2, 1), lookups, "a.png and helper in the first level, b.png in the second; platform and public are not looked up");
    }

    @Test
    void testAdminWalkOfPublicAndPlatformOnlyAsksNothing() {
        app("a", "models/platform/m", "files/public/p.png");
        model("m");
        file("p.png");
        List<Integer> lookups = new ArrayList<>();

        DependencyGraphResponse response = walk(walker(), adminReadingEverything(lookups), "a");

        assertEquals(List.of("model:m", "file:p.png"), dependenciesOf(response));
        assertEquals(List.of(), lookups);
    }

    @Test
    void testFolderIsOneNodeWithoutReadCheckOrLogRecord() {
        app("a", "files/public/dir/", "files/public/dir/", "files/public/x.png");
        file("x.png");
        stored.put("files/public/dir/inside.txt", "bytes");

        DependencyGraphResponse response = walk("a");

        assertEquals(List.of("application:a", "file:dir", "file:x.png"), nodesOf(response), "once, and nothing of what lies under it");
        assertEquals(List.of("application:a -> file:dir [/dependencies/0, /dependencies/1]", "application:a -> file:x.png [/dependencies/2]"),
                edgesOf(response));
        DependencyNode folder = response.nodes().get(1);
        assertEquals("files/public/dir/", folder.url());
        assertEquals("public", folder.origin());
        assertTrue(existenceChecks.stream().noneMatch(url -> url.contains("dir")), existenceChecks.toString());
        assertTrue(reads.stream().noneMatch(url -> url.contains("dir")), reads.toString());
        assertTrue(logs.list.stream().noneMatch(event -> event.getFormattedMessage().contains("dir/")), logs.list.toString());
    }

    @Test
    void testFolderThatHoldsNothingBecomesNode() {
        app("a", "files/public/empty/");

        assertEquals(List.of("file:empty"), dependenciesOf(walk("a")));
        assertEquals(List.of(), warnings());
    }

    @Test
    void testFolderIsNotAskedOfThePolicyAndSiblingTheCallerMayNotSeeIsLeftOut() {
        app("a", "files/public/dir/", "files/public/x.png");
        file("x.png");
        app("b", "files/public/dir/");
        int[] calls = {0};
        DependencyAccessPolicy listsNothing = new WrappedPolicy(allowed -> Set.of(), () -> calls[0]++);

        assertEquals(List.of("file:dir"), dependenciesOf(walk(walker(), listsNothing, "a")));
        assertEquals(1, calls[0], "the file is asked, the folder is not");

        calls[0] = 0;
        assertEquals(List.of("file:dir"), dependenciesOf(walk(walker(), listsNothing, "b")));
        assertEquals(0, calls[0], "a level of folders only asks nothing");
    }

    @Test
    void testFolderOfAnUnsupportedPlaceGivesNoNodeAndIsLogged() {
        app("a", "models/platform/team/", "conversations/public/dir/", "files/public/");

        assertEquals(List.of(), dependenciesOf(walk("a")));
        assertEquals(3, warnings().size(), warnings().toString());
        assertTrue(warnings().stream().allMatch(warning -> warning.contains("reason=unsupported")), warnings().toString());
    }

    @Test
    void testFoldersCountTowardsTheLimit() {
        app("a", "files/public/d1/", "files/public/d2/", "files/public/d3/");

        assertEquals(3, dependenciesOf(walk(walkerWithLimit(4), ADMIN, "a")).size(), "the root and 3 folders are 4 resources");
        HttpException refused = assertThrows(HttpException.class, () -> walk(walkerWithLimit(3), ADMIN, "a"));

        assertEquals(HttpStatus.BAD_REQUEST, refused.getStatus());
    }

    @Test
    void testFolderOfUserBucketBecomesNodeForAdminWithoutLookup() {
        when(encryptionService.decrypt("bucket")).thenReturn("Users/user/");
        ResourceDescriptor root = userApp("mine", "{\"endpoint\":\"http://mine.invalid\",\"dependencies\":[\"files/bucket/dir/\"]}");
        List<Integer> lookups = new ArrayList<>();

        DependencyGraphResponse response = walker().walk(List.of(root), adminReadingEverything(lookups));

        assertEquals(List.of("application:mine", "file:dir"), nodesOf(response));
        assertEquals("private", response.nodes().get(1).origin());
        assertEquals(List.of(), lookups);
    }

    /**
     * A public root and the platform Model that it names both name {@code docs}, and the Model also names {@code model-only}. The user may read the
     * root but not the body of the Model, which they see by its roles; the admin reads both.
     */
    @Test
    void testFolderOfBodyThatTheCallerMayNotReadIsHeldBackForUserAndReportedForAdmin() {
        stored.put("applications/public/root", "{\"endpoint\":\"http://root.invalid\"," + dependencies("models/platform/m", "files/public/docs/") + "}");
        model("m", "files/public/docs/", "files/public/model-only/");
        Config merged = new Config();
        merged.setModels(new HashMap<>(Map.of("m", new Model())));
        ResourceDescriptor root = descriptor(ResourceTypes.APPLICATION, "public", "public/", "root");
        UserAccessPolicy user = new UserAccessPolicy(targets -> {
            Map<ResourceDescriptor, Set<ResourceAccessType>> permissions = new HashMap<>();
            targets.forEach(target -> permissions.put(target, ResourceAccessType.READ_ONLY));
            return permissions;
        }, List.of("user"));

        DependencyGraphResponse forUser = walker(() -> merged, () -> null).walk(List.of(root), user);
        DependencyGraphResponse forAdmin = walker(() -> merged, () -> null).walk(List.of(root), new AdminAccessPolicy(user));

        assertEquals(List.of("application:root", "file:docs", "model:m"), nodesOf(forUser), "a folder comes right after the root that names it");
        assertEquals(List.of("application:root -> file:docs [/dependencies/1]", "application:root -> model:m [/dependencies/0]"), edgesOf(forUser),
                "no edge from the Model to a folder");
        assertEquals(List.of(), warnings(), "a folder held back is no finding");
        assertEquals(List.of("application:root", "file:docs", "model:m", "file:model-only"), nodesOf(forAdmin));
        assertEquals(List.of("application:root -> file:docs [/dependencies/1]", "application:root -> model:m [/dependencies/0]",
                "model:m -> file:docs [/dependencies/0]", "model:m -> file:model-only [/dependencies/1]"), edgesOf(forAdmin));
    }
}
