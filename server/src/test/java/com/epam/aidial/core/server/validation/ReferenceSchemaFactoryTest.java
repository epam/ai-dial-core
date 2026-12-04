package com.epam.aidial.core.server.validation;

import com.networknt.schema.InputFormat;
import com.networknt.schema.JsonMetaSchema;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaException;
import com.networknt.schema.JsonSchemaFactory;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ReferenceSchemaFactoryTest {

    private static final JsonSchemaFactory FACTORY = ReferenceSchemaFactory.of(JsonMetaSchema.getV7());

    @Test
    void testRefInsideTheDocumentIsEvaluatedAlsoWhenTheSchemaHasAnAbsoluteId() {
        JsonSchema schema = FACTORY.getSchema("""
                {"$id":"https://dial.example/schemas/a","type":"object","properties":{"a":{"$ref":"#/definitions/text"}},
                 "definitions":{"text":{"type":"string"}}}""");

        assertEquals(1, schema.validate("{\"a\":1}", InputFormat.JSON).size());
        assertEquals(0, schema.validate("{\"a\":\"x\"}", InputFormat.JSON).size());
    }

    @Test
    void testFileRefToAnExistingDocumentIsRefused(@TempDir Path dir) throws Exception {
        Path target = dir.resolve("ref.json");
        Files.writeString(target, "{\"type\":\"string\"}");
        String schema = "{\"type\":\"object\",\"properties\":{\"a\":{\"$ref\":\"" + target.toUri() + "\"}}}";

        assertThrows(JsonSchemaException.class, () -> FACTORY.getSchema(schema).validate("{\"a\":1}", InputFormat.JSON));
    }

    @Test
    void testHttpRefToReachableDocumentIsRefusedWithoutRequest() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            byte[] body = "{\"type\":\"string\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            String schema = "{\"type\":\"object\",\"properties\":{\"a\":{\"$ref\":\"http://127.0.0.1:" + server.getAddress().getPort() + "/ref.json\"}}}";

            assertThrows(JsonSchemaException.class, () -> FACTORY.getSchema(schema).validate("{\"a\":1}", InputFormat.JSON));
            assertEquals(0, requests.get());
        } finally {
            server.stop(0);
        }
    }

}
