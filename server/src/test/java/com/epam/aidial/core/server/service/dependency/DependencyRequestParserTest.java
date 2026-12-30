package com.epam.aidial.core.server.service.dependency;

import com.epam.aidial.core.server.security.EncryptionService;
import com.epam.aidial.core.server.service.dependency.DependencyRequestParser.DependencyRequest;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class DependencyRequestParserTest {

    private static final String MARKER = "SUBMITTED-VALUE-MARKER";
    private static final EncryptionService ENCRYPTION = mock(EncryptionService.class);
    private static final String PLATFORM_ROOT = "{\"url\":\"applications/platform/a\"}";

    private static String request(String resourcesJson) {
        return "{\"resources\":" + resourcesJson + "}";
    }

    private static HttpException assertRejected(String body) {
        HttpException error = assertThrows(HttpException.class, () -> DependencyRequestParser.parse(body, ENCRYPTION), body);
        assertEquals(HttpStatus.BAD_REQUEST, error.getStatus(), body);
        assertFalse(error.getMessage().contains(MARKER), "the message echoes a submitted value: " + error.getMessage());
        return error;
    }

    @Test
    public void testRootOnlyRequestIsAccepted() {
        DependencyRequest result = DependencyRequestParser.parse(request("[" + PLATFORM_ROOT + "]"), ENCRYPTION);

        assertEquals(1, result.roots().size());
        assertEquals(ResourceTypes.APPLICATION, result.roots().get(0).getType());
        assertEquals("platform/", result.roots().get(0).getBucketLocation());
        assertEquals("a", result.roots().get(0).getName());
    }

    @Test
    public void testPublicRootWithVersionAndFolderIsAccepted() {
        DependencyRequest result = DependencyRequestParser.parse(request(
                "[{\"url\":\"applications/public/folder/name__1.0.0\"}]"), ENCRYPTION);

        assertEquals("public/", result.roots().get(0).getBucketLocation());
        assertEquals("name__1.0.0", result.roots().get(0).getName());
    }

    @Test
    public void testRootsKeepTheirOrderAndDuplicates() {
        DependencyRequest result = DependencyRequestParser.parse(request("["
                + PLATFORM_ROOT + ",{\"url\":\"applications/platform/b\"}," + PLATFORM_ROOT + "]"), ENCRYPTION);

        assertEquals(List.of("a", "b", "a"), result.roots().stream().map(root -> root.getName()).toList());
    }

    @Test
    public void testRootInUserBucketIsParsedAndItsLocationIsLeftToThePolicy() {
        when(ENCRYPTION.decrypt("bucketToken")).thenReturn("Users/someone/");

        DependencyRequest result = DependencyRequestParser.parse(request("[{\"url\":\"applications/bucketToken/own\"}]"), ENCRYPTION);

        assertEquals("Users/someone/", result.roots().get(0).getBucketLocation());
        assertEquals("own", result.roots().get(0).getName());
    }

    @Test
    public void testRequestOfTheMostRootsIsAcceptedAndOneMoreIsRejected() {
        int most = DependencyRequestParser.MAX_ROOTS;

        assertEquals(most, DependencyRequestParser.parse(request(rootsOf(most)), ENCRYPTION).roots().size());

        HttpException error = assertRejected(request(rootsOf(most + 1)));
        assertEquals("resources must hold at most " + most + " items", error.getMessage(), "the text names no type, as the roots are of four");
    }


    private static String rootsOf(int count) {
        return "[" + String.join(",", IntStream.range(0, count)
                .mapToObj(i -> "{\"url\":\"applications/platform/app" + i + "\"}").toList()) + "]";
    }

    @Test
    public void testMissingOrEmptyResourcesAreRejected() {
        assertRejected("{}");
        assertRejected("{\"resources\":null}");
        assertEquals("resources must hold at least one item", assertRejected(request("[]")).getMessage());
        assertRejected("null");
    }

    @Test
    public void testBodyThatIsNotJsonIsRejectedWithoutEchoingIt() {
        assertRejected("");
        assertRejected("   ");
        assertRejected("this is not json " + MARKER);
        assertRejected("{\"resources\":[" + MARKER);
    }

    @Test
    public void testUnknownFieldsAreRejectedAtEveryLevelWithoutEchoingThem() {
        assertRejected("{\"resources\":[" + PLATFORM_ROOT + "],\"" + MARKER + "\":1}");
        assertRejected("{\"resources\":[{\"url\":\"applications/platform/a\",\"" + MARKER + "\":1}]}");
        assertRejected(request("[{\"type\":\"application\",\"url\":\"applications/platform/a\"}]"));
    }

    @Test
    public void testContentAfterTheJsonIsRejectedWithoutEchoingIt() {
        assertRejected(request("[" + PLATFORM_ROOT + "]") + " " + MARKER);
    }


    @Test
    public void testItemOfTypeThatCannotBeRootIsRejectedWithItsIndexAndTheSixTypes() {
        HttpException error = assertRejected(request("[" + PLATFORM_ROOT + ",{\"url\":\"prompts/public/p\"}]"));

        assertEquals("resources[1] must be an Application, a Model, an Interceptor, a Router, an Alias or a ToolSet", error.getMessage());
    }

    @Test
    public void testModelInterceptorAndToolSetAreAcceptedAsRoots() {
        DependencyRequest result = DependencyRequestParser.parse(request("[{\"url\":\"models/platform/m\"},{\"url\":\"interceptors/platform/i\"},"
                + "{\"url\":\"toolsets/public/team/t\"}]"), ENCRYPTION);

        assertEquals(List.of(ResourceTypes.MODEL, ResourceTypes.INTERCEPTOR, ResourceTypes.TOOL_SET),
                result.roots().stream().map(root -> root.getType()).toList());
        assertEquals(List.of("m", "i", "t"), result.roots().stream().map(root -> root.getName()).toList());
    }

    @Test
    public void testRouterParsesAsRoot() {
        DependencyRequest result = DependencyRequestParser.parse(request("[{\"url\":\"routers/platform/r\"}]"), ENCRYPTION);

        assertEquals(List.of(ResourceTypes.ROUTER), result.roots().stream().map(root -> root.getType()).toList());
        assertEquals("r", result.roots().get(0).getName());
    }

    @Test
    public void testAliasOfBothHomesParsesAsRoot() {
        DependencyRequest result = DependencyRequestParser.parse(request("[{\"url\":\"aliases/platform/fast\"},{\"url\":\"aliases/public/b\"}]"), ENCRYPTION);

        assertEquals(List.of(ResourceTypes.ALIAS, ResourceTypes.ALIAS), result.roots().stream().map(root -> root.getType()).toList());
        assertEquals(List.of("fast", "b"), result.roots().stream().map(root -> root.getName()).toList());
    }

    @Test
    public void testModelInUserBucketIsParsedAndItsLocationIsLeftToThePolicy() {
        when(ENCRYPTION.decrypt("bucketToken")).thenReturn("Users/someone/");

        DependencyRequest result = DependencyRequestParser.parse(request("[{\"url\":\"models/bucketToken/m\"}]"), ENCRYPTION);

        assertEquals(ResourceTypes.MODEL, result.roots().get(0).getType());
        assertEquals("Users/someone/", result.roots().get(0).getBucketLocation());
    }

    static Stream<String> badRoots() {
        return Stream.of(
                "{}",
                "null",
                "{\"url\":null}",
                "{\"url\":\"prompts/public/p\"}",
                "{\"url\":\"files/public/f.txt\"}",
                "{\"url\":\"skills/public/s\"}",
                "{\"url\":\"schemas/platform/s\"}",
                "{\"url\":\"applications/" + MARKER + "/a\"}",
                "{\"url\":\"" + MARKER + "\"}",
                "{\"url\":\"applications/platform\"}",
                "{\"url\":\"/applications/platform/a\"}",
                "{\"url\":\"applications/public/folder/\"}",
                "{\"url\":\"aliases/public/team/\"}",
                "{\"url\":\"applications/platform/a b\"}");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("badRoots")
    public void testBadRootIsRejectedAndNothingSubmittedIsEchoed(String root) {
        assertRejected(request("[" + root + "]"));
    }
}
