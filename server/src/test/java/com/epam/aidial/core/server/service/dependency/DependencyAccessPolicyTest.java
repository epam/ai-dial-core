package com.epam.aidial.core.server.service.dependency;

import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.Interceptor;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.config.Router;
import com.epam.aidial.core.config.ToolSet;
import com.epam.aidial.core.server.config.ConfigState;
import com.epam.aidial.core.server.config.PlatformBlobPaths;
import com.epam.aidial.core.server.config.PlatformBlobPathsTestSupport;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * The policy of an explicit admin: {@code public/}, {@code platform/} and the file configuration, no check of the roles of a deployment, the
 * right to read in the user buckets as for any other caller, and every other location unsupported. Then the policy of any other caller: the
 * right to read in the stores of the user, the roles of a deployment of the configuration, and one lookup per level. A folder is a candidate
 * where a resource of its type is, in {@code public/} and in a user bucket, and never a root.
 */
public class DependencyAccessPolicyTest {

    private static final DependencyAccessPolicy ADMIN = new AdminAccessPolicy(new UserAccessPolicy(targets -> Map.of(), List.of()));
    /** The policies never ask where a platform blob is, so a snapshot of this class knows none. */
    private static final PlatformBlobPaths NO_BLOBS = PlatformBlobPaths.createEmpty(mock(ResourceService.class));
    private static final ConfigState NO_CONFIG = new ConfigState(new Config(), null, Map.of(), NO_BLOBS);

    private static ResourceDescriptor descriptor(ResourceTypes type, String bucket, String location, String path) {
        return ResourceDescriptorFactory.fromDecoded(type, bucket, location, path);
    }

    private static ResourceDescriptor platform(ResourceTypes type, String name) {
        return descriptor(type, "platform", "platform/", name);
    }

    private static ResourceDescriptor publicResource(ResourceTypes type, String path) {
        return descriptor(type, "public", "public/", path);
    }

    private static Set<ResourceDescriptor> listed(DependencyAccessPolicy policy, ResourceDescriptor... targets) {
        return listed(policy, NO_CONFIG, targets);
    }

    private static Set<ResourceDescriptor> listed(DependencyAccessPolicy policy, ConfigState configuration, ResourceDescriptor... targets) {
        return policy.selectListable(new LinkedHashSet<>(List.of(targets)), configuration);
    }

    @Test
    public void testPlatformDependencyIsListed() {
        ResourceDescriptor model = platform(ResourceTypes.MODEL, "gpt-4o");
        ResourceDescriptor interceptor = platform(ResourceTypes.INTERCEPTOR, "audit");
        ResourceDescriptor application = platform(ResourceTypes.APPLICATION, "helper");
        ResourceDescriptor schema = platform(ResourceTypes.APP_TYPE_SCHEMA, "s");

        assertEquals(Set.of(model, interceptor, application, schema), listed(ADMIN, model, interceptor, application, schema));
    }

    @Test
    public void testEntityOfTheFileConfigurationIsListed() {
        ResourceDescriptor entity = FileConfigEntities.newDescriptor(ResourceTypes.MODEL, "fm");

        assertEquals(Set.of(entity), listed(ADMIN, entity));
    }

    @Test
    public void testUserBucketIsSupportedByTypeAndReviewBucketIsNot() {
        ResourceDescriptor userFile = descriptor(ResourceTypes.FILE, "bucketToken", "Users/someone/", "a.txt");
        ResourceDescriptor userApplication = descriptor(ResourceTypes.APPLICATION, "bucketToken", "Users/someone/", "app");
        ResourceDescriptor userModel = descriptor(ResourceTypes.MODEL, "bucketToken", "Users/someone/", "m");
        ResourceDescriptor review = descriptor(ResourceTypes.FILE, "reviewToken", "public/publications/p1/", "a.txt");

        assertTrue(ADMIN.isSupported(userFile));
        assertTrue(ADMIN.isSupported(userApplication));
        assertFalse(ADMIN.isSupported(userModel), "a Model is not stored in a user bucket");
        assertFalse(ADMIN.isSupported(review));
        assertFalse(ADMIN.isSupported(descriptor(ResourceTypes.APPLICATION, "reviewToken", "Users/someone/publications/p1/", "app")),
                "a real review bucket lies under Users/, and is none of a user bucket");
        assertFalse(ADMIN.isSupported(descriptor(ResourceTypes.APPLICATION, "bucketToken", "Users/team-publications-admin/", "app")),
                "the rule that grants an admin READ on review copies takes this bucket for one, so the admin must not be asked for it");
    }

    @Test
    public void testTypeOutsideTheTableIsNotSupportedAndRouterIsInIt() {
        assertFalse(ADMIN.isSupported(platform(ResourceTypes.PLUGIN, "p")));
        assertTrue(ADMIN.isSupported(platform(ResourceTypes.ROUTER, "r")), "a Router is in the table");
        assertTrue(ADMIN.isSupported(platform(ResourceTypes.ALIAS, "a")), "so is an Alias, in platform/");
        assertTrue(ADMIN.isSupported(publicResource(ResourceTypes.ALIAS, "a")), "and in public/, as a stored resource");
    }

    @Test
    public void testPublicAliasInFolderIsNotSupported() {
        UserAccessPolicy user = new UserSetup().policy();

        for (DependencyAccessPolicy policy : List.of(ADMIN, user)) {
            assertTrue(policy.isSupported(publicResource(ResourceTypes.ALIAS, "fast")), "an alias lies directly in aliases/public/");
            assertFalse(policy.isSupported(publicResource(ResourceTypes.ALIAS, "team/fast")), "a body in a folder below is no alias");
        }
    }

    @Test
    public void testFolderIsCandidateInPublicAndInUserBucketForEveryCaller() {
        UserAccessPolicy user = new UserSetup().policy();

        for (DependencyAccessPolicy policy : List.of(ADMIN, user)) {
            assertTrue(policy.isSupported(publicResource(ResourceTypes.FILE, "folder/")));
            assertTrue(policy.isSupported(publicResource(ResourceTypes.PROMPT, "a/b/")));
            assertTrue(policy.isSupported(descriptor(ResourceTypes.FILE, "tokenOther", OTHER, "folder/")), "another user's bucket: no right is asked");
            assertTrue(policy.isSupported(descriptor(ResourceTypes.APPLICATION, "tokenMe", OWN, "team/")));
            assertFalse(policy.isSupported(descriptor(ResourceTypes.FILE, "tokenMe", OWN, "")), "the root folder of a user bucket has no name");
            assertFalse(policy.isSupported(publicResource(ResourceTypes.FILE, "")), "the root folder of public/ has no name");
            assertFalse(policy.isSupported(platform(ResourceTypes.MODEL, "team/")), "platform/ is not a place of folders");
            assertFalse(policy.isSupported(publicResource(ResourceTypes.CONVERSATION, "folder/")), "a type outside the table");
            assertFalse(policy.isSupported(publicResource(ResourceTypes.MODEL, "folder/")), "a Model is not bound to public/");
            assertFalse(policy.isSupported(descriptor(ResourceTypes.CONVERSATION, "tokenMe", OWN, "folder/")));
            assertFalse(policy.isSupported(descriptor(ResourceTypes.FILE, "reviewToken", "public/publications/p1/", "folder/")), "a review bucket");
            assertFalse(policy.isSupported(descriptor(ResourceTypes.FILE, "reviewToken", "Users/other/publications/p1/", "folder/")),
                    "a real review bucket lies under Users/");
        }
        assertFalse(user.isSupported(descriptor(ResourceTypes.FILE, "tokenTeam", "Users/team-publications-admin/", "folder/")),
                "PublicationService.isReviewBucket, the rule that grants the admin READ, takes this bucket for a review one");
    }

    @Test
    public void testRootOfAdminIsApplicationModelInterceptorRouterAliasOrToolSetWhereItsTypeIsKept() {
        DependencyAccessPolicy policy = new AdminAccessPolicy(new UserAccessPolicy(targets -> Map.of(), List.of()));

        assertTrue(isRootAllowed(policy, platform(ResourceTypes.APPLICATION, "a")));
        assertTrue(isRootAllowed(policy, publicResource(ResourceTypes.APPLICATION, "team/a__1.0")));
        assertTrue(isRootAllowed(policy, platform(ResourceTypes.MODEL, "m")), "a Model lives in platform/");
        assertTrue(isRootAllowed(policy, platform(ResourceTypes.INTERCEPTOR, "i")), "an Interceptor lives in platform/");
        assertTrue(isRootAllowed(policy, platform(ResourceTypes.ROUTER, "r")), "a Router lives in platform/");
        assertTrue(isRootAllowed(policy, platform(ResourceTypes.TOOL_SET, "t")));
        assertTrue(isRootAllowed(policy, publicResource(ResourceTypes.TOOL_SET, "t")));
        assertFalse(isRootAllowed(policy, publicResource(ResourceTypes.MODEL, "m")), "a Model does not live in public/");
        assertFalse(isRootAllowed(policy, publicResource(ResourceTypes.INTERCEPTOR, "i")), "an Interceptor does not live in public/");
        assertFalse(isRootAllowed(policy, publicResource(ResourceTypes.ROUTER, "r")), "a Router does not live in public/");
        assertTrue(isRootAllowed(policy, platform(ResourceTypes.ALIAS, "a")), "an Alias lives in platform/");
        assertTrue(isRootAllowed(policy, publicResource(ResourceTypes.ALIAS, "a")), "and directly in aliases/public/");
        assertFalse(isRootAllowed(policy, publicResource(ResourceTypes.ALIAS, "team/a")), "an alias lies directly in aliases/public/, not in a folder");
        assertFalse(isRootAllowed(policy, descriptor(ResourceTypes.ALIAS, "bucketToken", "Users/someone/", "a")), "no Alias lives in a user bucket");
        assertFalse(isRootAllowed(policy, platform(ResourceTypes.APP_TYPE_SCHEMA, "s")), "a schema is a leaf, not a root");
        assertFalse(isRootAllowed(policy, publicResource(ResourceTypes.FILE, "f.txt")), "a File is not a root");
        assertFalse(isRootAllowed(policy, descriptor(ResourceTypes.APPLICATION, "bucketToken", "Users/someone/", "a")), "a user bucket the caller may not read");
        assertFalse(isRootAllowed(policy, descriptor(ResourceTypes.TOOL_SET, "bucketToken", "Users/someone/", "t")), "a ToolSet in a user bucket");
        assertFalse(isRootAllowed(policy, publicResource(ResourceTypes.APPLICATION, "folder/")), "a folder");
    }

    @Test
    public void testRefusedRootOfAdminIsExplainedByItsPlace() {
        assertEquals("resources[2] is in a location that does not hold its type", AdminAccessPolicy.describeRefusedRoot(2, publicResource(ResourceTypes.MODEL, "m")));
        assertEquals("resources[0] is in a location that does not hold its type", AdminAccessPolicy.describeRefusedRoot(0, publicResource(ResourceTypes.INTERCEPTOR, "i")));
        assertEquals("resources[3] is in a location that does not hold its type", AdminAccessPolicy.describeRefusedRoot(3, publicResource(ResourceTypes.ROUTER, "r")));
        assertEquals("resources[4] is in a location that does not hold its type",
                AdminAccessPolicy.describeRefusedRoot(4, descriptor(ResourceTypes.ALIAS, "bucketToken", "Users/someone/", "a")), "no user bucket holds an Alias");
        assertEquals("resources[5] is in a location that does not hold its type",
                AdminAccessPolicy.describeRefusedRoot(5, descriptor(ResourceTypes.MODEL, "bucketToken", "Users/someone/", "m")), "nor a Model");
        assertEquals("resources[1] must be in public/, platform/ or a bucket you may read",
                AdminAccessPolicy.describeRefusedRoot(1, descriptor(ResourceTypes.TOOL_SET, "bucketToken", "Users/someone/", "t")));
        assertEquals("resources[0] must be in public/, platform/ or a bucket you may read",
                AdminAccessPolicy.describeRefusedRoot(0, descriptor(ResourceTypes.APPLICATION, "bucketToken", "Users/someone/", "a")));
    }

    private static boolean isRootAllowed(DependencyAccessPolicy policy, ResourceDescriptor root) {
        return policy.selectAllowedRoots(Set.of(root)).contains(root);
    }

    private static final String OWN = "Users/me/";
    private static final String OTHER = "Users/other/";

    /** What the user policy asks of the access service and of the configuration. */
    private static final class UserSetup {
        private final Set<String> readable = new HashSet<>();
        private final AtomicInteger lookups = new AtomicInteger();
        private final AtomicInteger lookedUp = new AtomicInteger();
        private final Config merged = new Config();
        private final Config file = new Config();

        private UserSetup() {
            for (Config config : List.of(merged, file)) {
                config.setModels(new HashMap<>());
                config.setApplications(new HashMap<>());
                config.setInterceptors(new HashMap<>());
                config.setToolsets(new HashMap<>());
                config.setRouters(new HashMap<>());
                config.setAliases(new HashMap<>());
            }
        }

        private UserAccessPolicy policy(String... roles) {
            return new UserAccessPolicy(targets -> {
                lookups.incrementAndGet();
                lookedUp.addAndGet(targets.size());
                Map<ResourceDescriptor, Set<ResourceAccessType>> permissions = new HashMap<>();
                targets.forEach(target -> permissions.put(target, readable.contains(target.getName()) ? ResourceAccessType.READ_ONLY : Set.of()));
                return permissions;
            }, List.of(roles));
        }

        /** The configuration that a walk would hand to the policy. */
        private ConfigState snapshot() {
            return new ConfigState(merged, file, Map.of(), NO_BLOBS);
        }
    }

    /** No argument: no roles at all, which admits every caller. */
    private static Deployment entityWithRoles(ResourceTypes type, String... roles) {
        Deployment entity = switch (type) {
            case MODEL -> new Model();
            case APPLICATION -> new Application();
            case ROUTER -> new Router();
            case ALIAS -> new Alias();
            case TOOL_SET -> new ToolSet();
            default -> throw new IllegalArgumentException(type.toString());
        };
        entity.setUserRoles(roles.length == 0 ? null : Set.of(roles));
        return entity;
    }

    private static void putEntity(Config config, ResourceTypes type, String name, Deployment entity) {
        switch (type) {
            case MODEL -> config.getModels().put(name, (Model) entity);
            case APPLICATION -> config.getApplications().put(name, (Application) entity);
            case ROUTER -> config.getRouters().put(name, (Router) entity);
            case ALIAS -> config.getAliases().put(name, (Alias) entity);
            case TOOL_SET -> config.getToolsets().put(name, (ToolSet) entity);
            default -> throw new IllegalArgumentException(type.toString());
        }
    }

    /** No argument: no roles at all, which admits every caller. */
    private static Model modelWithRoles(String... roles) {
        Model model = new Model();
        model.setUserRoles(roles.length == 0 ? null : Set.of(roles));
        return model;
    }

    @Test
    public void testUserListsOnlyWhatTheCallerMayRead() {
        UserSetup setup = new UserSetup();
        setup.readable.addAll(Set.of("mine.png", "open.png", "app"));
        ResourceDescriptor own = descriptor(ResourceTypes.FILE, "tokenMe", OWN, "mine.png");
        ResourceDescriptor others = descriptor(ResourceTypes.FILE, "tokenOther", OTHER, "theirs.png");
        ResourceDescriptor open = publicResource(ResourceTypes.FILE, "open/open.png");
        ResourceDescriptor closed = publicResource(ResourceTypes.FILE, "closed/closed.png");
        ResourceDescriptor application = descriptor(ResourceTypes.APPLICATION, "tokenOther", OTHER, "app");

        assertEquals(Set.of(own, open, application), listed(setup.policy(), own, others, open, closed, application));
        assertEquals(1, setup.lookups.get(), "one lookup for the whole level");
        assertEquals(5, setup.lookedUp.get());
    }

    @Test
    public void testUserAsksNothingForConfigurationEntities() {
        UserSetup setup = new UserSetup();
        setup.merged.getModels().put("m", modelWithRoles());
        ResourceDescriptor model = platform(ResourceTypes.MODEL, "m");
        ResourceDescriptor interceptor = platform(ResourceTypes.INTERCEPTOR, "i");

        assertEquals(Set.of(model, interceptor), listed(setup.policy(), setup.snapshot(), model, interceptor));
        assertEquals(0, setup.lookups.get());
    }

    @Test
    public void testDeploymentOfTheConfigurationNeedsRoleThatAdmitsTheCaller() {
        UserSetup setup = new UserSetup();
        setup.merged.getModels().put("open", modelWithRoles());
        setup.merged.getModels().put("power", modelWithRoles("power-user"));
        Model nobody = new Model();
        nobody.setUserRoles(Set.of());
        setup.merged.getModels().put("nobody", nobody);
        setup.file.getModels().put("fileOnly", modelWithRoles("user"));
        Application restricted = new Application();
        restricted.setUserRoles(Set.of("power-user"));
        setup.merged.getApplications().put("restricted", restricted);
        ResourceDescriptor open = platform(ResourceTypes.MODEL, "open");
        ResourceDescriptor power = platform(ResourceTypes.MODEL, "power");
        ResourceDescriptor empty = platform(ResourceTypes.MODEL, "nobody");
        ResourceDescriptor fileOnly = FileConfigEntities.newDescriptor(ResourceTypes.MODEL, "fileOnly");
        ResourceDescriptor application = platform(ResourceTypes.APPLICATION, "restricted");
        ResourceDescriptor unknown = platform(ResourceTypes.MODEL, "unknown");
        Set<ResourceDescriptor> all = new LinkedHashSet<>(List.of(open, power, empty, fileOnly, application, unknown));

        assertEquals(Set.of(open, fileOnly), setup.policy("user").selectListable(all, setup.snapshot()),
                "no role of the caller, empty roles, or no entity");
        assertEquals(Set.of(open, power, fileOnly, application), setup.policy("user", "power-user").selectListable(all, setup.snapshot()));
    }

    @ParameterizedTest
    @EnumSource(value = ResourceTypes.class, names = {"MODEL", "ROUTER", "ALIAS", "TOOL_SET"})
    public void testEntityOfTheConfigurationNeedsRoleThatAdmitsTheCaller(ResourceTypes type) {
        UserSetup setup = new UserSetup();
        putEntity(setup.merged, type, "open", entityWithRoles(type));
        putEntity(setup.merged, type, "power", entityWithRoles(type, "power-user"));
        Deployment nobody = entityWithRoles(type);
        nobody.setUserRoles(Set.of());
        putEntity(setup.merged, type, "nobody", nobody);
        putEntity(setup.file, type, "fileOnly", entityWithRoles(type, "user"));
        ResourceDescriptor open = platform(type, "open");
        ResourceDescriptor power = platform(type, "power");
        ResourceDescriptor empty = platform(type, "nobody");
        ResourceDescriptor fileOnly = FileConfigEntities.newDescriptor(type, "fileOnly");
        ResourceDescriptor unknown = platform(type, "unknown");
        Set<ResourceDescriptor> all = new LinkedHashSet<>(List.of(open, power, empty, fileOnly, unknown));

        assertEquals(Set.of(open, fileOnly), setup.policy("user").selectListable(all, setup.snapshot()), type + ": no role of the caller, empty roles, or no entity");
        assertEquals(Set.of(open, power, fileOnly), setup.policy("user", "power-user").selectListable(all, setup.snapshot()), type.toString());
        assertEquals(0, setup.lookups.get(), "the roles decide, no lookup of the right to read");
    }

    @ParameterizedTest
    @EnumSource(value = ResourceTypes.class, names = {"MODEL", "APPLICATION", "ROUTER", "ALIAS", "TOOL_SET"})
    public void testPlatformBlobWhoseShortNameMoreThanOneBlobHoldsIsNotAdmittedByTheRolesOfTheEntityOfTheConfiguration(ResourceTypes type) {
        UserSetup setup = new UserSetup();
        putEntity(setup.merged, type, "shared", entityWithRoles(type));
        putEntity(setup.merged, type, "solo", entityWithRoles(type));
        PlatformBlobPaths blobs = PlatformBlobPathsTestSupport.createSeeded(mock(ResourceService.class), Map.of(type,
                Map.of("shared", List.of("open/shared", "restricted/shared"), "solo", List.of("solo"))));
        ConfigState snapshot = new ConfigState(setup.merged, setup.file, Map.of(), blobs);
        ResourceDescriptor oneOfTwo = platform(type, "restricted/shared");
        ResourceDescriptor alone = platform(type, "solo");

        assertEquals(Set.of(alone), setup.policy("user").selectListable(new LinkedHashSet<>(List.of(oneOfTwo, alone)), snapshot),
                type + ": the roles of the entity under the short name may be those of the other blob");
    }

    @Test
    public void testUserDecidesOnTheGivenSnapshotNotOnLaterConfiguration() {
        UserSetup setup = new UserSetup();
        setup.merged.getModels().put("m", modelWithRoles("power-user"));
        ConfigState admitting = setup.snapshot();
        Config later = new Config();
        later.setModels(new HashMap<>(Map.of("m", modelWithRoles("someone-else"))));
        ConfigState refusing = new ConfigState(later, null, Map.of(), NO_BLOBS);
        ResourceDescriptor model = platform(ResourceTypes.MODEL, "m");
        UserAccessPolicy policy = setup.policy("power-user");

        assertEquals(Set.of(model), listed(policy, admitting, model));
        assertEquals(Set.of(), listed(policy, refusing, model), "the same policy, another publication: the roles of that one decide");
    }

    @Test
    public void testToolSetInTheStoresOfTheUserIsListedByTheRightToRead() {
        UserSetup setup = new UserSetup();
        setup.readable.add("mine");
        ResourceDescriptor own = descriptor(ResourceTypes.TOOL_SET, "tokenMe", OWN, "mine");
        ResourceDescriptor others = descriptor(ResourceTypes.TOOL_SET, "tokenOther", OTHER, "theirs");
        ResourceDescriptor open = publicResource(ResourceTypes.TOOL_SET, "open");
        setup.readable.add("open");

        assertEquals(Set.of(own, open), listed(setup.policy(), setup.snapshot(), own, others, open));
        assertTrue(isRootAllowed(setup.policy(), own), "a ToolSet in the own bucket is a root, by the right to read");
        assertTrue(isRootAllowed(setup.policy(), open), "a ToolSet in public/ is a root, by the right to read and not by its roles");
        assertFalse(isRootAllowed(setup.policy(), others), "a ToolSet that the caller may not read is not a root");
    }

    @Test
    public void testUserSupportsTheStoresOfTheUserAndNothingElse() {
        UserAccessPolicy policy = new UserSetup().policy();

        assertTrue(policy.isSupported(descriptor(ResourceTypes.APPLICATION, "tokenMe", OWN, "a")));
        assertTrue(policy.isSupported(descriptor(ResourceTypes.PROMPT, "tokenOther", OTHER, "p")));
        assertTrue(policy.isSupported(descriptor(ResourceTypes.FILE, "tokenKey", "Keys/project/", "f")));
        assertFalse(policy.isSupported(descriptor(ResourceTypes.MODEL, "tokenMe", OWN, "m")), "a Model is not stored in a user bucket");
        assertFalse(policy.isSupported(descriptor(ResourceTypes.FILE, "reviewToken", "public/publications/p1/", "a.txt")), "a review bucket");
        assertFalse(policy.isSupported(descriptor(ResourceTypes.CONVERSATION, "tokenMe", OWN, "c")), "a type outside the table");
        assertTrue(policy.isSupported(descriptor(ResourceTypes.FILE, "tokenMe", OWN, "folder/")), "a folder is a candidate, never a root");
        assertFalse(policy.isSupported(platform(ResourceTypes.FILE, "f")), "platform has no files");
    }

    @Test
    public void testPublicAliasIsListedByTheRightToReadWhateverItsRoles() {
        UserSetup setup = new UserSetup();
        setup.readable.add("fast");
        ResourceDescriptor readable = publicResource(ResourceTypes.ALIAS, "fast");
        ResourceDescriptor closed = publicResource(ResourceTypes.ALIAS, "closed");

        assertEquals(Set.of(readable), listed(setup.policy("user"), readable, closed), "the roles of a stored alias are not asked, the right to read is");
        assertEquals(1, setup.lookups.get(), "one lookup of the right to read for the level");
    }

    @Test
    public void testUserRootIsOwnSharedOrPublicAndReadable() {
        UserSetup setup = new UserSetup();
        setup.readable.addAll(Set.of("mine", "shared", "open"));
        UserAccessPolicy policy = setup.policy();

        assertTrue(isRootAllowed(policy, descriptor(ResourceTypes.APPLICATION, "tokenMe", OWN, "mine")));
        assertTrue(isRootAllowed(policy, descriptor(ResourceTypes.APPLICATION, "tokenOther", OTHER, "shared")));
        assertTrue(isRootAllowed(policy, publicResource(ResourceTypes.APPLICATION, "open")));
        assertFalse(isRootAllowed(policy, descriptor(ResourceTypes.APPLICATION, "tokenOther", OTHER, "theirs")), "not readable");
        assertFalse(isRootAllowed(policy, publicResource(ResourceTypes.APPLICATION, "closed")), "a public folder that does not allow the caller");
        assertFalse(isRootAllowed(policy, platform(ResourceTypes.APPLICATION, "mine")), "platform is never a root of a caller");
        assertFalse(isRootAllowed(policy, FileConfigEntities.newDescriptor(ResourceTypes.APPLICATION, "mine")), "the file configuration is not a root");
        assertFalse(isRootAllowed(policy, descriptor(ResourceTypes.FILE, "tokenMe", OWN, "mine")), "a File is not a root");
        assertTrue(isRootAllowed(policy, descriptor(ResourceTypes.TOOL_SET, "tokenMe", OWN, "mine")), "a ToolSet in the own bucket");
        assertFalse(isRootAllowed(policy, platform(ResourceTypes.MODEL, "mine")), "a platform Model is for an admin only");
        assertFalse(isRootAllowed(policy, platform(ResourceTypes.INTERCEPTOR, "mine")), "a platform Interceptor is for an admin only");
        assertFalse(isRootAllowed(policy, platform(ResourceTypes.ROUTER, "mine")), "a platform Router is for an admin only");
        assertTrue(isRootAllowed(policy, publicResource(ResourceTypes.ALIAS, "open")), "a public Alias is a root by the right to read");
        assertFalse(isRootAllowed(policy, publicResource(ResourceTypes.ALIAS, "closed")), "a public Alias the caller may not read");
        assertFalse(isRootAllowed(policy, publicResource(ResourceTypes.ALIAS, "team/open")), "a body in a folder of aliases/public/ is no alias");
        assertFalse(isRootAllowed(policy, platform(ResourceTypes.ALIAS, "open")), "a platform Alias is for an admin only");
        assertFalse(isRootAllowed(policy, descriptor(ResourceTypes.ALIAS, "tokenMe", OWN, "mine")), "no Alias lives in a user bucket");
        assertFalse(isRootAllowed(policy, publicResource(ResourceTypes.MODEL, "open")), "a Model does not live in public/");
        assertFalse(isRootAllowed(policy, descriptor(ResourceTypes.MODEL, "tokenMe", OWN, "mine")), "a Model does not live in a user bucket");
    }

    @Test
    public void testRootsAreSelectedWithOneLookupWhateverTheirNumber() {
        UserSetup setup = new UserSetup();
        setup.readable.addAll(Set.of("mine", "shared"));
        ResourceDescriptor mine = descriptor(ResourceTypes.APPLICATION, "tokenMe", OWN, "mine");
        ResourceDescriptor shared = descriptor(ResourceTypes.APPLICATION, "tokenOther", OTHER, "shared");
        ResourceDescriptor theirs = descriptor(ResourceTypes.APPLICATION, "tokenOther", OTHER, "theirs");
        ResourceDescriptor open = publicResource(ResourceTypes.APPLICATION, "open");
        ResourceDescriptor folder = publicResource(ResourceTypes.APPLICATION, "folder/");
        ResourceDescriptor platform = platform(ResourceTypes.APPLICATION, "mine");

        Set<ResourceDescriptor> allowed = setup.policy().selectAllowedRoots(new LinkedHashSet<>(List.of(mine, shared, theirs, open, folder, platform)));

        assertEquals(Set.of(mine, shared), allowed);
        assertEquals(1, setup.lookups.get(), "one lookup for all the roots");
        assertEquals(4, setup.lookedUp.get(), "only what the structure admits is looked up: not the folder and not platform");
    }

    @Test
    public void testNoLookupWhenNoRootIsAdmittedByItsStructure() {
        UserSetup setup = new UserSetup();

        Set<ResourceDescriptor> allowed = setup.policy().selectAllowedRoots(Set.of(platform(ResourceTypes.APPLICATION, "a"),
                publicResource(ResourceTypes.APPLICATION, "folder/"), descriptor(ResourceTypes.FILE, "tokenMe", OWN, "f")));

        assertEquals(Set.of(), allowed);
        assertEquals(0, setup.lookups.get());
    }

    @Test
    public void testUserInterceptorOfTheFileConfigurationIsListed() {
        UserSetup setup = new UserSetup();
        setup.file.getInterceptors().put("audit", new Interceptor());
        ResourceDescriptor interceptor = FileConfigEntities.newDescriptor(ResourceTypes.INTERCEPTOR, "audit");

        assertEquals(Set.of(interceptor), listed(setup.policy(), setup.snapshot(), interceptor));
    }

    @Test
    public void testAdminAcceptsRootsInUserBucketsOnlyWhenTheCallerMayReadThem() {
        UserSetup setup = new UserSetup();
        setup.readable.addAll(Set.of("mine", "shared", "team"));
        AdminAccessPolicy admin = new AdminAccessPolicy(setup.policy());
        ResourceDescriptor mine = descriptor(ResourceTypes.APPLICATION, "tokenMe", OWN, "mine");
        ResourceDescriptor shared = descriptor(ResourceTypes.APPLICATION, "tokenOther", OTHER, "shared");
        ResourceDescriptor theirs = descriptor(ResourceTypes.APPLICATION, "tokenOther", OTHER, "theirs");
        ResourceDescriptor folder = descriptor(ResourceTypes.APPLICATION, "tokenMe", OWN, "team/");
        ResourceDescriptor open = publicResource(ResourceTypes.APPLICATION, "closed-to-users");
        ResourceDescriptor platformRoot = platform(ResourceTypes.APPLICATION, "p");
        ResourceDescriptor review = descriptor(ResourceTypes.APPLICATION, "reviewToken", "public/publications/p1/", "a");
        ResourceDescriptor reviewOfMine = descriptor(ResourceTypes.APPLICATION, "reviewMe", "Users/me/publications/p1/", "review-of-mine");
        ResourceDescriptor reviewOfOther = descriptor(ResourceTypes.APPLICATION, "reviewOther", "Users/other/publications/p1/", "review-of-other");
        setup.readable.addAll(Set.of("review-of-mine", "review-of-other")); // the admin READ that every review copy grants

        Set<ResourceDescriptor> allowed = admin.selectAllowedRoots(new LinkedHashSet<>(List.of(mine, shared, theirs, folder, open, platformRoot, review,
                reviewOfMine, reviewOfOther)));

        assertEquals(Set.of(mine, shared, open, platformRoot), allowed,
                "public/ and platform/ as before, a user bucket by the right to read, a review bucket never, though READ is granted there");
        assertEquals(1, setup.lookups.get(), "one lookup for all the roots in user buckets");
        assertEquals(3, setup.lookedUp.get(), "only the roots of user buckets that are not folders are looked up");
    }

    @Test
    public void testAdminListsUserBucketResourceByTheRightToReadAndTheRestWithoutLookup() {
        UserSetup setup = new UserSetup();
        setup.readable.add("mine.png");
        ResourceDescriptor own = descriptor(ResourceTypes.FILE, "tokenMe", OWN, "mine.png");
        ResourceDescriptor others = descriptor(ResourceTypes.FILE, "tokenOther", OTHER, "theirs.png");
        ResourceDescriptor model = platform(ResourceTypes.MODEL, "restricted");
        ResourceDescriptor publicFile = publicResource(ResourceTypes.FILE, "closed/c.png");
        ResourceDescriptor entity = FileConfigEntities.newDescriptor(ResourceTypes.MODEL, "fm");
        setup.merged.getModels().put("restricted", modelWithRoles("nobody-has-this"));

        Set<ResourceDescriptor> allowed = listed(new AdminAccessPolicy(setup.policy("user")), setup.snapshot(), own, others, model, publicFile, entity);

        assertEquals(Set.of(own, model, publicFile, entity), allowed, "the roles of a deployment are not checked, the public rules are not asked");
        assertEquals(1, setup.lookups.get());
        assertEquals(2, setup.lookedUp.get(), "only the two user-bucket files are looked up");
    }

    @Test
    public void testAdminLevelWithoutUserBucketTargetsAsksNothing() {
        UserSetup setup = new UserSetup();

        Set<ResourceDescriptor> allowed = listed(new AdminAccessPolicy(setup.policy()), setup.snapshot(),
                platform(ResourceTypes.MODEL, "m"), publicResource(ResourceTypes.FILE, "a.png"));

        assertEquals(2, allowed.size());
        assertEquals(0, setup.lookups.get());
    }

    @Test
    public void testBodyIsReadableExceptConfigurationForUser() {
        UserAccessPolicy user = new UserSetup().policy();
        ResourceDescriptor model = platform(ResourceTypes.MODEL, "m");
        ResourceDescriptor interceptor = FileConfigEntities.newDescriptor(ResourceTypes.INTERCEPTOR, "audit");
        ResourceDescriptor own = descriptor(ResourceTypes.APPLICATION, "tokenMe", OWN, "mine");
        ResourceDescriptor open = publicResource(ResourceTypes.APPLICATION, "open");

        assertTrue(ADMIN.isBodyReadable(model));
        assertTrue(ADMIN.isBodyReadable(interceptor));
        assertTrue(ADMIN.isBodyReadable(own));
        assertFalse(user.isBodyReadable(model), "a platform deployment is seen by roles, not read");
        assertFalse(user.isBodyReadable(interceptor), "nor is an entity of the file configuration");
        assertTrue(user.isBodyReadable(own));
        assertTrue(user.isBodyReadable(open));
    }
}
