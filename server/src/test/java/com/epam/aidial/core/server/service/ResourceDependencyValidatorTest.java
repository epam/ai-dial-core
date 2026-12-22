package com.epam.aidial.core.server.service;

import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.config.ResourceDependency;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every branch of the write-time rules: the shape table (400s) and the user-authored
 * governance ceiling (403s).
 */
public class ResourceDependencyValidatorTest {

    private static ResourceDependency dependency(String url) {
        return new ResourceDependency()
                .setKind(ResourceDependency.KIND)
                .setLinkId("lnk_1")
                .setTarget(new ResourceDependency.Target().setUrl(url))
                .setAccess(Set.of(ResourceAccessType.READ));
    }

    private static Application appWith(ResourceDependency... dependencies) {
        return new Application().setResourceDependencies(List.of(dependencies));
    }

    // ---- shape: the two valid forms ----

    @Test
    void acceptsConcreteGlobalViewFolderTarget() {
        assertDoesNotThrow(() -> validateShape(
                appWith(dependency("files/public/policies/").setAccess(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE)))));
    }

    @Test
    void acceptsCurrentUserPlaceholderTarget() {
        assertDoesNotThrow(() -> validateShape(appWith(dependency("skills/{current-user}/"))));
    }

    @Test
    void acceptsProjectTargets() {
        assertDoesNotThrow(() -> validateShape(appWith(dependency("projects/{current-user}/")
                .setAccess(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE)))));
        assertDoesNotThrow(() -> validateShape(appWith(dependency("projects/public/team-project/"))));
    }

    @Test
    void acceptsFileTargetWithoutTrailingSlash() {
        assertDoesNotThrow(() -> validateShape(appWith(dependency("prompts/public/my-prompt"))));
    }

    // ---- shape: the star ----

    @Test
    void acceptsTheStarWithReadAndWrite() {
        ResourceDependency star = dependency("*").setAccess(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE));

        assertDoesNotThrow(() -> validateShape(appWith(star, dependency("files/public/folder/").setLinkId("lnk_2"))));
        assertTrue(ResourceDependencyValidator.isStar(star));
        assertFalse(ResourceDependencyValidator.isStar(dependency("files/public/*/")));
    }

    @Test
    void starLimitOfDeclaredStarWithShareOnlyIsEmpty() {
        ResourceDependency star = dependency("*").setAccess(Set.of(ResourceAccessType.SHARE));

        assertTrue(ResourceDependencyValidator.starLimit(star).isEmpty());
    }

    @Test
    void rejectsSecondStar() {
        Application application = appWith(dependency("*"), dependency("*").setLinkId("lnk_2"));

        assertTrue(validatorShapeMessage(application).contains("resourceDependencies[1]: a section holds at most one star"));
    }

    @Test
    void acceptsLegacyRequiredStar() {
        ResourceDependency star = ProxyUtil.convertToObject("""
                {"kind":"dial.resourceLink","link_id":"lnk_1","target":{"url":"*"},"access":["read"],"required":true}
                """, ResourceDependency.class);

        assertNull(ResourceDependencyValidator.findShapeError(appWith(star), true));
        assertFalse(ProxyUtil.convertToString(star).contains("\"required\""));
    }

    @Test
    void acceptsExplicitEntryNextToTheStar() {
        Application application = appWith(dependency("*"), dependency("files/public/folder/").setLinkId("lnk_2"));

        assertNull(ResourceDependencyValidator.findShapeError(application, true));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "false", "true", "null", "\"legacy\"", "1", "{\"legacy\":true}", "[true,\"legacy\"]"})
    void testLegacyPropertyKeepsRequestShapeChecks(String value) throws Exception {
        String legacy = value.isEmpty() ? "" : ",\"required\":" + value;
        for (String url : List.of("*", "files/{current-user}/reports/")) {
            String entry = "{\"kind\":\"dial.resourceLink\",\"link_id\":\"l1\",\"target\":{\"url\":\"" + url
                    + "\"},\"access\":[\"read\",\"write\"]" + legacy + "}";
            ObjectNode json = (ObjectNode) ProxyUtil.MAPPER.readTree(entry);
            List<ObjectNode> invalid = List.of(json.deepCopy().put("kind", "other"), json.deepCopy().putNull("kind"),
                    json.deepCopy().putNull("link_id"), json.deepCopy().put("link_id", " "), json.deepCopy().putNull("target"),
                    json.deepCopy().putNull("access"), json.deepCopy().<ObjectNode>set("access", JsonNodeFactory.instance.arrayNode()),
                    json.deepCopy().<ObjectNode>set("access", JsonNodeFactory.instance.arrayNode().add("share")),
                    json.deepCopy().<ObjectNode>set("target", JsonNodeFactory.instance.objectNode().put("url", " " + url)),
                    json.deepCopy().<ObjectNode>set("target", JsonNodeFactory.instance.objectNode().put("url", "models/public/m")),
                    json.deepCopy().<ObjectNode>set("target", JsonNodeFactory.instance.objectNode().put("url", "applications/public/a")),
                    json.deepCopy().<ObjectNode>set("target", JsonNodeFactory.instance.objectNode().put("url", "toolsets/public/t")),
                    json.deepCopy().<ObjectNode>set("target", JsonNodeFactory.instance.objectNode().put("url", "files/public/%zz")));
            for (String section : List.of("resource_dependencies", "resourceDependencies")) {
                Application valid = ProxyUtil.convertToObject("{\"" + section + "\":[" + entry + "]}", Application.class);
                assertNull(ResourceDependencyValidator.findShapeError(valid, true));
                assertFalse(ProxyUtil.convertToString(valid).contains("\"required\""));
                for (ObjectNode violation : invalid) {
                    Application application = ProxyUtil.convertToObject("{\"" + section + "\":[" + violation + "]}", Application.class);
                    assertNotNull(ResourceDependencyValidator.findShapeError(application, true), violation::toString);
                }
                Application nullEntry = ProxyUtil.convertToObject("{\"" + section + "\":[null," + entry + "]}", Application.class);
                assertTrue(ResourceDependencyValidator.findShapeError(nullEntry, true).contains("entry is null"));
                Application duplicate = ProxyUtil.convertToObject("{\"" + section + "\":[" + entry + "," + entry + "]}", Application.class);
                assertTrue(ResourceDependencyValidator.findShapeError(duplicate, true).contains("duplicate linkId"));
                if (url.equals("*")) {
                    String second = json.deepCopy().put("link_id", "l2").toString();
                    Application stars = ProxyUtil.convertToObject("{\"" + section + "\":[" + entry + "," + second + "]}", Application.class);
                    assertTrue(ResourceDependencyValidator.findShapeError(stars, true).contains("at most one star"));
                }
                String tooMany = IntStream.range(0, 101).mapToObj(i -> entry).collect(java.util.stream.Collectors.joining(","));
                Application oversized = ProxyUtil.convertToObject("{\"" + section + "\":[" + tooMany + "]}", Application.class);
                assertEquals("Invalid resource dependencies: resourceDependencies: the section exceeds 100 entries",
                        ResourceDependencyValidator.findShapeError(oversized, true));
            }
        }
    }

    @Test
    void rejectsDelegatedStar() {
        Application application = appWith(dependency("*").setDelegate(true));

        assertEquals("Invalid resource dependencies: resourceDependencies[0]: the star is never a delegated link",
                ResourceDependencyValidator.findShapeError(application, true));
    }

    @Test
    void rejectsStarInsidePath() {
        assertTrue(validatorShapeMessage(appWith(dependency("files/public/*"))).contains("wildcards are not allowed"));
        assertTrue(validatorShapeMessage(appWith(dependency("/*"))).contains("target must start with a declarable resource type"));
    }

    // ---- shape: record fields ----

    @Test
    void rejectsWrongKind() {
        Application application = appWith(dependency("files/public/folder/").setKind("dial.resource"));

        HttpException error = assertThrows(HttpException.class, () -> validateShape(application));
        assertEquals(HttpStatus.BAD_REQUEST, error.getStatus());
        assertTrue(error.getMessage().contains("kind"));
    }

    @Test
    void rejectsMissingAndDuplicateLinkIds() {
        Application missing = appWith(dependency("files/public/folder/").setLinkId(" "));
        Application duplicate = appWith(dependency("files/public/folder/"), dependency("files/public/other/"));

        assertTrue(validatorShapeMessage(missing).contains("linkId is required"));
        assertTrue(validatorShapeMessage(duplicate).contains("duplicate linkId"));
    }

    @Test
    void rejectsMissingTargetUrl() {
        Application application = appWith(dependency(null));

        assertTrue(validatorShapeMessage(application).contains("target.url is required"));
    }

    @Test
    void rejectsEmptyAccessAndShareAccess() {
        Application empty = appWith(dependency("files/public/folder/").setAccess(Set.of()));
        Application share = appWith(dependency("files/public/folder/").setAccess(Set.of(ResourceAccessType.SHARE)));

        assertTrue(validatorShapeMessage(empty).contains("access must not be empty"));
        assertTrue(validatorShapeMessage(share).contains("SHARE"));
    }

    @Test
    void rejectsWriteOnApplicationsAndToolsets() {
        Set<ResourceAccessType> readWrite = Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE);

        assertTrue(validatorShapeMessage(appWith(dependency("applications/{current-user}/").setAccess(readWrite)))
                .contains("WRITE is not a dependency right on applications"));
        assertTrue(validatorShapeMessage(appWith(dependency("toolsets/public/x/").setAccess(Set.of(ResourceAccessType.WRITE))))
                .contains("WRITE is not a dependency right on toolsets"));
        assertDoesNotThrow(() -> validateShape(appWith(dependency("applications/{current-user}/"), dependency("toolsets/public/x/")
                .setLinkId("lnk_2"))));
        assertDoesNotThrow(() -> validateShape(appWith(dependency("files/{current-user}/").setAccess(readWrite))));
    }

    @Test
    void rejectsExplicitNullAccessAsValidationError() {
        // An explicit JSON null defeats the field default; it must surface as a 400, not a 500.
        Application application = appWith(dependency("files/public/folder/").setAccess(null));

        assertTrue(validatorShapeMessage(application).contains("access must not be empty"));
    }

    @Test
    void rejectsNullEntry() {
        Application application = new Application()
                .setResourceDependencies(Arrays.asList(dependency("files/public/folder/"), null));

        assertTrue(validatorShapeMessage(application).contains("entry is null"));
    }

    // ---- shape: the target language ----

    @Test
    void rejectsConcreteUsersUrlAsShapeError() {
        Application application = appWith(dependency("users/someone/files/folder/"));

        assertTrue(validatorShapeMessage(application).contains("{current-user}"));
    }

    @Test
    void rejectsUnknownRootSegment() {
        Application application = appWith(dependency("buckets/public/folder/"));

        assertTrue(validatorShapeMessage(application).contains("declarable resource type"));
    }

    @Test
    void rejectsPlaceholderOutsideTheBucketSlot() {
        // Token at i == 2 — a folder literally named {current-user} deeper in the url.
        assertTrue(validatorShapeMessage(appWith(dependency("files/public/{current-user}/folder/")))
                .contains("only as the bucket segment"));

        // Token at i == 0 — placeholder used where the type belongs.
        assertTrue(validatorShapeMessage(appWith(dependency("{current-user}/skills/")))
                .contains("declarable resource type"));

        // a bare "current-user" is an ordinary folder name, only the braced token is reserved
        assertDoesNotThrow(() -> validateShape(appWith(dependency("files/current-user/folder/"))));
        assertDoesNotThrow(() -> validateShape(appWith(dependency("files/public/current-user/x/"))));
    }

    @Test
    void rejectsMalformedBucketSegment() {
        // the bucket is opaque at write time, but must still be a valid path element
        for (String url : List.of("files/%0A/x/", "files/a%2Fb/x/", "files/{curent-user}/notes/", "files/%7Bfoo%7D/x/", "files/a%zz/x/")) {
            assertTrue(validatorShapeMessage(appWith(dependency(url))).contains("not a valid resource url"), url);
        }
        assertTrue(validatorShapeMessage(appWith(dependency("files/*/x/"))).contains("wildcards"));
        assertTrue(validatorShapeMessage(appWith(dependency("files/../x/"))).contains("not a valid resource url"));
        assertTrue(validatorShapeMessage(appWith(dependency("files/%2e%2e/x/"))).contains("not a valid resource url"));
    }

    @Test
    void rejectsTargetThatIsNotValidUrlEncoding() {
        for (String url : List.of("files/public/my folder/", "files/public/100%/", "files/public/a%0Ab/")) {
            assertTrue(validatorShapeMessage(appWith(dependency(url))).contains("not a valid resource url"), url);
        }
    }

    @Test
    void rejectsWildcardsAndRelativeSegments() {
        // dot segments are rejected by ResourceDescriptorFactory (#2165)
        assertTrue(validatorShapeMessage(appWith(dependency("files/public/*/folder/"))).contains("wildcards"));
        assertTrue(validatorShapeMessage(appWith(dependency("files/public/../users/x/"))).contains("not a valid resource url"));
        assertTrue(validatorShapeMessage(appWith(dependency("files/public//folder/"))).contains("empty segments"));
    }

    @Test
    void rejectsPercentEncodedBannedTokens() {
        // the bans apply to decoded elements, so encoding a banned token does not smuggle it through
        assertTrue(validatorShapeMessage(appWith(dependency("files/public/%2e%2e/x/"))).contains("not a valid resource url"));
        assertTrue(validatorShapeMessage(appWith(dependency("files/public/%2a/"))).contains("wildcards"));
        assertTrue(validatorShapeMessage(appWith(dependency("files/public/%7Bcurrent-user%7D/f/"))).contains("only as the bucket segment"));
        assertTrue(validatorShapeMessage(appWith(dependency("%75sers/bob/files/"))).contains("{current-user}"));
    }

    @Test
    void rejectsEncodedSlashInBothForms() {
        // an encoded slash decodes inside one element: the factory rejects it, so "..%2F.." cannot become relative segments
        assertTrue(validatorShapeMessage(appWith(dependency("files/{current-user}/..%2F..%2Fx/"))).contains("not a valid resource url"));
        assertTrue(validatorShapeMessage(appWith(dependency("files/public/..%2Fx/"))).contains("not a valid resource url"));
    }

    @Test
    void rejectsBucketLevelTargetWithoutTrailingSlash() {
        assertTrue(validatorShapeMessage(appWith(dependency("files/public"))).contains("not the type root"));
        assertTrue(validatorShapeMessage(appWith(dependency("skills/{current-user}"))).contains("not the type root"));
    }

    @Test
    void rejectsRepeatedTrailingSlash() {
        assertTrue(validatorShapeMessage(appWith(dependency("skills/{current-user}//"))).contains("empty segments"));
    }

    @Test
    void rejectsCharactersNoStoredNameCanHave() {
        assertTrue(validatorShapeMessage(appWith(dependency("files/public/%7Bfoo%7D/"))).contains("not a valid resource url"));
    }

    @Test
    void acceptsPercentEncodedPlaceholder() {
        assertDoesNotThrow(() -> validateShape(appWith(dependency("skills/%7Bcurrent-user%7D/"))));
    }

    @Test
    void acceptsLegitimatelyEncodedSegments() {
        assertDoesNotThrow(() -> validateShape(appWith(dependency("files/public/my%20folder/"))));
    }

    @Test
    void rejectsSectionOverTheCap() {
        List<ResourceDependency> section = IntStream.rangeClosed(1, ResourceDependencyValidator.MAX_DECLARED_DEPENDENCIES + 1)
                .mapToObj(i -> dependency("files/public/folder" + i + "/").setLinkId("lnk_" + i).setAccess(Set.of()))
                .toList();
        Application application = new Application().setResourceDependencies(section);

        // the entries are invalid too, but over the cap none of them is inspected
        assertEquals("Invalid resource dependencies: resourceDependencies: the section exceeds "
                + ResourceDependencyValidator.MAX_DECLARED_DEPENDENCIES + " entries",
                findShapeError(application));

        // a router's section has the same cap
        List<ResourceDependency> links = IntStream.rangeClosed(1, ResourceDependencyValidator.MAX_DECLARED_DEPENDENCIES + 1)
                .mapToObj(i -> link("models/platform/m" + i).setLinkId("lnk_" + i))
                .toList();
        assertEquals("Invalid resource dependencies: resourceDependencies: the section exceeds "
                + ResourceDependencyValidator.MAX_DECLARED_DEPENDENCIES + " entries",
                ResourceDependencyValidator.findRouterError(links));
        assertNull(ResourceDependencyValidator.findRouterError(links.subList(0, ResourceDependencyValidator.MAX_DECLARED_DEPENDENCIES)));
    }

    @Test
    void rejectsBareTypeRootAsTooBroad() {
        // one segment is a whole global view across every bucket
        assertTrue(validatorShapeMessage(appWith(dependency("files"))).contains("not the type root"));

        // "public" is a bucket, never a type
        assertTrue(validatorShapeMessage(appWith(dependency("public/"))).contains("declarable resource type"));

        // type + bucket: one bucket's whole folder of that type
        assertDoesNotThrow(() -> validateShape(appWith(dependency("skills/{current-user}/"))));
        assertDoesNotThrow(() -> validateShape(appWith(dependency("files/public/"))));
    }

    @Test
    void internalEngineTypesAreRejectedAtWriteTime() {
        // internal engine types are never declarable, in either form
        assertTrue(validatorShapeMessage(appWith(dependency("credentials/{current-user}/")))
                .contains("declarable resource type"));
        assertTrue(validatorShapeMessage(appWith(dependency("keys/{current-user}/")))
                .contains("declarable resource type"));
        assertTrue(validatorShapeMessage(appWith(dependency("models/{current-user}/")))
                .contains("declarable resource type"));
        assertTrue(validatorShapeMessage(appWith(dependency("credentials/public/x/")))
                .contains("declarable resource type"));
    }

    @Test
    void rejectsSlashOnlyTargetUrl() {
        // A url of slashes only splits to zero segments — a shape error, not a crash.
        assertTrue(validatorShapeMessage(appWith(dependency("//"))).contains("target.url is required"));
    }

    @Test
    void emptyAndAbsentSectionsPassShape() {
        assertDoesNotThrow(() -> validateShape(new Application()));
        assertDoesNotThrow(() -> validateShape(new Application().setResourceDependencies(List.of())));
    }

    @Test
    void rootLevelPersonalDeclarationIsUnexpressible() {
        // the old root-level personal shapes are now shape errors (400), not a ceiling violation
        assertTrue(validatorShapeMessage(appWith(dependency("{current-user}/")))
                .contains("declarable resource type"));
        assertTrue(validatorShapeMessage(appWith(dependency("current-user/rootstuff/")))
                .contains("declarable resource type"));
    }

    // ---- findShapeError ----

    @Test
    void findShapeErrorReportsEveryProblem() {
        Application application = appWith(
                dependency("files/public/*/").setKind("wrong").setAccess(Set.of()),
                dependency("users/x/y/"));

        String error = findShapeError(application);

        assertTrue(error.contains("[0]: kind must be"), error);
        assertTrue(error.contains("[0]: wildcards are not allowed"), error);
        assertTrue(error.contains("[0]: access must not be empty"), error);
        assertTrue(error.contains("[1]: personal targets are declared as"), error);
    }

    @Test
    void findShapeErrorIsNullForValidSection() {
        assertEquals(null, findShapeError(appWith(dependency("skills/{current-user}/"))));
    }

    @Test
    void rejectsSurroundingWhitespaceInTargetUrl() {
        assertTrue(validatorShapeMessage(appWith(dependency(" files/public/f/"))).contains("surrounding whitespace"));
        assertTrue(validatorShapeMessage(appWith(dependency("files/public/f/ "))).contains("surrounding whitespace"));
        assertTrue(validatorShapeMessage(appWith(dependency("\tskills/{current-user}/"))).contains("surrounding whitespace"));
    }

    // ---- delegated links ----

    @Test
    void delegatedLinkOnlyInThePlatformBucket() {
        Application application = appWith(link("models/platform/hidden-model"));

        assertDoesNotThrow(() -> ResourceDependencyValidator.validateShape(application, true));
        assertTrue(validatorShapeMessage(application).contains("allowed only in an application of the platform bucket"));
    }

    @Test
    void delegatedLinkTargetsOneDeploymentByUrl() {
        for (String url : List.of("models/platform/m", "applications/platform/a", "routers/platform/r", "aliases/platform/a",
                "aliases/public/a-v1")) {
            assertNull(ResourceDependencyValidator.findShapeError(appWith(link(url)), true), url);
        }
        for (String url : List.of("files/public/policies/", "toolsets/platform/search", "applications/public/some-app",
                "aliases/platform/", "models/platform", "models/public/m", "interceptors/platform/i", "models/platform/a//b",
                "aliases/public/team/x", "aliases/platform/a/b")) {
            String error = ResourceDependencyValidator.findShapeError(appWith(link(url)), true);
            assertNotNull(error, url);
            assertTrue(error.startsWith("Invalid resource dependencies: "), error);
        }
    }

    @Test
    void delegatedLinkHasReadAccessOnly() {
        String write = ResourceDependencyValidator.findShapeError(
                appWith(link("models/platform/m").setAccess(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE))), true);
        assertTrue(write.contains("read access only"), write);
    }

    @Test
    void routerSectionHoldsDelegatedLinksOnly() {
        assertNull(ResourceDependencyValidator.findRouterError(List.of(link("models/platform/m"))));
        assertNull(ResourceDependencyValidator.findRouterError(null));
        String request = ResourceDependencyValidator.findRouterError(List.of(dependency("files/public/policies/")));
        assertTrue(request.contains("a router declares delegated links only"), request);
    }

    @Test
    void validLinkAndRequests() {
        ResourceDependency link = link("models/platform/m");
        ResourceDependency request = dependency("files/public/policies/");

        assertTrue(ResourceDependencyValidator.isValidLink(link));
        assertFalse(ResourceDependencyValidator.isValidLink(link("files/public/policies/")));
        assertFalse(ResourceDependencyValidator.isValidLink(request));
        assertFalse(ResourceDependencyValidator.isValidLink(null));
        assertEquals(List.of(request), ResourceDependencyValidator.requestsOf(appWith(link, request)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "false", "true", "null", "\"legacy\"", "1", "{\"legacy\":true}", "[true,\"legacy\"]"})
    void testLegacyLinkKeepsTargetAndAccessChecks(String value) {
        ResourceDependency valid = legacyLink(value);
        assertNull(ResourceDependencyValidator.findShapeError(appWith(valid), true));
        assertNull(ResourceDependencyValidator.findRouterError(List.of(valid)));
        assertTrue(ResourceDependencyValidator.isValidLink(valid));
        assertFalse(ProxyUtil.convertToString(valid).contains("\"required\""));

        for (String url : List.of("*", "files/public/policies/", "models/platform/m/child", "models/{current-user}/m",
                "models/public/m", "models/platform/%zz", " models/platform/m", "models/platform/m ",
                "toolsets/platform/search", "applications/public/app", "aliases/platform/")) {
            assertInvalidLegacyLink(legacyLink(value).setTarget(new ResourceDependency.Target().setUrl(url)));
        }
        for (Set<ResourceAccessType> access : List.of(Set.<ResourceAccessType>of(), Set.of(ResourceAccessType.WRITE),
                Set.of(ResourceAccessType.SHARE), Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE))) {
            assertInvalidLegacyLink(legacyLink(value).setAccess(access));
        }
        assertInvalidLegacyLink(legacyLink(value).setAccess(null));
        assertInvalidLegacyLink(legacyLink(value).setKind(null));
        assertInvalidLegacyLink(legacyLink(value).setKind("other"));
        assertInvalidLegacyLink(legacyLink(value).setLinkId(null));
        assertInvalidLegacyLink(legacyLink(value).setLinkId(" "));
        assertInvalidLegacyLink(legacyLink(value).setDelegate(false));
        assertInvalidLegacyLink(legacyLink(value).setTarget(null));

        List<ResourceDependency> duplicate = List.of(valid, legacyLink(value));
        assertTrue(ResourceDependencyValidator.findShapeError(new Application().setResourceDependencies(duplicate), true).contains("duplicate linkId"));
        assertTrue(ResourceDependencyValidator.findRouterError(duplicate).contains("duplicate linkId"));
        assertTrue(ResourceDependencyValidator.isValidLink(valid), "runtime checks the individual link, not list uniqueness");
    }

    private static ResourceDependency legacyLink(String value) {
        String legacy = value.isEmpty() ? "" : ",\"required\":" + value;
        return ProxyUtil.convertToObject("{\"kind\":\"dial.resourceLink\",\"link_id\":\"l1\",\"target\":{\"url\":\"models/platform/m\"},"
                + "\"access\":[\"read\"],\"delegate\":true" + legacy + "}", ResourceDependency.class);
    }

    private static void assertInvalidLegacyLink(ResourceDependency link) {
        assertFalse(ResourceDependencyValidator.isValidLink(link), link::toString);
        assertNotNull(ResourceDependencyValidator.findShapeError(appWith(link), true), link::toString);
        assertNotNull(ResourceDependencyValidator.findRouterError(List.of(link)), link::toString);
    }

    private static ResourceDependency link(String url) {
        return dependency(url).setDelegate(true);
    }

    private static void validateShape(Application application) {
        ResourceDependencyValidator.validateShape(application, false);
    }

    private static String findShapeError(Application application) {
        return ResourceDependencyValidator.findShapeError(application, false);
    }

    private static String validatorShapeMessage(Application application) {
        HttpException error = assertThrows(HttpException.class, () -> validateShape(application));
        assertEquals(HttpStatus.BAD_REQUEST, error.getStatus());
        return error.getMessage();
    }
}
