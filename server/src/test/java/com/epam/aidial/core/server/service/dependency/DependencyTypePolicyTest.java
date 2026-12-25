package com.epam.aidial.core.server.service.dependency;

import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.Interceptor;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.Router;
import com.epam.aidial.core.config.ToolSet;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The disposition of every {@link ResourceTypes} value in every location, written out: a value that is added has no entry here, so this
 * test fails until someone decides what the dependency list does with it.
 */
public class DependencyTypePolicyTest {

    private enum Disposition { ROOT_AND_DEPENDENCY, DEPENDENCY, UNSUPPORTED }

    private static final String PLATFORM = "platform/";
    private static final String PUBLIC = "public/";
    /** A user bucket and the sub-locations of the two eligible locations: never eligible. */
    private static final List<String> NEVER_ELIGIBLE = List.of("Users/someone/", "Keys/an-app/", "public/deployments/abc/", "public/publications/p1/",
            "public/sub/", "platform/sub/");

    private static final Map<ResourceTypes, Map<String, Disposition>> EXPECTED = new EnumMap<>(ResourceTypes.class);

    private static void expect(ResourceTypes type, Disposition platform, Disposition publicLocation) {
        EXPECTED.put(type, Map.of(PLATFORM, platform, PUBLIC, publicLocation));
    }

    static {
        expect(ResourceTypes.APPLICATION, Disposition.ROOT_AND_DEPENDENCY, Disposition.ROOT_AND_DEPENDENCY);
        // a ToolSet is bound to both buckets by the configuration API, like an Application, and is a root in both
        expect(ResourceTypes.TOOL_SET, Disposition.ROOT_AND_DEPENDENCY, Disposition.ROOT_AND_DEPENDENCY);
        // a Model, an Interceptor and a Router are roots where they live, and cannot live in public/
        expect(ResourceTypes.MODEL, Disposition.ROOT_AND_DEPENDENCY, Disposition.UNSUPPORTED);
        expect(ResourceTypes.INTERCEPTOR, Disposition.ROOT_AND_DEPENDENCY, Disposition.UNSUPPORTED);
        expect(ResourceTypes.ROUTER, Disposition.ROOT_AND_DEPENDENCY, Disposition.UNSUPPORTED);
        // an Alias lives in both buckets and is a root in both: the access policies decide each home
        expect(ResourceTypes.ALIAS, Disposition.ROOT_AND_DEPENDENCY, Disposition.ROOT_AND_DEPENDENCY);
        // the others cannot live in public/ and are not roots
        expect(ResourceTypes.APP_TYPE_SCHEMA, Disposition.DEPENDENCY, Disposition.UNSUPPORTED);
        expect(ResourceTypes.CATALOG_SCHEMA, Disposition.DEPENDENCY, Disposition.UNSUPPORTED);
        expect(ResourceTypes.FILE, Disposition.UNSUPPORTED, Disposition.DEPENDENCY);
        expect(ResourceTypes.SKILL, Disposition.UNSUPPORTED, Disposition.DEPENDENCY);
        // a Prompt is a dependency in public/; Project is not supported
        expect(ResourceTypes.PROMPT, Disposition.UNSUPPORTED, Disposition.DEPENDENCY);
        expect(ResourceTypes.PROJECT, Disposition.UNSUPPORTED, Disposition.UNSUPPORTED);
        // every other type: not a dependency (the fields that name some are not examined) or state and secrets that are never listed
        for (ResourceTypes type : Arrays.stream(ResourceTypes.values()).filter(type -> !EXPECTED.containsKey(type)).toList()) {
            expect(type, Disposition.UNSUPPORTED, Disposition.UNSUPPORTED);
        }
    }

    private static Disposition actual(ResourceTypes type, String location) {
        boolean isDependency = DependencyTypePolicy.isSupportedDependency(type, location);
        if (isDependency && DependencyTypePolicy.isRoot(type)) {
            return Disposition.ROOT_AND_DEPENDENCY;
        }
        return isDependency ? Disposition.DEPENDENCY : Disposition.UNSUPPORTED;
    }

    @Test
    public void testDispositionOfEveryTypeInPlatformAndPublicIsTheExpectedOne() {
        EXPECTED.forEach((type, byLocation) -> byLocation.forEach((location, expected) ->
                assertEquals(expected, actual(type, location), type + " in " + location)));
    }

    @Test
    public void testNoTypeIsSupportedInUserBucketOrSubLocation() {
        for (String location : NEVER_ELIGIBLE) {
            for (ResourceTypes type : ResourceTypes.values()) {
                assertEquals(Disposition.UNSUPPORTED, actual(type, location), type + " in " + location);
            }
        }
    }

    @Test
    public void testFolderIsCandidateInPublicWhereResourceOfItsTypeIsAndNeverInPlatformOrAsRootOfBucket() {
        for (ResourceTypes type : ResourceTypes.values()) {
            ResourceDescriptor bucketRoot = ResourceDescriptorFactory.fromDecoded(type, "public", "public/", "");
            assertTrue(bucketRoot.isRootFolder());
            assertFalse(DependencyTypePolicy.isSupported(bucketRoot), type + " as the root of a bucket");
            ResourceDescriptor publicFolder = ResourceDescriptorFactory.fromDecoded(type, "public", "public/", "folder/");
            ResourceDescriptor platformFolder = ResourceDescriptorFactory.fromDecoded(type, "platform", "platform/", "folder/");

            // an alias lies directly in aliases/public/, so a folder of aliases is no candidate
            boolean isFolderOfTypeCandidate = type != ResourceTypes.ALIAS && DependencyTypePolicy.isSupportedDependency(type, "public/");
            assertEquals(isFolderOfTypeCandidate, DependencyTypePolicy.isSupported(publicFolder), type + " in public/");
            assertFalse(DependencyTypePolicy.isSupported(platformFolder), type + " in platform/");
        }
    }

    @Test
    public void testTypesAreEitherExaminedOrLeavesOrUnsupported() {
        for (ResourceTypes type : ResourceTypes.values()) {
            DependencyTypePolicy.Content content = DependencyTypePolicy.resolveContent(type);
            boolean supportedSomewhere = EXPECTED.get(type).values().stream().anyMatch(disposition -> disposition != Disposition.UNSUPPORTED);
            assertEquals(supportedSomewhere, content != DependencyTypePolicy.Content.UNSUPPORTED, type + ": a supported type has a content rule and an unsupported one has none");
        }
        assertEquals(DependencyTypePolicy.Content.EXAMINED, DependencyTypePolicy.resolveContent(ResourceTypes.APPLICATION));
        assertEquals(DependencyTypePolicy.Content.EXAMINED, DependencyTypePolicy.resolveContent(ResourceTypes.TOOL_SET), "a ToolSet is a Deployment");
        assertEquals(DependencyTypePolicy.Content.LEAF, DependencyTypePolicy.resolveContent(ResourceTypes.FILE));
        assertEquals(DependencyTypePolicy.Content.EXAMINED, DependencyTypePolicy.resolveContent(ResourceTypes.ROUTER), "a Router is a Deployment");
        assertEquals(DependencyTypePolicy.Content.EXAMINED, DependencyTypePolicy.resolveContent(ResourceTypes.ALIAS), "an Alias is a Deployment");
        assertEquals(DependencyTypePolicy.Content.UNSUPPORTED, DependencyTypePolicy.resolveContent(ResourceTypes.PLUGIN), "a Plugin is not listed");
    }

    @Test
    public void testTypeNameIsTheNameInTheAnswerAndTheUrlSegmentForAnUnsupportedType() {
        assertEquals("application", DependencyTypePolicy.resolveTypeName(ResourceTypes.APPLICATION));
        assertEquals("toolset", DependencyTypePolicy.resolveTypeName(ResourceTypes.TOOL_SET));
        assertEquals("application-type-schema", DependencyTypePolicy.resolveTypeName(ResourceTypes.APP_TYPE_SCHEMA));
        assertEquals("router", DependencyTypePolicy.resolveTypeName(ResourceTypes.ROUTER));
        assertEquals("alias", DependencyTypePolicy.resolveTypeName(ResourceTypes.ALIAS));
        assertEquals(ResourceTypes.PLUGIN.urlSegment(), DependencyTypePolicy.resolveTypeName(ResourceTypes.PLUGIN));
    }

    @Test
    public void testEveryExaminedTypeHasItsEntity() {
        List<ResourceTypes> examined = Arrays.stream(ResourceTypes.values())
                .filter(type -> DependencyTypePolicy.resolveContent(type) == DependencyTypePolicy.Content.EXAMINED).toList();

        assertFalse(examined.isEmpty());
        assertEquals(examined, DependencyTypePolicy.listExaminedTypes());
        for (ResourceTypes type : examined) {
            assertTrue(Deployment.class.isAssignableFrom(DependencyTypePolicy.resolveEntityClass(type)), type + " has no entity class");
            assertNull(DependencyTypePolicy.findDeployment(new Config(), type, "absent"), type + " has no way to find its entities");
        }
    }

    @Test
    public void testTypeThatIsNotExaminedHasNoEntity() {
        for (ResourceTypes type : ResourceTypes.values()) {
            if (DependencyTypePolicy.resolveContent(type) != DependencyTypePolicy.Content.EXAMINED) {
                assertThrows(IllegalArgumentException.class, () -> DependencyTypePolicy.resolveEntityClass(type), type.toString());
                assertNull(DependencyTypePolicy.findDeployment(new Config(), type, "absent"), type.toString());
            }
        }
    }

    @Test
    public void testFindDeploymentReadsTheEntityOfTheTypeFromTheConfig() {
        Config config = new Config();
        Application application = new Application();
        Model model = new Model();
        Interceptor interceptor = new Interceptor();
        ToolSet toolSet = new ToolSet();
        Router router = new Router();
        Alias alias = new Alias();
        config.setApplications(Map.of("n", application));
        config.setModels(Map.of("n", model));
        config.setInterceptors(Map.of("n", interceptor));
        config.setToolsets(Map.of("n", toolSet));
        config.setRouters(Map.of("n", router));
        config.setAliases(Map.of("n", alias));

        assertSame(application, DependencyTypePolicy.findDeployment(config, ResourceTypes.APPLICATION, "n"));
        assertSame(model, DependencyTypePolicy.findDeployment(config, ResourceTypes.MODEL, "n"));
        assertSame(interceptor, DependencyTypePolicy.findDeployment(config, ResourceTypes.INTERCEPTOR, "n"));
        assertSame(toolSet, DependencyTypePolicy.findDeployment(config, ResourceTypes.TOOL_SET, "n"));
        assertSame(router, DependencyTypePolicy.findDeployment(config, ResourceTypes.ROUTER, "n"));
        assertSame(alias, DependencyTypePolicy.findDeployment(config, ResourceTypes.ALIAS, "n"));
        assertEquals(Application.class, DependencyTypePolicy.resolveEntityClass(ResourceTypes.APPLICATION));
        assertEquals(Model.class, DependencyTypePolicy.resolveEntityClass(ResourceTypes.MODEL));
        assertEquals(Interceptor.class, DependencyTypePolicy.resolveEntityClass(ResourceTypes.INTERCEPTOR));
        assertEquals(ToolSet.class, DependencyTypePolicy.resolveEntityClass(ResourceTypes.TOOL_SET));
        assertEquals(Router.class, DependencyTypePolicy.resolveEntityClass(ResourceTypes.ROUTER));
        assertEquals(Alias.class, DependencyTypePolicy.resolveEntityClass(ResourceTypes.ALIAS));
    }
}
