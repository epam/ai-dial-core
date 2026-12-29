package com.epam.aidial.core.server.encryption;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.Upstream;
import com.epam.aidial.core.server.encryption.EncryptedContentAffinityUtil.WebSearchResolution;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.SneakyThrows;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class EncryptedContentAffinityUtilTest {

    private static final Model MODEL = model("deploy-x", "upstream-a", "upstream-b", "upstream-c");

    private static Model model(String name, String... upstreamIds) {
        Model model = new Model();
        model.setName(name);
        model.setUpstreams(Arrays.stream(upstreamIds).map(id -> {
            Upstream upstream = new Upstream();
            upstream.setId(id);
            return upstream;
        }).toList());
        return model;
    }

    @Test
    void hasConfiguredUpstreamsRequiresAtLeastOneUpstream() {
        Model model = new Model();
        model.setUpstreams(List.of());
        assertFalse(EncryptedContentAffinityUtil.hasConfiguredUpstreams(model));

        model.setUpstreams(List.of(new Upstream()));
        assertTrue(EncryptedContentAffinityUtil.hasConfiguredUpstreams(model));
    }

    @Test
    void wrapAndUnwrapRoundTrip() {
        ObjectNode item = ProxyUtil.MAPPER.createObjectNode();
        item.put("type", "reasoning");
        item.put("id", "rs_original");
        item.put("encrypted_content", "cipher-text");

        EncryptedContentAffinityUtil.wrapOutputItem(item, "upstream-a", "deploy-x");
        assertTrue(item.path("id").asText().startsWith("dialenc_"));
        assertTrue(item.path("encrypted_content").asText().startsWith("dialenc:"));

        ArrayNode input = ProxyUtil.MAPPER.createArrayNode();
        input.add(item);

        String resolved = EncryptedContentAffinityUtil.resolveAndUnwrap(input, MODEL);
        assertEquals("upstream-a", resolved);
        assertEquals("rs_original", item.path("id").asText());
        assertEquals("cipher-text", item.path("encrypted_content").asText());
    }

    @Test
    void wrapIsNoOpForNonReasoningItems() {
        ObjectNode item = ProxyUtil.MAPPER.createObjectNode();
        item.put("type", "message");
        item.put("id", "msg_1");

        EncryptedContentAffinityUtil.wrapOutputItem(item, "upstream-a", "deploy-x");

        assertEquals("msg_1", item.path("id").asText());
    }

    @Test
    void wrapsReasoningItemIdWithoutEncryptedContent() {
        ObjectNode item = ProxyUtil.MAPPER.createObjectNode();
        item.put("type", "reasoning");
        item.put("id", "rs_original");

        EncryptedContentAffinityUtil.wrapOutputItem(item, "upstream-a", "deploy-x");
        assertTrue(item.path("id").asText().startsWith("dialenc_"));
        assertFalse(item.has("encrypted_content"));

        ArrayNode input = ProxyUtil.MAPPER.createArrayNode();
        input.add(item);

        assertEquals("upstream-a", EncryptedContentAffinityUtil.resolveAndUnwrap(input, MODEL));
    }

    @Test
    void unwrapIsIdempotentOnAlreadyUnwrappedInput() {
        ObjectNode item = ProxyUtil.MAPPER.createObjectNode();
        item.put("type", "reasoning");
        item.put("id", "rs_original");
        item.put("encrypted_content", "cipher-text");

        ArrayNode input = ProxyUtil.MAPPER.createArrayNode();
        input.add(item);

        assertNull(EncryptedContentAffinityUtil.resolveAndUnwrap(input, MODEL));
        assertEquals("rs_original", item.path("id").asText());
        assertEquals("cipher-text", item.path("encrypted_content").asText());
    }

    @Test
    void malformedWrapperTreatedAsPassThrough() {
        ObjectNode item = ProxyUtil.MAPPER.createObjectNode();
        item.put("type", "reasoning");
        item.put("id", "dialenc_not-valid-base64!!");
        item.put("encrypted_content", "dialenc:not-valid-base64!!;cipher-text");

        ArrayNode input = ProxyUtil.MAPPER.createArrayNode();
        input.add(item);

        assertNull(EncryptedContentAffinityUtil.resolveAndUnwrap(input, MODEL));
        assertEquals("dialenc_not-valid-base64!!", item.path("id").asText());
        assertEquals("dialenc:not-valid-base64!!;cipher-text", item.path("encrypted_content").asText());
    }

    @Test
    void reasoningItemFromAnotherUpstreamIsDropped() {
        ObjectNode itemA = ProxyUtil.MAPPER.createObjectNode();
        itemA.put("type", "reasoning");
        itemA.put("id", "rs_a");
        itemA.put("encrypted_content", "cipher-a");
        EncryptedContentAffinityUtil.wrapOutputItem(itemA, "upstream-a", "deploy-x");

        ObjectNode itemB = ProxyUtil.MAPPER.createObjectNode();
        itemB.put("type", "reasoning");
        itemB.put("id", "rs_b");
        itemB.put("encrypted_content", "cipher-b");
        EncryptedContentAffinityUtil.wrapOutputItem(itemB, "upstream-b", "deploy-x");

        ObjectNode message = ProxyUtil.MAPPER.createObjectNode();
        message.put("role", "user");
        message.put("content", "Continue");

        ArrayNode input = ProxyUtil.MAPPER.createArrayNode();
        input.add(itemA);
        input.add(itemB);
        input.add(message);

        String resolved = EncryptedContentAffinityUtil.resolveAndUnwrap(input, MODEL);
        assertEquals("upstream-a", resolved);
        assertEquals(2, input.size());
        assertEquals("rs_a", input.get(0).path("id").asText());
        assertEquals("cipher-a", input.get(0).path("encrypted_content").asText());
        assertEquals("Continue", input.get(1).path("content").asText());
    }

    @Test
    void deploymentMismatchDoesNotThrow() {
        ObjectNode item = ProxyUtil.MAPPER.createObjectNode();
        item.put("type", "reasoning");
        item.put("id", "rs_original");
        item.put("encrypted_content", "cipher-text");
        EncryptedContentAffinityUtil.wrapOutputItem(item, "upstream-a", "deploy-a");

        ArrayNode input = ProxyUtil.MAPPER.createArrayNode();
        input.add(item);

        // a deployment name that differs from the model name only logs a warning
        String resolved = EncryptedContentAffinityUtil.resolveAndUnwrap(input, MODEL);
        assertEquals("upstream-a", resolved);
        assertEquals("rs_original", item.path("id").asText());
        assertEquals("cipher-text", item.path("encrypted_content").asText());
    }

    @Test
    void wrapSseItemIdWrapsItemIdField() {
        ObjectNode event = ProxyUtil.MAPPER.createObjectNode();
        event.put("type", "response.reasoning_summary_part.added");
        event.put("item_id", "rs_original");
        event.put("output_index", 0);

        EncryptedContentAffinityUtil.wrapSseItemId(event, "upstream-a", "deploy-x");
        assertTrue(event.path("item_id").asText().startsWith("dialenc_"));

        // verify that the wrapped item_id round-trips through resolveAndUnwrap by checking it
        // decodes as a valid wrapped id wrapping "rs_original"
        ObjectNode syntheticItem = ProxyUtil.MAPPER.createObjectNode();
        syntheticItem.put("type", "reasoning");
        syntheticItem.put("id", event.path("item_id").asText());
        ArrayNode input = ProxyUtil.MAPPER.createArrayNode();
        input.add(syntheticItem);

        assertEquals("upstream-a", EncryptedContentAffinityUtil.resolveAndUnwrap(input, MODEL));
        assertEquals("rs_original", syntheticItem.path("id").asText());
    }

    @Test
    void wrapSseItemIdIsNoOpWhenItemIdAbsent() {
        ObjectNode event = ProxyUtil.MAPPER.createObjectNode();
        event.put("type", "response.reasoning_summary_part.added");

        EncryptedContentAffinityUtil.wrapSseItemId(event, "upstream-a", "deploy-x");

        assertFalse(event.has("item_id"));
    }

    @Test
    void reasoningItemFromUnconfiguredUpstreamIsDropped() {
        ObjectNode removed = wrapped("rs_old", "cipher-old", "upstream-old");
        ObjectNode kept = wrapped("rs_a", "cipher-a", "upstream-a");
        ArrayNode input = array(removed, kept, user());

        String resolved = EncryptedContentAffinityUtil.resolveAndUnwrap(input, MODEL);

        assertEquals("upstream-a", resolved);
        assertEquals(2, input.size());
        assertEquals("rs_a", input.get(0).path("id").asText());
        assertEquals("Continue", input.get(1).path("content").asText());
    }

    @Test
    void onlyUnconfiguredUpstreamItemsLeaveNoRouting() {
        ArrayNode input = array(wrapped("rs_old", "cipher-old", "upstream-old"), user());

        assertNull(EncryptedContentAffinityUtil.resolveAndUnwrap(input, MODEL));
        assertEquals(1, input.size());
        assertEquals("Continue", input.get(0).path("content").asText());
    }

    @Test
    void selfInconsistentItemIsDroppedAndDoesNotPickTheWinner() {
        ObjectNode inconsistent = ProxyUtil.MAPPER.createObjectNode();
        inconsistent.put("type", "reasoning");
        inconsistent.put("id", "rs_x");
        inconsistent.put("encrypted_content", "cipher-x");
        EncryptedContentAffinityUtil.wrapOutputItem(inconsistent, "upstream-a", "deploy-x");
        ObjectNode other = wrapped("rs_y", "cipher-y", "upstream-b");
        inconsistent.put("encrypted_content", other.path("encrypted_content").asText());

        ObjectNode kept = wrapped("rs_b", "cipher-b", "upstream-b");
        ArrayNode input = array(inconsistent, kept);

        String resolved = EncryptedContentAffinityUtil.resolveAndUnwrap(input, MODEL);

        assertEquals("upstream-b", resolved);
        assertEquals(1, input.size());
        assertEquals("rs_b", input.get(0).path("id").asText());
    }

    @Test
    void unstampedReasoningItemBeforeStampedOneIsKept() {
        ObjectNode plain = ProxyUtil.MAPPER.createObjectNode();
        plain.put("type", "reasoning");
        plain.put("id", "rs_plain");
        plain.put("encrypted_content", "cipher-plain");
        ArrayNode input = array(plain, wrapped("rs_a", "cipher-a", "upstream-a"));

        String resolved = EncryptedContentAffinityUtil.resolveAndUnwrap(input, MODEL);

        assertEquals("upstream-a", resolved);
        assertEquals(2, input.size());
        assertEquals("rs_plain", input.get(0).path("id").asText());
        assertEquals("rs_a", input.get(1).path("id").asText());
    }

    @Test
    void withThreeUpstreamsOnlyTheFirstOneIsKept() {
        ArrayNode input = array(
                wrapped("rs_b1", "cipher-b1", "upstream-b"),
                wrapped("rs_a", "cipher-a", "upstream-a"),
                wrapped("rs_b2", "cipher-b2", "upstream-b"),
                wrapped("rs_c", "cipher-c", "upstream-c"),
                user());

        String resolved = EncryptedContentAffinityUtil.resolveAndUnwrap(input, MODEL);

        assertEquals("upstream-b", resolved);
        assertEquals(3, input.size());
        assertEquals("rs_b1", input.get(0).path("id").asText());
        assertEquals("rs_b2", input.get(1).path("id").asText());
        assertEquals("Continue", input.get(2).path("content").asText());
    }

    @Test
    void compactionItemContentIsWrappedAndRestoredButItsIdIsNot() {
        ObjectNode item = compaction("cmp_1", "cipher-cmp");

        EncryptedContentAffinityUtil.wrapOutputItem(item, "upstream-b", "deploy-x");
        assertEquals("cmp_1", item.path("id").asText());
        assertTrue(item.path("encrypted_content").asText().startsWith("dialenc:"));

        ArrayNode input = array(item, user());
        assertEquals("upstream-b", EncryptedContentAffinityUtil.resolveAndUnwrap(input, MODEL));
        assertEquals(2, input.size());
        assertEquals("cmp_1", item.path("id").asText());
        assertEquals("cipher-cmp", item.path("encrypted_content").asText());
    }

    @Test
    void agentMessageContentPartsAreWrappedAndRestored() {
        ObjectNode item = agentMessage("am_1", "cipher-1", "cipher-2");

        EncryptedContentAffinityUtil.wrapOutputItem(item, "upstream-c", "deploy-x");
        assertEquals("am_1", item.path("id").asText());
        assertEquals("hello", item.path("content").get(0).path("text").asText());
        assertTrue(item.path("content").get(1).path("encrypted_content").asText().startsWith("dialenc:"));
        assertTrue(item.path("content").get(2).path("encrypted_content").asText().startsWith("dialenc:"));

        ArrayNode input = array(item);
        assertEquals("upstream-c", EncryptedContentAffinityUtil.resolveAndUnwrap(input, MODEL));
        assertEquals(1, input.size());
        assertEquals("cipher-1", item.path("content").get(1).path("encrypted_content").asText());
        assertEquals("cipher-2", item.path("content").get(2).path("encrypted_content").asText());
    }

    @Test
    void wrapEncryptedContentWrapsStreamedPartAndIgnoresMissingNode() {
        ObjectNode part = ProxyUtil.MAPPER.createObjectNode();
        part.put("type", "encrypted_content");
        part.put("encrypted_content", "cipher-part");

        EncryptedContentAffinityUtil.wrapEncryptedContent(part, "upstream-a", "deploy-x");
        assertTrue(part.path("encrypted_content").asText().startsWith("dialenc:"));

        EncryptedContentAffinityUtil.wrapEncryptedContent(null, "upstream-a", "deploy-x");
        EncryptedContentAffinityUtil.wrapEncryptedContent(ProxyUtil.MAPPER.missingNode(), "upstream-a", "deploy-x");
    }

    @Test
    void nonReasoningItemFromAnotherUpstreamIsDroppedAndCanPickTheWinner() {
        ObjectNode compactionB = compaction("cmp_b", "cipher-b");
        EncryptedContentAffinityUtil.wrapOutputItem(compactionB, "upstream-b", "deploy-x");
        ObjectNode agentMessageA = agentMessage("am_a", "cipher-a");
        EncryptedContentAffinityUtil.wrapOutputItem(agentMessageA, "upstream-a", "deploy-x");
        ArrayNode input = array(compactionB, agentMessageA, wrapped("rs_b", "cipher-rs-b", "upstream-b"), user());

        String resolved = EncryptedContentAffinityUtil.resolveAndUnwrap(input, MODEL);

        assertEquals("upstream-b", resolved);
        assertEquals(3, input.size());
        assertEquals("cipher-b", input.get(0).path("encrypted_content").asText());
        assertEquals("rs_b", input.get(1).path("id").asText());
        assertEquals("Continue", input.get(2).path("content").asText());
    }

    @Test
    void itemWithPartsStampedByTwoUpstreamsIsDropped() {
        ObjectNode partsA = agentMessage("am_a", "cipher-a");
        EncryptedContentAffinityUtil.wrapOutputItem(partsA, "upstream-a", "deploy-x");
        ObjectNode partsB = agentMessage("am_b", "cipher-b");
        EncryptedContentAffinityUtil.wrapOutputItem(partsB, "upstream-b", "deploy-x");
        ObjectNode mixed = agentMessage("am_mixed");
        ArrayNode content = (ArrayNode) mixed.path("content");
        content.add(partsA.path("content").get(1));
        content.add(partsB.path("content").get(1));
        ArrayNode input = array(mixed, wrapped("rs_b", "cipher-rs-b", "upstream-b"));

        String resolved = EncryptedContentAffinityUtil.resolveAndUnwrap(input, MODEL);

        assertEquals("upstream-b", resolved);
        assertEquals(1, input.size());
        assertEquals("rs_b", input.get(0).path("id").asText());
    }

    @Test
    void logprobsAreNotWalked() {
        ObjectNode item = agentMessage("am_1", "cipher-1");
        ObjectNode logprob = ((ObjectNode) item.path("content").get(0)).putArray("logprobs").addObject();
        logprob.put("encrypted_content", "not-a-cipher");

        EncryptedContentAffinityUtil.wrapOutputItem(item, "upstream-a", "deploy-x");

        assertEquals("not-a-cipher", logprob.path("encrypted_content").asText());
        assertTrue(item.path("content").get(1).path("encrypted_content").asText().startsWith("dialenc:"));
    }

    @Test
    void functionCallArgumentsAreWrappedAndRestored() {
        ObjectNode call = functionCall("call_1", "{\"message\":\"CIPHER\",\"task_name\":\"child\"}");

        EncryptedContentAffinityUtil.wrapOutputItem(call, "upstream-b", "deploy-x", spawnAgentParameters());
        String stamped = call.path("arguments").asText();
        assertTrue(stamped.startsWith("{\"message\":\"dialenc:"), stamped);
        assertTrue(stamped.endsWith(";CIPHER\",\"task_name\":\"child\"}"), stamped);

        ArrayNode input = array(call, user());
        assertEquals("upstream-b", EncryptedContentAffinityUtil.resolveAndUnwrap(input, MODEL));
        assertEquals("{\"message\":\"CIPHER\",\"task_name\":\"child\"}", call.path("arguments").asText());
    }

    @Test
    void functionCallOfAnUnmarkedToolIsNotWrapped() {
        ObjectNode call = functionCall("call_1", "{\"message\":\"CIPHER\"}");
        call.put("name", "other_tool");

        EncryptedContentAffinityUtil.wrapOutputItem(call, "upstream-b", "deploy-x", spawnAgentParameters());

        assertEquals("{\"message\":\"CIPHER\"}", call.path("arguments").asText());
    }

    @Test
    void stampInArgumentsIsRestoredWithoutToolsAndMalformedOneIsLeft() {
        ObjectNode call = functionCall("call_1", "{\"message\":\"CIPHER\"}");
        EncryptedContentAffinityUtil.wrapOutputItem(call, "upstream-a", "deploy-x", spawnAgentParameters());
        call.put("name", "renamed");
        ObjectNode malformed = functionCall("call_2", "{\"message\":\"dialenc:not-valid!!;CIPHER\"}");

        ArrayNode input = array(call, malformed);
        assertEquals("upstream-a", EncryptedContentAffinityUtil.resolveAndUnwrap(input, MODEL));
        assertEquals("{\"message\":\"CIPHER\"}", call.path("arguments").asText());
        assertEquals("{\"message\":\"dialenc:not-valid!!;CIPHER\"}", malformed.path("arguments").asText());
    }

    @Test
    void warningCountsTheRemovedOutputs() {
        ObjectNode foreign = functionCall("call_b", "{\"message\":\"CIPHER-B\"}");
        EncryptedContentAffinityUtil.wrapOutputItem(foreign, "upstream-b", "deploy-x", spawnAgentParameters());
        ObjectNode output = ProxyUtil.MAPPER.createObjectNode();
        output.put("type", "function_call_output");
        output.put("call_id", "call_b");
        ArrayNode input = array(wrapped("rs_a", "cipher-a", "upstream-a"), foreign, output);
        Logger logger = (Logger) LoggerFactory.getLogger(EncryptedContentAffinityUtil.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            EncryptedContentAffinityUtil.resolveAndUnwrap(input, MODEL);
        } finally {
            logger.detachAppender(appender);
        }

        assertEquals(1, input.size());
        assertEquals(1, appender.list.size());
        String message = appender.list.getFirst().getFormattedMessage();
        assertTrue(message.startsWith("Dropped 2 item(s)") && message.contains("[call_b]"), message);
    }

    @Test
    void warningWithoutRemovedCallsNamesNoOutputs() {
        ArrayNode input = array(wrapped("rs_a", "cipher-a", "upstream-a"), wrapped("rs_b", "cipher-b", "upstream-b"));
        Logger logger = (Logger) LoggerFactory.getLogger(EncryptedContentAffinityUtil.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            EncryptedContentAffinityUtil.resolveAndUnwrap(input, MODEL);
        } finally {
            logger.detachAppender(appender);
        }

        assertEquals(1, appender.list.size());
        String message = appender.list.getFirst().getFormattedMessage();
        assertTrue(message.startsWith("Dropped 1 item(s)") && !message.contains("function calls"), message);
    }

    @Test
    void escapedMarkedKeyInArgumentsIsWrappedAndRestored() {
        ObjectNode call = functionCall("call_1", "{\"mess\\u0061ge\":\"CIPHER\"}");

        EncryptedContentAffinityUtil.wrapOutputItem(call, "upstream-b", "deploy-x", spawnAgentParameters());
        assertTrue(call.path("arguments").asText().startsWith("{\"mess\\u0061ge\":\"dialenc:"), call.path("arguments").asText());

        assertEquals("upstream-b", EncryptedContentAffinityUtil.resolveAndUnwrap(array(call), MODEL));
        assertEquals("{\"mess\\u0061ge\":\"CIPHER\"}", call.path("arguments").asText());
    }

    @Test
    void foreignFunctionCallIsDroppedWithItsOutput() {
        ObjectNode foreign = functionCall("call_b", "{\"message\":\"CIPHER-B\"}");
        EncryptedContentAffinityUtil.wrapOutputItem(foreign, "upstream-b", "deploy-x", spawnAgentParameters());
        ObjectNode foreignOutput = ProxyUtil.MAPPER.createObjectNode();
        foreignOutput.put("type", "function_call_output");
        foreignOutput.put("call_id", "call_b");
        foreignOutput.put("output", "spawned");
        ObjectNode otherOutput = foreignOutput.deepCopy();
        otherOutput.put("call_id", "call_other");

        ArrayNode input = array(wrapped("rs_a", "cipher-a", "upstream-a"), foreign, foreignOutput, otherOutput, user());

        assertEquals("upstream-a", EncryptedContentAffinityUtil.resolveAndUnwrap(input, MODEL));
        assertEquals(3, input.size());
        assertEquals("rs_a", input.get(0).path("id").asText());
        assertEquals("call_other", input.get(1).path("call_id").asText());
        assertEquals("Continue", input.get(2).path("content").asText());
    }

    private static EncryptedToolParameters spawnAgentParameters() {
        ArrayNode tools = ProxyUtil.MAPPER.createArrayNode();
        ObjectNode tool = tools.addObject();
        tool.put("type", "function");
        tool.put("name", "spawn_agent");
        ObjectNode properties = tool.putObject("parameters").putObject("properties");
        properties.putObject("message").put("type", "string").put("encrypted", true);
        properties.putObject("task_name").put("type", "string");
        return EncryptedToolParameters.from(tools);
    }

    private static ObjectNode functionCall(String callId, String arguments) {
        ObjectNode item = ProxyUtil.MAPPER.createObjectNode();
        item.put("type", "function_call");
        item.put("id", "fc_" + callId);
        item.put("call_id", callId);
        item.put("name", "spawn_agent");
        item.put("arguments", arguments);
        return item;
    }

    private static ObjectNode compaction(String id, String content) {
        ObjectNode item = ProxyUtil.MAPPER.createObjectNode();
        item.put("type", "compaction");
        item.put("id", id);
        item.put("encrypted_content", content);
        return item;
    }

    private static ObjectNode agentMessage(String id, String... encryptedContents) {
        ObjectNode item = ProxyUtil.MAPPER.createObjectNode();
        item.put("type", "agent_message");
        item.put("id", id);
        item.put("author", "agent-a");
        item.put("recipient", "agent-b");
        ArrayNode content = item.putArray("content");
        content.addObject().put("type", "output_text").put("text", "hello");
        for (String encryptedContent : encryptedContents) {
            content.addObject().put("type", "encrypted_content").put("encrypted_content", encryptedContent);
        }
        return item;
    }

    private static ObjectNode wrapped(String id, String content, String upstreamId) {
        ObjectNode item = ProxyUtil.MAPPER.createObjectNode();
        item.put("type", "reasoning");
        item.put("id", id);
        item.put("encrypted_content", content);
        EncryptedContentAffinityUtil.wrapOutputItem(item, upstreamId, "deploy-x");
        return item;
    }

    private static ObjectNode user() {
        ObjectNode message = ProxyUtil.MAPPER.createObjectNode();
        message.put("role", "user");
        message.put("content", "Continue");
        return message;
    }

    private static ArrayNode array(ObjectNode... items) {
        ArrayNode array = ProxyUtil.MAPPER.createArrayNode();
        for (ObjectNode item : items) {
            array.add(item);
        }
        return array;
    }

    @Test
    void wrapOutputArraySkipsNonEncryptedItemsAndIgnoresNonArrayNode() {
        ObjectNode message = ProxyUtil.MAPPER.createObjectNode();
        message.put("type", "message");
        message.put("id", "msg_1");

        ObjectNode reasoning = ProxyUtil.MAPPER.createObjectNode();
        reasoning.put("type", "reasoning");
        reasoning.put("id", "rs_1");
        reasoning.put("encrypted_content", "cipher-text");

        ArrayNode output = ProxyUtil.MAPPER.createArrayNode();
        output.add(message);
        output.add(reasoning);

        EncryptedContentAffinityUtil.wrapOutputArray(output, "upstream-a", "deploy-x", EncryptedToolParameters.EMPTY);

        assertEquals("msg_1", message.path("id").asText());
        assertTrue(reasoning.path("id").asText().startsWith("dialenc_"));

        // missing output field resolves to a MissingNode - must be a no-op, not throw
        EncryptedContentAffinityUtil.wrapOutputArray(ProxyUtil.MAPPER.missingNode(), "upstream-a", "deploy-x", EncryptedToolParameters.EMPTY);
    }

    private static final Model SEARCH_MODEL = model("m", "up-a", "up-b");

    @Test
    void webSearchValuesRoundTrip() {
        ArrayNode content = searchTurn("1");
        assertTrue(EncryptedContentAffinityUtil.stampWebSearch(content, "up-a", "m"));

        String stampedResult = content.get(1).path("content").get(0).path("encrypted_content").asText();
        String stampedCitation = content.get(2).path("citations").get(0).path("encrypted_index").asText();
        assertTrue(stampedResult.startsWith("dialenc:") && stampedResult.endsWith(";cipher-1"));
        assertTrue(stampedCitation.startsWith("dialenc:") && stampedCitation.endsWith(";idx-1"));

        WebSearchResolution resolution = resolve(List.of(content), null, id -> true);

        assertEquals("up-a", resolution.upstreamId());
        assertTrue(resolution.changed());
        assertEquals(searchTurn("1"), content);
    }

    @Test
    void webSearchStampWithoutUpstreamId() {
        ArrayNode content = searchTurn("1");
        EncryptedContentAffinityUtil.stampWebSearch(content, null, "m");

        JsonNode payload = payloadOf(content.get(1).path("content").get(0).path("encrypted_content").asText());
        assertFalse(payload.has("u"));
        assertEquals("m", payload.path("d").asText());

        WebSearchResolution resolution = EncryptedContentAffinityUtil.resolveWebSearch(
                List.of(content), model("m"), null, id -> true);

        assertNull(resolution.upstreamId());
        assertEquals(searchTurn("1"), content);
    }

    @Test
    void webSearchStampCarriesUpstreamId() {
        ArrayNode content = searchTurn("1");
        EncryptedContentAffinityUtil.stampWebSearch(content, "up-a", "m");

        JsonNode payload = payloadOf(content.get(1).path("content").get(0).path("encrypted_content").asText());
        assertEquals("up-a", payload.path("u").asText());
        assertEquals("m", payload.path("d").asText());
    }

    @Test
    void webSearchBlocksFoundInState() {
        ObjectNode state = (ObjectNode) json("{\"claude_message_content\":" + searchTurn("1") + ",\"extra\":{\"deep\":["
                + "{\"type\":\"web_search_result\",\"encrypted_content\":\"cipher-2\"}]}}");
        EncryptedContentAffinityUtil.stampWebSearch(state, "up-a", "m");

        assertTrue(state.path("extra").path("deep").get(0).path("encrypted_content").asText().startsWith("dialenc:"));

        WebSearchResolution resolution = resolve(List.of(state), null, id -> true);

        assertEquals("up-a", resolution.upstreamId());
        assertEquals("cipher-2", state.path("extra").path("deep").get(0).path("encrypted_content").asText());
        assertEquals(searchTurn("1"), state.path("claude_message_content"));
    }

    @Test
    void webSearchResultDroppedWithItsToolUse() {
        ArrayNode first = searchTurn("1");
        EncryptedContentAffinityUtil.stampWebSearch(first, "up-a", "m");
        ArrayNode second = searchTurn("2");
        EncryptedContentAffinityUtil.stampWebSearch(second, "up-b", "m");
        first.add(json("{\"type\":\"server_tool_use\",\"id\":\"srv_other\",\"name\":\"web_search\"}"));

        WebSearchResolution resolution = resolve(List.of(first, second), "up-b", id -> true);

        assertEquals("up-b", resolution.upstreamId());
        assertEquals(2, first.size());
        assertEquals("text", first.get(0).path("type").asText());
        assertFalse(first.get(0).has("citations"));
        assertEquals("srv_other", first.get(1).path("id").asText());
        assertEquals(searchTurn("2"), second);
    }

    @Test
    void webSearchCitationDropped() {
        ArrayNode content = (ArrayNode) json("[{\"type\":\"text\",\"text\":\"a\",\"citations\":["
                + "{\"type\":\"web_search_result_location\",\"encrypted_index\":\"idx-1\"},"
                + "{\"type\":\"web_search_result_location\",\"encrypted_index\":\"idx-2\"}]}]");
        ArrayNode citations = (ArrayNode) content.get(0).path("citations");
        EncryptedContentAffinityUtil.stampWebSearch(citations.get(0), "up-a", "m");
        EncryptedContentAffinityUtil.stampWebSearch(citations.get(1), "up-b", "m");

        resolve(List.of(content), "up-b", id -> true);

        assertEquals(1, content.get(0).path("citations").size());
        assertEquals("idx-2", content.get(0).path("citations").get(0).path("encrypted_index").asText());
    }

    @Test
    void webSearchRemovalReportsAnEmptiedRoot() {
        ArrayNode onlySearch = (ArrayNode) json("[{\"type\":\"server_tool_use\",\"id\":\"srv_1\",\"name\":\"web_search\"},"
                + "{\"type\":\"web_search_tool_result\",\"tool_use_id\":\"srv_1\",\"content\":["
                + "{\"type\":\"web_search_result\",\"url\":\"u\",\"encrypted_content\":\"cipher-1\"}]}]");
        ArrayNode withText = searchTurn("2");
        EncryptedContentAffinityUtil.stampWebSearch(onlySearch, "up-a", "m");
        EncryptedContentAffinityUtil.stampWebSearch(withText, "up-a", "m");

        WebSearchResolution resolution = resolve(List.of(onlySearch, withText), "up-b", id -> true);

        assertEquals(1, resolution.emptiedRoots().size());
        assertSame(onlySearch, resolution.emptiedRoots().get(0));
        assertTrue(onlySearch.isEmpty());
        assertEquals(1, withText.size());
    }

    @Test
    void webSearchRemovalDropsAnEmptiedListInState() {
        ObjectNode state = (ObjectNode) json("{\"claude_message_content\":" + json("[{\"type\":\"server_tool_use\",\"id\":\"srv_1\"},"
                + "{\"type\":\"web_search_tool_result\",\"tool_use_id\":\"srv_1\",\"content\":["
                + "{\"type\":\"web_search_result\",\"encrypted_content\":\"cipher-1\"}]}]") + ",\"other\":1}");
        EncryptedContentAffinityUtil.stampWebSearch(state, "up-a", "m");

        WebSearchResolution resolution = resolve(List.of(state), "up-b", id -> true);

        assertFalse(state.has("claude_message_content"));
        assertEquals(1, state.path("other").asInt());
        assertTrue(resolution.emptiedRoots().isEmpty());
    }

    @Test
    void webSearchHeaderUpstreamWins() {
        ArrayNode content = searchTurn("1");
        EncryptedContentAffinityUtil.stampWebSearch(content, "up-a", "m");

        WebSearchResolution resolution = resolve(List.of(content), "up-b", id -> true);

        assertEquals("up-b", resolution.upstreamId());
        assertTrue(resolution.changed());
        assertEquals(1, content.size());
    }

    @Test
    void webSearchLastAvailableUpstreamWins() {
        ArrayNode first = searchTurn("1");
        EncryptedContentAffinityUtil.stampWebSearch(first, "up-a", "m");
        ArrayNode second = searchTurn("2");
        EncryptedContentAffinityUtil.stampWebSearch(second, "up-b", "m");

        assertEquals("up-b", resolve(List.of(first.deepCopy(), second.deepCopy()), null, id -> true).upstreamId());

        WebSearchResolution fallback = resolve(List.of(first, second), null, id -> !id.equals("up-b"));
        assertEquals("up-a", fallback.upstreamId());
        assertEquals(searchTurn("1"), first);
        assertEquals(1, second.size());
    }

    @Test
    void webSearchUnstampedContentKept() {
        ArrayNode content = searchTurn("1");

        WebSearchResolution resolution = resolve(List.of(content), null, id -> true);

        assertNull(resolution.upstreamId());
        assertFalse(resolution.changed());
        assertEquals(searchTurn("1"), content);

        WebSearchResolution preferred = resolve(List.of(content), "up-b", id -> true);
        assertEquals("up-b", preferred.upstreamId());
        assertFalse(preferred.changed());
    }

    @Test
    void webSearchFromAnotherModelOrRemovedUpstreamDropped() {
        ArrayNode otherModel = searchTurn("1");
        EncryptedContentAffinityUtil.stampWebSearch(otherModel, "up-a", "other");
        ArrayNode removedUpstream = searchTurn("2");
        EncryptedContentAffinityUtil.stampWebSearch(removedUpstream, "up-old", "m");

        WebSearchResolution resolution = resolve(List.of(otherModel, removedUpstream), null, id -> true);

        assertNull(resolution.upstreamId());
        assertEquals(1, otherModel.size());
        assertEquals(1, removedUpstream.size());
    }

    @Test
    void webSearchCalledFromCodeExecutionKeepsTheCodeBlocks() {
        ArrayNode content = (ArrayNode) json("[{\"type\":\"server_tool_use\",\"id\":\"srv_code\",\"name\":\"code_execution\"},"
                + "{\"type\":\"server_tool_use\",\"id\":\"srv_1\",\"name\":\"web_search\","
                + "\"caller\":{\"type\":\"code_execution_20260120\",\"tool_id\":\"srv_code\"}},"
                + "{\"type\":\"web_search_tool_result\",\"tool_use_id\":\"srv_1\","
                + "\"caller\":{\"type\":\"code_execution_20260120\",\"tool_id\":\"srv_code\"},\"content\":["
                + "{\"type\":\"web_search_result\",\"url\":\"u\",\"encrypted_content\":\"cipher-1\"}]},"
                + "{\"type\":\"code_execution_tool_result\",\"tool_use_id\":\"srv_code\","
                + "\"content\":{\"type\":\"code_execution_result\",\"stdout\":\"ok\"}}]");
        ArrayNode original = content.deepCopy();
        EncryptedContentAffinityUtil.stampWebSearch(content, "up-a", "m");

        resolve(List.of(content), "up-a", id -> true);
        assertEquals(original, content);

        EncryptedContentAffinityUtil.stampWebSearch(content, "up-a", "m");
        resolve(List.of(content), "up-b", id -> true);

        assertEquals(2, content.size());
        assertEquals("srv_code", content.get(0).path("id").asText());
        assertEquals("code_execution_tool_result", content.get(1).path("type").asText());
    }

    private static WebSearchResolution resolve(List<? extends JsonNode> roots, String preferred, Predicate<String> available) {
        return EncryptedContentAffinityUtil.resolveWebSearch(roots, SEARCH_MODEL, preferred, available);
    }

    private static JsonNode payloadOf(String stamped) {
        String encoded = stamped.substring("dialenc:".length(), stamped.indexOf(';'));
        return json(new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8));
    }

    private static ArrayNode searchTurn(String suffix) {
        return (ArrayNode) json("[{\"type\":\"server_tool_use\",\"id\":\"srv_" + suffix + "\",\"name\":\"web_search\"},"
                + "{\"type\":\"web_search_tool_result\",\"tool_use_id\":\"srv_" + suffix + "\",\"content\":["
                + "{\"type\":\"web_search_result\",\"url\":\"u\",\"encrypted_content\":\"cipher-" + suffix + "\"}]},"
                + "{\"type\":\"text\",\"text\":\"t\",\"citations\":["
                + "{\"type\":\"web_search_result_location\",\"encrypted_index\":\"idx-" + suffix + "\"}]}]");
    }

    @SneakyThrows
    private static JsonNode json(String value) {
        return ProxyUtil.MAPPER.readTree(value);
    }
}
