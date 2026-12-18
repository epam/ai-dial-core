package com.epam.aidial.core.server.encryption;

import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.Upstream;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class EncryptedContentWrapFnTest {

    private static final String TOOLS = "[{\"type\":\"function\",\"name\":\"spawn_agent\",\"parameters\":{\"properties\":{"
            + "\"message\":{\"type\":\"string\",\"encrypted\":true},\"task_name\":{\"type\":\"string\"}}}}]";

    private EncryptedContentWrapFn fn;

    @BeforeEach
    void setUp() throws Exception {
        Upstream upstream = new Upstream();
        upstream.setId("up-a");
        Model model = new Model();
        model.setName("m");
        model.setUpstreams(List.of(upstream));
        ProxyContext context = mock(ProxyContext.class);
        when(context.getDeployment()).thenReturn(model);
        fn = new EncryptedContentWrapFn(null, context, "up-a", EncryptedToolParameters.from(ProxyUtil.MAPPER.readTree(TOOLS)));
    }

    private List<JsonNode> send(String event) throws Exception {
        JsonNode result = fn.apply(ProxyUtil.MAPPER.readTree(event)).result();
        return fn.expand(result);
    }

    private static String delta(String text, int sequence) {
        return "{\"type\":\"response.function_call_arguments.delta\",\"output_index\":0,\"sequence_number\":" + sequence
                + ",\"delta\":" + ProxyUtil.MAPPER.valueToTree(text) + "}";
    }

    @Test
    void deltasAreHeldAndOneStampedDeltaGoesBeforeDone() throws Exception {
        // an origin without item ids: the call is known by its output_index
        assertEquals(1, send("{\"type\":\"response.output_item.added\",\"output_index\":0,"
                + "\"item\":{\"type\":\"function_call\",\"name\":\"spawn_agent\",\"arguments\":\"\"}}").size());
        assertEquals(List.of(), send(delta("{\"message\":\"", 2)));
        assertEquals(List.of(), send(delta("CIPHER\",\"task_na", 3)));
        assertEquals(List.of(), send(delta("me\":\"c\"}", 4)));

        List<JsonNode> done = send("{\"type\":\"response.function_call_arguments.done\",\"output_index\":0,\"sequence_number\":5,"
                + "\"arguments\":\"{\\\"message\\\":\\\"CIPHER\\\",\\\"task_name\\\":\\\"c\\\"}\"}");

        assertEquals(2, done.size());
        String arguments = done.get(1).path("arguments").asText();
        assertEquals("response.function_call_arguments.delta", done.get(0).path("type").asText());
        assertEquals(arguments, done.get(0).path("delta").asText());
        assertEquals(4, done.get(0).path("sequence_number").asInt());
        String message = ProxyUtil.MAPPER.readTree(arguments).path("message").asText();
        assertTrue(message.startsWith("dialenc:") && message.endsWith(";CIPHER"), message);

        List<JsonNode> itemDone = send("{\"type\":\"response.output_item.done\",\"output_index\":0,\"item\":{\"type\":\"function_call\","
                + "\"name\":\"spawn_agent\",\"arguments\":\"{\\\"message\\\":\\\"CIPHER\\\",\\\"task_name\\\":\\\"c\\\"}\"}}");
        assertEquals(1, itemDone.size());
        assertEquals(arguments, itemDone.get(0).path("item").path("arguments").asText());
    }

    @Test
    void withoutArgumentsDoneTheDeltaGoesBeforeItemDone() throws Exception {
        send("{\"type\":\"response.output_item.added\",\"output_index\":1,\"item\":{\"type\":\"function_call\",\"id\":\"fc_1\","
                + "\"name\":\"spawn_agent\",\"arguments\":\"{\\\"mess\"}}");

        List<JsonNode> itemDone = send("{\"type\":\"response.output_item.done\",\"output_index\":1,\"item\":{\"type\":\"function_call\","
                + "\"id\":\"fc_1\",\"name\":\"spawn_agent\",\"arguments\":\"{\\\"message\\\":\\\"CIPHER\\\"}\"}}");

        assertEquals(2, itemDone.size());
        assertEquals("fc_1", itemDone.get(0).path("item_id").asText());
        assertEquals(1, itemDone.get(0).path("output_index").asInt());
        assertEquals(itemDone.get(1).path("item").path("arguments").asText(), itemDone.get(0).path("delta").asText());
    }

    @Test
    void deltasOfOtherCallsPass() throws Exception {
        send("{\"type\":\"response.output_item.added\",\"output_index\":0,\"item\":{\"type\":\"function_call\",\"name\":\"other\",\"arguments\":\"\"}}");

        List<JsonNode> delta = send(delta("{\"message\":\"x\"}", 2));

        assertEquals(1, delta.size());
        assertEquals("{\"message\":\"x\"}", delta.get(0).path("delta").asText());
    }

    @Test
    void escapedMarkedKeyIsStamped() throws Exception {
        List<JsonNode> itemDone = send("{\"type\":\"response.output_item.done\",\"output_index\":0,\"item\":{\"type\":\"function_call\","
                + "\"name\":\"spawn_agent\",\"arguments\":\"{\\\"mess\\\\u0061ge\\\":\\\"CIPHER\\\"}\"}}");

        String message = ProxyUtil.MAPPER.readTree(itemDone.get(0).path("item").path("arguments").asText()).path("message").asText();
        assertTrue(message.startsWith("dialenc:") && message.endsWith(";CIPHER"), message);
    }

    @Test
    void answerToolsAreReadOnce() throws Exception {
        List<String> events = new ArrayList<>();
        events.add("{\"type\":\"response.created\",\"response\":{\"tools\":[{\"type\":\"function\",\"name\":\"late\",\"parameters\":"
                + "{\"properties\":{\"p\":{\"encrypted\":true}}}}],\"output\":[]}}");
        events.add("{\"type\":\"response.completed\",\"response\":{\"tools\":[],\"output\":[{\"type\":\"function_call\",\"name\":\"late\","
                + "\"arguments\":\"{\\\"p\\\":\\\"C\\\"}\"}]}}");
        List<JsonNode> results = new ArrayList<>();
        for (String event : events) {
            results.addAll(send(event));
        }

        String p = ProxyUtil.MAPPER.readTree(results.get(1).path("response").path("output").get(0).path("arguments").asText()).path("p").asText();
        assertTrue(p.startsWith("dialenc:") && p.endsWith(";C"), p);
    }
}
