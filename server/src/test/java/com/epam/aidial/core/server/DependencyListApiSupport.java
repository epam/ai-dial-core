package com.epam.aidial.core.server;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.AppenderBase;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * What the API tests of {@code POST /v1/ops/resource/list-dependencies} share: the path, the body of a request, a blob stored as it is, and a capture
 * of the log of the process.
 */
final class DependencyListApiSupport {

    static final String PATH = "/v1/ops/resource/list-dependencies";

    private DependencyListApiSupport() {
    }

    static String rootsRequest(String... urls) {
        StringBuilder request = new StringBuilder("{\"resources\":[");
        for (int i = 0; i < urls.length; i++) {
            request.append(i == 0 ? "" : ",").append("{\"url\":\"").append(urls[i]).append("\"}");
        }
        return request.append("]}").toString();
    }

    /** The body of a Router whose {@code resource_dependencies} are delegated links to these URLs, as the configuration allows them. */
    static String routerBody(String... linkUrls) {
        List<String> links = new ArrayList<>();
        for (int i = 0; i < linkUrls.length; i++) {
            links.add("{\"kind\":\"dial.resourceLink\",\"link_id\":\"l" + i + "\",\"target\":{\"url\":\"" + linkUrls[i]
                    + "\"},\"access\":[\"read\"],\"delegate\":true}");
        }
        return "{\"baseUrl\":\"http://router.invalid\",\"resource_dependencies\":[" + String.join(",", links) + "]}";
    }

    /** Stores a JSON blob as it is at a path of the blob storage, without going through the API. */
    static void storeJson(AiDial dial, String blobPath, String json) {
        dial.getStorage().store(blobPath, "application/json", null, Map.of(), json.getBytes(StandardCharsets.UTF_8));
    }

    /** Each edge of an answer as {@code from->to [pointers]}, in the order of the answer. */
    static List<String> edgeLines(JsonNode graph) {
        List<String> lines = new ArrayList<>();
        for (JsonNode edge : graph.get("edges")) {
            List<String> pointers = new ArrayList<>();
            edge.get("pointers").forEach(pointer -> pointers.add(pointer.asText()));
            lines.add(edge.get("from").asInt() + "->" + edge.get("to").asInt() + " " + pointers);
        }
        return lines;
    }

    static List<String> fieldsOf(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    /**
     * What the roots reach, as a reader sees it: a node with a URL reads as the URL, and one without reads as {@code type:name:origin}. Every node
     * holds the same five fields, whoever the caller is.
     */
    static List<String> describeDependencies(JsonNode graph) {
        Set<Integer> roots = new HashSet<>();
        graph.get("roots").forEach(id -> roots.add(id.asInt()));
        List<String> items = new ArrayList<>();
        for (JsonNode node : graph.get("nodes")) {
            assertEquals(List.of("id", "type", "url", "name", "origin"), fieldsOf(node), "every node holds the same fields");
            if (!roots.contains(node.get("id").asInt())) {
                items.add(node.get("url").isNull() ? node.get("type").asText() + ":" + node.get("name").asText() + ":" + node.get("origin").asText()
                        : node.get("url").asText());
            }
        }
        return items;
    }

    /**
     * The log events of the whole process while it is open, because the server runs in the JVM of the test; the lines read as
     * {@code LEVEL message}.
     */
    static final class Logs extends AppenderBase<ILoggingEvent> implements AutoCloseable {

        private final ConcurrentLinkedQueue<String> lines = new ConcurrentLinkedQueue<>();
        private final Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);

        Logs() {
            setContext(root.getLoggerContext());
            start();
            root.addAppender(this);
        }

        @Override
        protected void append(ILoggingEvent event) {
            StringBuilder line = new StringBuilder(event.getLevel().toString()).append(' ').append(event.getFormattedMessage());
            if (event.getThrowableProxy() != null) {
                line.append(' ').append(ThrowableProxyUtil.asString(event.getThrowableProxy()));
            }
            lines.add(line.toString());
        }

        List<String> lines(Level level, String messagePrefix) {
            return lines.stream().filter(line -> line.startsWith(level + " " + messagePrefix)).toList();
        }

        String text() {
            return String.join("\n", lines);
        }

        @Override
        public void close() {
            root.detachAppender(this);
            stop();
        }
    }
}
