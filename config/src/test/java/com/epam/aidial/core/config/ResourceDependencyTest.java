package com.epam.aidial.core.config;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Parsing and serialization state of a declared resource dependency, and of the
 * {@code resourceDependencies} section on {@link Application}. Target-language validation is
 * write-time validation and is covered by the server-side validator's tests.
 */
public class ResourceDependencyTest {

    // Definition bodies reach the POJO through ProxyUtil's mapper, which accepts enum names
    // case-insensitively — so the design's lowercase input ("read", "write") parses, while
    // serialization emits the enum names ("READ", "WRITE"); the normalization is expected.
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(MapperFeature.ACCEPT_CASE_INSENSITIVE_ENUMS);

    @Test
    void parsesTheSnakeCaseFormWithDefaults() throws Exception {
        String json = """
                {
                    "kind": "dial.resourceLink",
                    "link_id": "lnk_1",
                    "target": {"url": "skills/{current-user}/"},
                    "access": ["read", "write"],
                    "required": true
                }
                """;
        ResourceDependency dependency = MAPPER.readValue(json, ResourceDependency.class);

        assertEquals(ResourceDependency.KIND, dependency.getKind());
        assertEquals("lnk_1", dependency.getLinkId());
        assertEquals("skills/{current-user}/", dependency.getTarget().getUrl());
        assertEquals(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE), dependency.getAccess());
        assertFalse(MAPPER.valueToTree(dependency).has("required"));
    }

    @Test
    void parsesTheCamelCaseForm() throws Exception {
        ResourceDependency dependency = MAPPER.readValue(
                "{\"linkId\": \"lnk_2\", \"target\": {\"url\": \"files/public/policies/\"}}",
                ResourceDependency.class);

        assertEquals("lnk_2", dependency.getLinkId());
        assertEquals("files/public/policies/", dependency.getTarget().getUrl());
    }

    @Test
    void defaultsWhenOptionalFieldsAreAbsent() throws Exception {
        ResourceDependency dependency = MAPPER.readValue(
                "{\"kind\": \"dial.resourceLink\", \"target\": {\"url\": \"skills/{current-user}/\"}}",
                ResourceDependency.class);

        assertNull(dependency.getLinkId());
        assertTrue(dependency.getAccess().isEmpty());
    }

    @Test
    void roundTripsThroughSerialization() throws Exception {
        String json = """
                {
                    "kind": "dial.resourceLink",
                    "linkId": "lnk_1",
                    "target": {"url": "skills/{current-user}/"},
                    "access": ["write"],
                    "required": true
                }
                """;
        ResourceDependency dependency = MAPPER.readValue(json, ResourceDependency.class);

        assertEquals(dependency, MAPPER.readValue(MAPPER.writeValueAsString(dependency), ResourceDependency.class));
    }

    @Test
    void omitsDefaultValuesFromSerialization() throws Exception {
        ResourceDependency dependency = new ResourceDependency()
                .setKind(ResourceDependency.KIND)
                .setTarget(new ResourceDependency.Target().setUrl("skills/{current-user}/"));

        String json = MAPPER.writeValueAsString(dependency);

        assertFalse(json.contains("required"));
        assertFalse(json.contains("access"));
        assertEquals("{\"kind\":\"dial.resourceLink\",\"target\":{\"url\":\"skills/{current-user}/\"}}", json);
    }

    @Test
    void serializesAccessAsEnumNamesWhileAcceptingLowercaseInput() throws Exception {
        ResourceDependency dependency = MAPPER.readValue("""
                {"kind": "dial.resourceLink", "target": {"url": "files/public/f/"}, "access": ["read", "write"]}
                """, ResourceDependency.class);

        String json = MAPPER.writeValueAsString(dependency);

        assertTrue(json.contains("\"READ\""));
        assertTrue(json.contains("\"WRITE\""));
    }

    @Test
    void applicationSectionParsesBothForms() throws Exception {
        String snake = """
                {"name": "app", "resource_dependencies": [{"link_id": "lnk_1", "target": {"url": "files/public/folder/"}}]}
                """;
        String camel = """
                {"name": "app", "resourceDependencies": [{"linkId": "lnk_1", "target": {"url": "files/public/folder/"}}]}
                """;

        assertEquals(MAPPER.readValue(snake, Application.class).getResourceDependencies(),
                MAPPER.readValue(camel, Application.class).getResourceDependencies());
    }

    @Test
    void absentSectionYieldsEmptyListAndIsOmittedFromSerialization() throws Exception {
        Application withoutSection = MAPPER.readValue("{\"name\": \"app\"}", Application.class);

        assertTrue(withoutSection.getResourceDependencies().isEmpty());
        assertFalse(MAPPER.writeValueAsString(withoutSection).contains("resource_dependencies"));
    }

    @Test
    void deploymentDependenciesFieldIsUntouched() throws Exception {
        String json = "{\"name\": \"app\", \"dependencies\": [\"app1\", \"app2\"]}";
        Application app = MAPPER.readValue(json, Application.class);

        assertEquals(List.of("app1", "app2"), app.getDependencies());
        assertTrue(app.getResourceDependencies().isEmpty());
        assertFalse(MAPPER.writeValueAsString(app).contains("resource_dependencies"));
    }

    @Test
    void copyConstructorCarriesTheSection() {
        Application source = new Application()
                .setResourceDependencies(List.of(new ResourceDependency()
                        .setKind(ResourceDependency.KIND)
                        .setLinkId("lnk_1")
                        .setTarget(new ResourceDependency.Target().setUrl("skills/{current-user}/"))
                        .setAccess(Set.of(ResourceAccessType.WRITE))));

        Application copy = new Application(source);

        assertEquals(source.getResourceDependencies(), copy.getResourceDependencies());
    }

    private static Stream<Arguments> legacyPropertyCases() {
        return Stream.of("*", "files/{current-user}/reports/").flatMap(url ->
                Stream.of("", "false", "true", "null", "\"legacy\"", "1", "{\"legacy\":true}", "[true,\"legacy\"]")
                        .flatMap(value -> Stream.of(true, false).map(snake -> Arguments.of(url, value, snake))));
    }

    @ParameterizedTest
    @MethodSource("legacyPropertyCases")
    void testLegacyPropertyDiscardParity(String url, String value, boolean snake) throws Exception {
        String section = snake ? "resource_dependencies" : "resourceDependencies";
        String linkId = snake ? "link_id" : "linkId";
        String entry = "{\"kind\":\"dial.resourceLink\",\"" + linkId + "\":\"lnk_1\",\"target\":{\"url\":\"" + url
                + "\"},\"access\":[\"read\",\"write\"]";
        String legacy = value.isEmpty() ? "" : ",\"required\":" + value;
        Application baseline = MAPPER.readValue("{\"name\":\"app\",\"" + section + "\":[" + entry + "}]}", Application.class);
        Application application = MAPPER.readValue("{\"name\":\"app\",\"" + section + "\":[" + entry + legacy + "}]}", Application.class);
        ResourceDependency dependency = application.getResourceDependencies().getFirst();

        assertEquals(baseline.getResourceDependencies(), application.getResourceDependencies());
        assertEquals("app", application.getName());
        assertEquals(ResourceDependency.KIND, dependency.getKind());
        assertEquals("lnk_1", dependency.getLinkId());
        assertEquals(url, dependency.getTarget().getUrl());
        assertEquals(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE), dependency.getAccess());
        assertFalse(dependency.isDelegate());
        JsonNode serialized = MAPPER.valueToTree(application);
        assertEquals(MAPPER.valueToTree(baseline), serialized);
        assertFalse(serialized.get("resource_dependencies").get(0).has("required"));
        assertEquals(application.getResourceDependencies(), MAPPER.readValue(MAPPER.writeValueAsString(application), Application.class)
                .getResourceDependencies());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "false", "true", "null", "\"legacy\"", "1", "{\"legacy\":true}", "[true,\"legacy\"]"})
    void testLegacyPropertyDiscardsEveryJsonValueType(String value) throws Exception {
        String legacy = value.isEmpty() ? "" : ",\"required\":" + value;
        String entry = "{\"kind\":\"dial.resourceLink\",\"link_id\":\"link\",\"target\":{\"url\":\"models/platform/m\"},"
                + "\"access\":[\"read\"],\"delegate\":true" + legacy + "}";
        ResourceDependency dependency = MAPPER.readValue(entry, ResourceDependency.class);

        assertTrue(dependency.isDelegate());
        assertEquals(ResourceAccessType.READ_ONLY, dependency.getAccess());
        assertEquals("models/platform/m", dependency.getTarget().getUrl());
        assertFalse(MAPPER.valueToTree(dependency).has("required"));
        for (String invalid : List.of("{\"access\":[\"invalid\"]" + legacy + "}", "{\"delegate\":{}" + legacy + "}",
                "{\"target\":[]" + legacy + "}", "{\"unexpected\":true" + legacy + "}")) {
            assertThrows(JsonProcessingException.class, () -> MAPPER.readValue(invalid, ResourceDependency.class), invalid);
        }
    }

    @Test
    void testLegacyPropertyDoesNotAcceptMalformedJson() {
        for (String invalid : List.of("{\"required\":}", "{\"required\":{\"legacy\":true}", "{\"required\":[true,]}")) {
            assertThrows(JsonProcessingException.class, () -> MAPPER.readValue(invalid, ResourceDependency.class), invalid);
        }
    }
}
