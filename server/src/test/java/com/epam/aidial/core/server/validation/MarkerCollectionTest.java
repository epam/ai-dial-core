package com.epam.aidial.core.server.validation;

import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MarkerCollectionTest {

    private static final JsonSchema SCHEMA = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012).getSchema("""
            {"type":"object","properties":{
              "broken":{"type":"string","minLength":5,"pattern":"^[0-9]+$"},
              "alsoBroken":{"type":"integer"}}}""");

    @Test
    void collectRecordsOneIssueForLocationThatBreaksSeveralKeywords() {
        MarkerCollection result = MarkerCollection.collect(SCHEMA, Map.of("broken", "ab"));

        assertEquals(List.of("/broken"), result.issues().stream().map(CollectionIssue::pointer).toList());
    }

    @Test
    void collectSortsIssuesByPointer() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("broken", "ab");
        properties.put("alsoBroken", "x");

        MarkerCollection result = MarkerCollection.collect(SCHEMA, properties);

        assertEquals(List.of("/alsoBroken", "/broken"), result.issues().stream().map(CollectionIssue::pointer).toList());
    }
}
