package com.epam.aidial.core.server.function;

import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.token.TokenUsage;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class CollectMessagesTokenUsageFnTest {

    @Mock
    private ProxyContext context;

    @Test
    public void testMergesUsageAcrossEvents() throws JsonProcessingException {
        doCallRealMethod().when(context).setTokenUsage(any());
        doCallRealMethod().when(context).getTokenUsage();

        CollectMessagesTokenUsageFn fn = new CollectMessagesTokenUsageFn(null, context);

        fn.apply(tree("""
                {
                  "type": "message_start",
                  "message": {
                    "usage": {
                      "input_tokens": 10,
                      "cache_read_input_tokens": 3,
                      "cache_creation_input_tokens": 2
                    }
                  }
                }
                """));
        fn.apply(tree("""
                {
                  "type": "message_delta",
                  "usage": {
                    "output_tokens": 8,
                    "output_tokens_details": {
                      "thinking_tokens": 6
                    }
                  }
                }
                """));

        TokenUsage usage = context.getTokenUsage();
        assertNotNull(usage);
        // input_tokens from message_start is kept while message_delta contributes the output counters.
        assertEquals(15, usage.getPromptTokens());
        assertEquals(8, usage.getCompletionTokens());
        assertEquals(23, usage.getTotalTokens());
        assertEquals(3, usage.getPromptTokensDetails().getCachedTokens());
        assertEquals(2, usage.getPromptTokensDetails().getCacheWriteTokens());
        assertEquals(6, usage.getCompletionTokensDetails().getReasoningTokens());
    }

    @Test
    public void testMergesPricingUsageNodeAcrossEvents() throws JsonProcessingException {
        doCallRealMethod().when(context).setTokenUsage(any());
        doCallRealMethod().when(context).setPricingUsageNode(any());
        doCallRealMethod().when(context).getPricingUsageNode();

        CollectMessagesTokenUsageFn fn = new CollectMessagesTokenUsageFn(null, context);

        fn.apply(tree("""
                {
                  "type": "message_start",
                  "message": {
                    "usage": {
                      "input_tokens": 249500,
                      "cache_read_input_tokens": 400,
                      "cache_creation_input_tokens": 100,
                      "cache_creation": { "ephemeral_5m_input_tokens": 0, "ephemeral_1h_input_tokens": 100 },
                      "service_tier": "standard"
                    }
                  }
                }
                """));
        fn.apply(tree("""
                {
                  "type": "message_delta",
                  "usage": { "output_tokens": 8 }
                }
                """));

        JsonNode pricingUsageNode = context.getPricingUsageNode();
        assertNotNull(pricingUsageNode);
        JsonNode usage = pricingUsageNode.path("usage");
        assertEquals(249500, usage.path("input_tokens").asLong());
        assertEquals(400, usage.path("cache_read_input_tokens").asLong());
        assertEquals(100, usage.path("cache_creation_input_tokens").asLong());
        assertEquals(100, usage.path("cache_creation").path("ephemeral_1h_input_tokens").asLong());
        assertEquals("standard", usage.path("service_tier").asText());
        assertEquals(8, usage.path("output_tokens").asLong());
    }

    @Test
    public void testRepeatedCustomFieldsReplaceValuesAndPreservePartialUpdates() throws JsonProcessingException {
        doCallRealMethod().when(context).setTokenUsage(any());
        doCallRealMethod().when(context).getTokenUsage();
        doCallRealMethod().when(context).setPricingUsageNode(any());
        doCallRealMethod().when(context).getPricingUsageNode();
        CollectMessagesTokenUsageFn fn = new CollectMessagesTokenUsageFn(null, context);
        fn.apply(tree("""
                {"type":"message_start","message":{"usage":{"input_tokens":300},
                  "custom_fields":{"metadata":["first"],"secret":"not-for-logs","upstream_usage":{
                    "interface":"openaiResponses","usage":{"input_tokens_details":{"cache_write_tokens":300,
                    "cache_write_tokens_details":{"ttl_12h_tokens":300}}}}}}}
                """));
        fn.apply(tree("{\"type\":\"message_delta\",\"usage\":{\"output_tokens\":1}}"));
        JsonNode retained = context.getPricingUsageNode().path("custom_fields").path("upstream_usage");
        assertEquals("openaiResponses", retained.path("interface").asText());
        assertEquals(300, retained.path("usage").path("input_tokens_details")
                .path("cache_write_tokens_details").path("ttl_12h_tokens").asLong());
        fn.apply(tree("""
                {"type":"message_delta","usage":{"output_tokens":7},
                  "custom_fields":{"metadata":["second"],"secret":1,"upstream_usage":{
                    "interface":"openaiResponses","usage":{"output_tokens":7}}}}
                """));

        JsonNode fields = context.getPricingUsageNode().path("custom_fields");
        JsonNode upstream = fields.path("upstream_usage");
        assertEquals("openaiResponses", upstream.path("interface").asText());
        assertEquals(300, upstream.path("usage").path("input_tokens_details")
                .path("cache_write_tokens_details").path("ttl_12h_tokens").asLong());
        assertEquals(7, upstream.path("usage").path("output_tokens").asLong());
        assertTrue(fields.path("metadata").isMissingNode());
        assertTrue(fields.path("secret").isMissingNode());
        assertEquals(7, context.getTokenUsage().getCompletionTokens());
    }

    @Test
    public void testContentEventsDoNotRebuildPricingNode() throws JsonProcessingException {
        doCallRealMethod().when(context).setPricingUsageNode(any());
        CollectMessagesTokenUsageFn fn = new CollectMessagesTokenUsageFn(null, context);
        fn.apply(tree("{\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":1}}}"));
        fn.apply(tree("{\"type\":\"content_block_delta\",\"delta\":{\"text\":\"a\"}}"));
        fn.apply(tree("{\"type\":\"content_block_delta\",\"custom_fields\":{\"other\":1}}"));
        fn.apply(tree("{\"type\":\"message_stop\"}"));
        verify(context, times(1)).setPricingUsageNode(any());
    }

    private static JsonNode tree(String json) throws JsonProcessingException {
        return ProxyUtil.MAPPER.readTree(json);
    }
}
