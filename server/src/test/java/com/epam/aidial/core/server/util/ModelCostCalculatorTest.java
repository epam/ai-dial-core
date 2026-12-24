package com.epam.aidial.core.server.util;

import com.epam.aidial.core.config.Condition;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.KnownInterface;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.ModelType;
import com.epam.aidial.core.config.Operator;
import com.epam.aidial.core.config.Pricing;
import com.epam.aidial.core.config.PricingRate;
import com.epam.aidial.core.config.RoleBasedEntity;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.token.AppliedRates;
import com.epam.aidial.core.server.token.PromptTokensDetails;
import com.epam.aidial.core.server.token.TokenUsage;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.buffer.Buffer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.when;

@SuppressWarnings("checkstyle:LineLength")
@ExtendWith(MockitoExtension.class)
public class ModelCostCalculatorTest {

    @Mock
    private ProxyContext context;

    private static PricingRate flatRate(String rate) {
        PricingRate pricingRate = new PricingRate();
        pricingRate.setRate(rate);
        return pricingRate;
    }

    private static BigDecimal calculateCost(RoleBasedEntity deployment, TokenUsage tokenUsage, Buffer requestBody, Buffer responseBody,
                                            KnownInterface interfaceType, JsonNode liveUsageNode) {
        ModelCostCalculator.CallCost callCost = ModelCostCalculator.calculate(deployment, tokenUsage, requestBody, responseBody, interfaceType, liveUsageNode);
        return callCost == null ? null : callCost.cost();
    }

    // app-to-model-accounting "Rates in the analytics row" and "Which rates the row carries": the rates of each scenario,
    // and the sum of each rate times its tokens, which is the cost

    private static Model promptTokensThresholdModel() {
        Pricing pricing = new Pricing();
        pricing.setUnit("token");
        pricing.setPrompt(node("promptTokens", Operator.GT, 200000, flatRate("0.000006"), flatRate("0.000003")));
        pricing.setCompletion(node("promptTokens", Operator.GT, 200000, flatRate("0.0000225"), flatRate("0.000015")));
        pricing.setCacheRead(flatRate("0.0000003"));
        Model model = new Model();
        model.setPricing(pricing);
        return model;
    }

    private static BigDecimal priceFromRates(AppliedRates rates, long baseTokens, long completionTokens, long cachedTokens,
                                             long uncoveredWriteTokens, Map<String, Long> writeTokensByTtl) {
        BigDecimal price = BigDecimal.ZERO;
        price = rates.prompt() == null ? price : price.add(rates.prompt().multiply(BigDecimal.valueOf(baseTokens)));
        price = rates.completion() == null ? price : price.add(rates.completion().multiply(BigDecimal.valueOf(completionTokens)));
        price = rates.cacheRead() == null ? price : price.add(rates.cacheRead().multiply(BigDecimal.valueOf(cachedTokens)));
        price = rates.cacheWrite() == null ? price : price.add(rates.cacheWrite().multiply(BigDecimal.valueOf(uncoveredWriteTokens)));
        for (Map.Entry<String, Long> writes : writeTokensByTtl.entrySet()) {
            price = price.add(rates.cacheWriteByTtl().get(writes.getKey()).multiply(BigDecimal.valueOf(writes.getValue())));
        }
        return price;
    }

    @Test
    public void testRates_AbovePromptTokensThreshold() {
        String response = """
                { "usage": { "prompt_tokens": 250000, "completion_tokens": 1000, "total_tokens": 251000 } }
                """;

        ModelCostCalculator.CallCost callCost = ModelCostCalculator.calculate(promptTokensThresholdModel(), tokenUsage(250000, 1000), null,
                Buffer.buffer(response), InterfaceType.OPENAI_CHAT_COMPLETIONS, null);

        assertEquals(new AppliedRates(new BigDecimal("0.000006"), new BigDecimal("0.0000225"), new BigDecimal("0.0000003"), null, Map.of()),
                callCost.rates());
        assertEquals(0, new BigDecimal("1.5225").compareTo(callCost.cost()));
        assertEquals(0, priceFromRates(callCost.rates(), 250000, 1000, 0, 0, Map.of()).compareTo(callCost.cost()));
    }

    @Test
    public void testRates_BelowTheThreshold() {
        String response = """
                { "usage": { "prompt_tokens": 1000, "completion_tokens": 100, "total_tokens": 1100 } }
                """;

        ModelCostCalculator.CallCost callCost = ModelCostCalculator.calculate(promptTokensThresholdModel(), tokenUsage(1000, 100), null,
                Buffer.buffer(response), InterfaceType.OPENAI_CHAT_COMPLETIONS, null);

        assertEquals(new AppliedRates(new BigDecimal("0.000003"), new BigDecimal("0.000015"), new BigDecimal("0.0000003"), null, Map.of()),
                callCost.rates());
        assertEquals(0, new BigDecimal("0.0045").compareTo(callCost.cost()));
        assertEquals(0, priceFromRates(callCost.rates(), 1000, 100, 0, 0, Map.of()).compareTo(callCost.cost()));
    }

    @Test
    public void testRates_CacheRatesDefaultToThePromptRate() {
        Pricing pricing = new Pricing();
        pricing.setUnit("token");
        pricing.setPrompt(flatRate("0.000001"));
        pricing.setCompletion(flatRate("0.000002"));
        Model model = new Model();
        model.setPricing(pricing);
        TokenUsage tokenUsage = tokenUsage(100, 10);
        PromptTokensDetails details = new PromptTokensDetails();
        details.setCachedTokens(40);
        details.setCacheWriteTokens(20);
        tokenUsage.setPromptTokensDetails(details);
        String response = """
                {
                  "usage": {
                    "prompt_tokens": 100,
                    "completion_tokens": 10,
                    "total_tokens": 110,
                    "prompt_tokens_details": { "cached_tokens": 40, "cache_write_tokens": 20 }
                  }
                }
                """;

        ModelCostCalculator.CallCost callCost = ModelCostCalculator.calculate(model, tokenUsage, null, Buffer.buffer(response),
                InterfaceType.OPENAI_CHAT_COMPLETIONS, null);

        BigDecimal promptRate = new BigDecimal("0.000001");
        assertEquals(new AppliedRates(promptRate, new BigDecimal("0.000002"), promptRate, promptRate, Map.of()), callCost.rates());
        assertEquals(0, new BigDecimal("0.00012").compareTo(callCost.cost()));
        assertEquals(0, priceFromRates(callCost.rates(), 40, 10, 40, 20, Map.of()).compareTo(callCost.cost()));
    }

    @Test
    public void testRates_CacheWritesPerTtl() {
        String response = """
                {
                  "usage": {
                    "input_tokens": 10,
                    "output_tokens": 5,
                    "cache_creation_input_tokens": 500,
                    "cache_creation": { "ephemeral_5m_input_tokens": 200, "ephemeral_1h_input_tokens": 300 }
                  }
                }
                """;

        ModelCostCalculator.CallCost callCost = ModelCostCalculator.calculate(cacheWriteTtlModel(), tokenUsage(510, 5), null,
                Buffer.buffer(response), InterfaceType.ANTHROPIC_MESSAGES, null);

        AppliedRates rates = callCost.rates();
        assertEquals(new AppliedRates(new BigDecimal("0.000003"), new BigDecimal("0.000015"), new BigDecimal("0.0000003"), null,
                Map.of("1h", new BigDecimal("0.000006"), "5m", new BigDecimal("0.00000375"))), rates);
        assertEquals(List.of("1h", "5m"), List.copyOf(rates.cacheWriteByTtl().keySet()));
        assertEquals(0, priceFromRates(rates, 10, 5, 0, 0, Map.of("1h", 300L, "5m", 200L)).compareTo(callCost.cost()));
    }

    @Test
    public void testRates_CacheWritesNoBucketCovers() {
        String response = """
                {
                  "usage": {
                    "input_tokens": 10,
                    "output_tokens": 5,
                    "cache_creation_input_tokens": 400,
                    "cache_creation": { "ephemeral_1h_input_tokens": 300 }
                  }
                }
                """;

        ModelCostCalculator.CallCost callCost = ModelCostCalculator.calculate(cacheWriteTtlModel(), tokenUsage(410, 5), null,
                Buffer.buffer(response), InterfaceType.ANTHROPIC_MESSAGES, null);

        AppliedRates rates = callCost.rates();
        assertEquals(new BigDecimal("0.00000375"), rates.cacheWrite());
        assertEquals(Map.of("1h", new BigDecimal("0.000006")), rates.cacheWriteByTtl());
        assertEquals(0, priceFromRates(rates, 10, 5, 0, 100, Map.of("1h", 300L)).compareTo(callCost.cost()));
    }

    @Test
    public void testRates_NoneForCharacterPricing() {
        Model model = new Model();
        model.setType(ModelType.EMBEDDING);
        Pricing pricing = new Pricing();
        pricing.setPrompt(flatRate("0.1"));
        pricing.setUnit("char_without_whitespace");
        model.setPricing(pricing);

        ModelCostCalculator.CallCost callCost = ModelCostCalculator.calculate(model, null, Buffer.buffer("{\"input\": \"text\"}"),
                Buffer.buffer("{}"), InterfaceType.OPENAI_CHAT_COMPLETIONS, null);

        assertEquals(new BigDecimal("0.4"), callCost.cost());
        assertNull(callCost.rates());
    }

    @Test
    public void testCalculate_DeploymentIsNotModel() {
        assertNull(calculateCost(context.getDeployment(), context.getTokenUsage(), context.getRequestBody(), context.getResponseBody(), InterfaceType.OPENAI_CHAT_COMPLETIONS, null));
    }

    @Test
    public void testCalculate_PricingIsNull() {
        when(context.getDeployment()).thenReturn(new Model());
        assertNull(calculateCost(context.getDeployment(), context.getTokenUsage(), context.getRequestBody(), context.getResponseBody(), InterfaceType.OPENAI_CHAT_COMPLETIONS, null));
    }

    @Test
    public void testCalculate_UnknownCostUnit() {
        Model model = new Model();
        Pricing pricing = new Pricing();
        pricing.setUnit("unknown");
        model.setPricing(pricing);
        when(context.getDeployment()).thenReturn(model);
        assertNull(calculateCost(context.getDeployment(), context.getTokenUsage(), context.getRequestBody(), context.getResponseBody(), InterfaceType.OPENAI_CHAT_COMPLETIONS, null));
    }

    @Test
    public void testCalculate_TokenCost() {
        Model model = new Model();
        Pricing pricing = new Pricing();
        pricing.setPrompt(flatRate("0.1"));
        pricing.setCompletion(flatRate("0.5"));
        pricing.setUnit("token");
        model.setPricing(pricing);
        when(context.getDeployment()).thenReturn(model);

        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setCompletionTokens(10);
        tokenUsage.setPromptTokens(10);
        when(context.getTokenUsage()).thenReturn(tokenUsage);

        assertEquals(new BigDecimal("6.0"), calculateCost(context.getDeployment(), context.getTokenUsage(), context.getRequestBody(), context.getResponseBody(), InterfaceType.OPENAI_CHAT_COMPLETIONS, null));
    }

    @Test
    public void testCalculate_TokenCost_CacheRatesUnset_MatchesLegacyCost() {
        Model model = new Model();
        Pricing pricing = new Pricing();
        pricing.setPrompt(flatRate("0.1"));
        pricing.setCompletion(flatRate("0.5"));
        pricing.setUnit("token");
        model.setPricing(pricing);
        when(context.getDeployment()).thenReturn(model);

        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setCompletionTokens(10);
        tokenUsage.setPromptTokens(10);
        PromptTokensDetails details = new PromptTokensDetails();
        details.setCachedTokens(4);
        details.setCacheWriteTokens(2);
        tokenUsage.setPromptTokensDetails(details);
        when(context.getTokenUsage()).thenReturn(tokenUsage);

        assertEquals(new BigDecimal("6.0"), calculateCost(context.getDeployment(), context.getTokenUsage(), context.getRequestBody(), context.getResponseBody(), InterfaceType.OPENAI_CHAT_COMPLETIONS, null));
    }

    @Test
    public void testCalculate_TokenCost_WithCacheReadWriteRates() {
        Model model = new Model();
        Pricing pricing = new Pricing();
        pricing.setPrompt(flatRate("0.1"));
        pricing.setCompletion(flatRate("0.5"));
        pricing.setCacheRead(flatRate("0.01"));
        pricing.setCacheWrite(flatRate("0.02"));
        pricing.setUnit("token");
        model.setPricing(pricing);
        when(context.getDeployment()).thenReturn(model);

        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setCompletionTokens(10);
        tokenUsage.setPromptTokens(10);
        PromptTokensDetails details = new PromptTokensDetails();
        details.setCachedTokens(4);
        details.setCacheWriteTokens(2);
        tokenUsage.setPromptTokensDetails(details);
        when(context.getTokenUsage()).thenReturn(tokenUsage);

        assertEquals(new BigDecimal("5.48"), calculateCost(context.getDeployment(), context.getTokenUsage(), context.getRequestBody(), context.getResponseBody(), InterfaceType.OPENAI_CHAT_COMPLETIONS, null));
    }

    @Test
    public void testCalculate_TokenCost_ExplicitZeroCacheReadRate() {
        Model model = new Model();
        Pricing pricing = new Pricing();
        pricing.setPrompt(flatRate("0.1"));
        pricing.setCompletion(flatRate("0.5"));
        pricing.setCacheRead(flatRate("0"));
        pricing.setUnit("token");
        model.setPricing(pricing);
        when(context.getDeployment()).thenReturn(model);

        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setCompletionTokens(10);
        tokenUsage.setPromptTokens(10);
        PromptTokensDetails details = new PromptTokensDetails();
        details.setCachedTokens(4);
        tokenUsage.setPromptTokensDetails(details);
        when(context.getTokenUsage()).thenReturn(tokenUsage);

        assertEquals(new BigDecimal("5.6"), calculateCost(context.getDeployment(), context.getTokenUsage(), context.getRequestBody(), context.getResponseBody(), InterfaceType.OPENAI_CHAT_COMPLETIONS, null));
    }

    @Test
    public void testCalculate_LengthCost_Chat_StreamIsMissing_Success() {
        Model model = new Model();
        model.setType(ModelType.CHAT);
        Pricing pricing = new Pricing();
        pricing.setPrompt(flatRate("0.1"));
        pricing.setCompletion(flatRate("0.5"));
        pricing.setUnit("char_without_whitespace");
        model.setPricing(pricing);
        when(context.getDeployment()).thenReturn(model);

        String response = """
                {
                   "choices": [
                     {
                       "index": 0,
                       "finish_reason": "stop",
                       "message": {
                         "role": "assistant",
                         "content": "A file is a named collection."
                       }
                     }
                   ],
                   "usage": {
                     "prompt_tokens": 4,
                     "completion_tokens": 343,
                     "total_tokens": 347
                   },
                   "id": "fd3be95a-c208-4dca-90cf-67e5082a4e5b",
                   "created": 1705319789,
                   "object": "chat.completion"
                 }
                """;
        when(context.getResponseBody()).thenReturn(Buffer.buffer(response));

        String request = """
                {
                  "messages": [
                    {
                      "role": "system",
                      "content": ""
                    },
                    {
                      "role": "user",
                      "content": "How are you?"
                    }
                  ],
                  "max_tokens": 500,
                  "temperature": 1
                }
                """;
        when(context.getRequestBody()).thenReturn(Buffer.buffer(request));

        assertEquals(new BigDecimal("13.0"), calculateCost(context.getDeployment(), context.getTokenUsage(), context.getRequestBody(), context.getResponseBody(), InterfaceType.OPENAI_CHAT_COMPLETIONS, null));
    }

    @Test
    public void testCalculate_LengthCost_Chat_StreamIsFalse_Success() {
        Model model = new Model();
        model.setType(ModelType.CHAT);
        Pricing pricing = new Pricing();
        pricing.setPrompt(flatRate("0.1"));
        pricing.setCompletion(flatRate("0.5"));
        pricing.setUnit("char_without_whitespace");
        model.setPricing(pricing);
        when(context.getDeployment()).thenReturn(model);

        String response = """
                {
                   "choices": [
                     {
                       "index": 0,
                       "finish_reason": "stop",
                       "message": {
                         "role": "assistant",
                         "content": "A file is a named collection."
                       }
                     }
                   ],
                   "usage": {
                     "prompt_tokens": 4,
                     "completion_tokens": 343,
                     "total_tokens": 347
                   },
                   "id": "fd3be95a-c208-4dca-90cf-67e5082a4e5b",
                   "created": 1705319789,
                   "object": "chat.completion"
                 }
                """;
        when(context.getResponseBody()).thenReturn(Buffer.buffer(response));

        String request = """
                {
                  "messages": [
                    {
                      "role": "system",
                      "content": ""
                    },
                    {
                      "role": "user",
                      "content": "How are you?"
                    }
                  ],
                  "max_tokens": 500,
                  "temperature": 1,
                  "stream": false
                }
                """;
        when(context.getRequestBody()).thenReturn(Buffer.buffer(request));

        assertEquals(new BigDecimal("13.0"), calculateCost(context.getDeployment(), context.getTokenUsage(), context.getRequestBody(), context.getResponseBody(), InterfaceType.OPENAI_CHAT_COMPLETIONS, null));
    }

    @Test
    public void testCalculate_LengthCost_Chat_StreamIsFalse_Error() {
        Model model = new Model();
        model.setType(ModelType.CHAT);
        Pricing pricing = new Pricing();
        pricing.setPrompt(flatRate("0.1"));
        pricing.setCompletion(flatRate("0.5"));
        pricing.setUnit("char_without_whitespace");
        model.setPricing(pricing);
        when(context.getDeployment()).thenReturn(model);

        String response = """
                {"error": { "message": "message", "type": "type", "param": "param", "code": "code" } }
                """;
        when(context.getResponseBody()).thenReturn(Buffer.buffer(response));

        String request = """
                {
                  "messages": [
                    {
                      "role": "system",
                      "content": ""
                    },
                    {
                      "role": "user",
                      "content": "How are you?"
                    }
                  ],
                  "max_tokens": 500,
                  "temperature": 1,
                  "stream": false
                }
                """;
        when(context.getRequestBody()).thenReturn(Buffer.buffer(request));

        assertEquals(new BigDecimal("1.0"), calculateCost(context.getDeployment(), context.getTokenUsage(), context.getRequestBody(), context.getResponseBody(), InterfaceType.OPENAI_CHAT_COMPLETIONS, null));
    }

    @Test
    public void testCalculate_LengthCost_Chat_StreamIsTrue_Success() {
        Model model = new Model();
        model.setType(ModelType.CHAT);
        Pricing pricing = new Pricing();
        pricing.setPrompt(flatRate("0.1"));
        pricing.setCompletion(flatRate("0.5"));
        pricing.setUnit("char_without_whitespace");
        model.setPricing(pricing);
        when(context.getDeployment()).thenReturn(model);

        String response = """
                data:   {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"role":"assistant"}}],"usage":null}
                 
                data:   {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":"this"}}],"usage":null}
                 
                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":" is "}}],"usage":null}
                 
                 
                 
                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":"a text"}}],"usage":null}
                 
                data: [DONE]
                 
                 
                """;
        when(context.getResponseBody()).thenReturn(Buffer.buffer(response));

        String request = """
                {
                  "messages": [
                    {
                      "role": "system",
                      "content": ""
                    },
                    {
                      "role": "user",
                      "content": "How are you?"
                    }
                  ],
                  "max_tokens": 500,
                  "temperature": 1,
                  "stream": true
                }
                """;
        when(context.getRequestBody()).thenReturn(Buffer.buffer(request));

        assertEquals(new BigDecimal("6.5"), calculateCost(context.getDeployment(), context.getTokenUsage(), context.getRequestBody(), context.getResponseBody(), InterfaceType.OPENAI_CHAT_COMPLETIONS, null));
    }

    @Test
    public void testCalculate_LengthCost_Chat_StreamIsTrue_Error() {
        Model model = new Model();
        model.setType(ModelType.CHAT);
        Pricing pricing = new Pricing();
        pricing.setPrompt(flatRate("0.1"));
        pricing.setCompletion(flatRate("0.5"));
        pricing.setUnit("char_without_whitespace");
        model.setPricing(pricing);
        when(context.getDeployment()).thenReturn(model);

        String response = """
                data:   {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"role":"assistant"}}],"usage":null}
                 
                data:   {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":"this"}}],"usage":null}
                 
                data: {"error": { "message": "message", "type": "type", "param": "param", "code": "code" } }
                 
                 
                 
                data: {"id":"chatcmpl-7VfCSOSOS1gYQbDFiEMyh71RJSy1m","object":"chat.completion.chunk","created":1687780896,"model":"gpt-35-turbo","choices":[{"index":0,"finish_reason":null,"delta":{"content":"a text"}}],"usage":null}
                 
                data: [DONE]
                 
                 
                """;
        when(context.getResponseBody()).thenReturn(Buffer.buffer(response));

        String request = """
                {
                  "messages": [
                    {
                      "role": "system",
                      "content": ""
                    },
                    {
                      "role": "user",
                      "content": "How are you?"
                    }
                  ],
                  "max_tokens": 500,
                  "temperature": 1,
                  "stream": true
                }
                """;
        when(context.getRequestBody()).thenReturn(Buffer.buffer(request));

        assertEquals(new BigDecimal("5.5"), calculateCost(context.getDeployment(), context.getTokenUsage(), context.getRequestBody(), context.getResponseBody(), InterfaceType.OPENAI_CHAT_COMPLETIONS, null));
    }

    @Test
    public void testCalculate_LengthCost_EmbeddingInputIsArray() {
        Model model = new Model();
        model.setType(ModelType.EMBEDDING);
        Pricing pricing = new Pricing();
        pricing.setPrompt(flatRate("0.1"));
        pricing.setCompletion(flatRate("0.5"));
        pricing.setUnit("char_without_whitespace");
        model.setPricing(pricing);
        when(context.getDeployment()).thenReturn(model);

        String response = """
                {}
                """;
        when(context.getResponseBody()).thenReturn(Buffer.buffer(response));

        String request = """
                {
                  "input": ["text", "123"]
                }
                """;
        when(context.getRequestBody()).thenReturn(Buffer.buffer(request));

        assertEquals(new BigDecimal("0.7"), calculateCost(context.getDeployment(), context.getTokenUsage(), context.getRequestBody(), context.getResponseBody(), InterfaceType.OPENAI_CHAT_COMPLETIONS, null));
    }

    @Test
    public void testCalculate_LengthCost_EmbeddingInputIsString() {
        Model model = new Model();
        model.setType(ModelType.EMBEDDING);
        Pricing pricing = new Pricing();
        pricing.setPrompt(flatRate("0.1"));
        pricing.setCompletion(flatRate("0.5"));
        pricing.setUnit("char_without_whitespace");
        model.setPricing(pricing);
        when(context.getDeployment()).thenReturn(model);

        String response = """
                {}
                """;
        when(context.getResponseBody()).thenReturn(Buffer.buffer(response));

        String request = """
                {
                  "input": "text"
                }
                """;
        when(context.getRequestBody()).thenReturn(Buffer.buffer(request));

        assertEquals(new BigDecimal("0.4"), calculateCost(context.getDeployment(), context.getTokenUsage(), context.getRequestBody(), context.getResponseBody(), InterfaceType.OPENAI_CHAT_COMPLETIONS, null));
    }

    private static PricingRate node(String field, Operator operator, Object value, PricingRate ifTrue, PricingRate ifFalse) {
        Condition condition = new Condition();
        condition.setField(field);
        condition.setOperator(operator);
        condition.setValue(value);
        PricingRate pricingRate = new PricingRate();
        pricingRate.setTest(condition);
        pricingRate.setIfTrue(ifTrue);
        pricingRate.setIfFalse(ifFalse);
        return pricingRate;
    }

    /** Design doc §3: Anthropic claude-sonnet-4-5-style TTL x context-tier matrix, passthrough mode. */
    @Test
    public void testCalculate_DecisionTree_AnthropicTtlContextTierMatrix() {
        Model model = new Model();
        Pricing pricing = new Pricing();
        pricing.setUnit("token");
        pricing.setPrompt(flatRate("0.000003"));
        pricing.setCompletion(flatRate("0.000015"));
        pricing.setCacheRead(node("promptTokens", Operator.GT, 200000, flatRate("0.0000006"), flatRate("0.0000003")));
        pricing.setCacheWrite(node("promptTokens", Operator.GT, 200000,
                node("ttl", Operator.EQ, "1h", flatRate("0.000012"), flatRate("0.0000075")),
                node("ttl", Operator.EQ, "1h", flatRate("0.000006"), flatRate("0.00000375"))));
        model.setPricing(pricing);

        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setPromptTokens(250000);
        tokenUsage.setCompletionTokens(0);

        String response = """
                {
                  "usage": {
                    "input_tokens": 249500,
                    "cache_read_input_tokens": 400,
                    "cache_creation_input_tokens": 100,
                    "cache_creation": { "ephemeral_5m_input_tokens": 0, "ephemeral_1h_input_tokens": 100 },
                    "service_tier": "standard"
                  }
                }
                """;

        BigDecimal cost = calculateCost(model, tokenUsage, null, Buffer.buffer(response),
                InterfaceType.ANTHROPIC_MESSAGES, null);

        // base: (250000 - 400 - 100) * 0.000003
        // cacheRead: 400 * 0.0000006 (promptTokens>200000 -> the >200K leaf)
        // cacheWrite: 100 * 0.000012 (promptTokens>200000 && ttl==1h -> the above_1hr_above_200k leaf)
        BigDecimal expected = new BigDecimal("249500").multiply(new BigDecimal("0.000003"))
                .add(new BigDecimal("400").multiply(new BigDecimal("0.0000006")))
                .add(new BigDecimal("100").multiply(new BigDecimal("0.000012")));
        assertEquals(expected, cost);
    }

    /** Design doc §6: OpenAI gpt-5.6-style service-tier x context-tier matrix, passthrough mode. */
    @Test
    public void testCalculate_DecisionTree_OpenAiServiceTierContextTierMatrix() {
        Model model = new Model();
        Pricing pricing = new Pricing();
        pricing.setUnit("token");
        pricing.setPrompt(flatRate("0.0000025"));
        pricing.setCompletion(flatRate("0.00001"));
        pricing.setCacheWrite(node("promptTokens", Operator.GT, 272000,
                node("serviceTier", Operator.EQ, "flex", flatRate("0.00000625"), flatRate("0.0000125")),
                node("serviceTier", Operator.EQ, "flex", flatRate("0.000003125"),
                        node("serviceTier", Operator.EQ, "priority", flatRate("0.0000125"), flatRate("0.00000625")))));
        pricing.setCacheRead(node("promptTokens", Operator.GT, 272000,
                node("serviceTier", Operator.EQ, "flex", flatRate("0.0000005"), flatRate("0.000001")),
                node("serviceTier", Operator.EQ, "flex", flatRate("0.00000025"),
                        node("serviceTier", Operator.EQ, "priority", flatRate("0.000001"), flatRate("0.0000005")))));
        model.setPricing(pricing);

        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setPromptTokens(150000);
        tokenUsage.setCompletionTokens(200);

        String response = """
                {
                  "usage": {
                    "prompt_tokens": 150000,
                    "prompt_tokens_details": { "cached_tokens": 800, "cache_write_tokens": 50 },
                    "completion_tokens": 200
                  },
                  "service_tier": "flex"
                }
                """;

        BigDecimal cost = calculateCost(model, tokenUsage, null, Buffer.buffer(response),
                InterfaceType.OPENAI_CHAT_COMPLETIONS, null);

        // base: (150000 - 800 - 50) * promptRate; completion: 200 * completionRate
        // cacheRead: 800 * 0.00000025 (<=272k, flex leaf); cacheWrite: 50 * 0.000003125 (<=272k, flex leaf)
        BigDecimal expected = new BigDecimal("149150").multiply(new BigDecimal("0.0000025"))
                .add(new BigDecimal("200").multiply(new BigDecimal("0.00001")))
                .add(new BigDecimal("800").multiply(new BigDecimal("0.00000025")))
                .add(new BigDecimal("50").multiply(new BigDecimal("0.000003125")));
        assertEquals(expected, cost);
    }

    /** Design doc §7a: missing discriminator (service_tier absent), tree still configured. */
    @Test
    public void testCalculate_DecisionTree_MissingDiscriminatorFallsBackToIfFalseLeaf() {
        Model model = new Model();
        Pricing pricing = new Pricing();
        pricing.setUnit("token");
        pricing.setPrompt(flatRate("0.0000025"));
        pricing.setCompletion(flatRate("0.00001"));
        pricing.setCacheWrite(node("promptTokens", Operator.GT, 272000,
                node("serviceTier", Operator.EQ, "flex", flatRate("0.00000625"), flatRate("0.0000125")),
                node("serviceTier", Operator.EQ, "flex", flatRate("0.000003125"),
                        node("serviceTier", Operator.EQ, "priority", flatRate("0.0000125"), flatRate("0.00000625")))));
        model.setPricing(pricing);

        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setPromptTokens(150000);
        tokenUsage.setCompletionTokens(200);
        PromptTokensDetails details = new PromptTokensDetails();
        details.setCacheWriteTokens(50);
        tokenUsage.setPromptTokensDetails(details);

        String response = """
                {
                  "usage": {
                    "prompt_tokens": 150000,
                    "prompt_tokens_details": { "cached_tokens": 800, "cache_write_tokens": 50 },
                    "completion_tokens": 200
                  }
                }
                """;

        BigDecimal cost = calculateCost(model, tokenUsage, null, Buffer.buffer(response),
                InterfaceType.OPENAI_CHAT_COMPLETIONS, null);

        // serviceTier is absent -> every serviceTier test is a non-match -> bottoms out at the
        // <=272k, not-flex, not-priority leaf: 0.00000625
        BigDecimal expected = new BigDecimal("150000").subtract(new BigDecimal("800")).subtract(new BigDecimal("50"))
                .multiply(new BigDecimal("0.0000025"))
                .add(new BigDecimal("200").multiply(new BigDecimal("0.00001")))
                .add(new BigDecimal("800").multiply(new BigDecimal("0.0000025"))) // cacheRead unset -> promptRate
                .add(new BigDecimal("50").multiply(new BigDecimal("0.00000625")));
        assertEquals(expected, cost);
    }

    /** Design doc §7b: no usable usage source at all (no custom_fields.upstream_usage, no native usage). */
    @Test
    public void testCalculate_DecisionTree_NoUsableUsageSourceFallsBackToPromptTokensDetails() {
        Model model = new Model();
        Pricing pricing = new Pricing();
        pricing.setUnit("token");
        pricing.setPrompt(flatRate("0.1"));
        pricing.setCompletion(flatRate("0.5"));
        pricing.setCacheRead(node("serviceTier", Operator.EQ, "flex", flatRate("0.01"), flatRate("0.02")));
        model.setPricing(pricing);

        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setPromptTokens(10);
        tokenUsage.setCompletionTokens(10);
        PromptTokensDetails details = new PromptTokensDetails();
        details.setCachedTokens(4);
        tokenUsage.setPromptTokensDetails(details);

        BigDecimal cost = calculateCost(model, tokenUsage, null, null,
                InterfaceType.OPENAI_CHAT_COMPLETIONS, null);

        // no responseBody at all -> counter falls back to PromptTokensDetails.cachedTokens=4,
        // rate resolution never matches serviceTier -> falls back to ifFalse=0.02
        BigDecimal expected = new BigDecimal("6").multiply(new BigDecimal("0.1"))
                .add(new BigDecimal("10").multiply(new BigDecimal("0.5")))
                .add(new BigDecimal("4").multiply(new BigDecimal("0.02")));
        assertEquals(expected, cost);
    }

    /** Design doc §4: translation-mode parity - same price as the passthrough §3 case for a byte-identical envelope. */
    @Test
    public void testCalculate_DecisionTree_TranslationModeParityWithPassthrough() {
        Model model = new Model();
        Pricing pricing = new Pricing();
        pricing.setUnit("token");
        pricing.setPrompt(flatRate("0.000003"));
        pricing.setCompletion(flatRate("0.000015"));
        pricing.setCacheRead(node("promptTokens", Operator.GT, 200000, flatRate("0.0000006"), flatRate("0.0000003")));
        pricing.setCacheWrite(node("promptTokens", Operator.GT, 200000,
                node("ttl", Operator.EQ, "1h", flatRate("0.000012"), flatRate("0.0000075")),
                node("ttl", Operator.EQ, "1h", flatRate("0.000006"), flatRate("0.00000375"))));
        model.setPricing(pricing);

        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setPromptTokens(250000);
        tokenUsage.setCompletionTokens(0);

        String translatedResponse = """
                {
                  "usage": { "prompt_tokens": 250000, "prompt_tokens_details": { "cached_tokens": 400, "cache_write_tokens": 100 } },
                  "custom_fields": {
                    "upstream_usage": {
                      "interface": "anthropicMessages",
                      "usage": {
                        "input_tokens": 249500,
                        "cache_read_input_tokens": 400,
                        "cache_creation_input_tokens": 100,
                        "cache_creation": { "ephemeral_5m_input_tokens": 0, "ephemeral_1h_input_tokens": 100 },
                        "service_tier": "standard"
                      }
                    }
                  }
                }
                """;

        BigDecimal translationCost = calculateCost(model, tokenUsage, null, Buffer.buffer(translatedResponse),
                InterfaceType.OPENAI_CHAT_COMPLETIONS, null);

        BigDecimal expected = new BigDecimal("249500").multiply(new BigDecimal("0.000003"))
                .add(new BigDecimal("400").multiply(new BigDecimal("0.0000006")))
                .add(new BigDecimal("100").multiply(new BigDecimal("0.000012")));
        assertEquals(expected, translationCost);
    }

    private static Model cacheWriteTtlModel() {
        Model model = new Model();
        Pricing pricing = new Pricing();
        pricing.setUnit("token");
        pricing.setPrompt(flatRate("0.000003"));
        pricing.setCompletion(flatRate("0.000015"));
        pricing.setCacheRead(flatRate("0.0000003"));
        pricing.setCacheWrite(node("ttl", Operator.EQ, "1h", flatRate("0.000006"), flatRate("0.00000375")));
        model.setPricing(pricing);
        return model;
    }

    private static TokenUsage tokenUsage(long promptTokens, long completionTokens) {
        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setPromptTokens(promptTokens);
        tokenUsage.setCompletionTokens(completionTokens);
        return tokenUsage;
    }

    private static BigDecimal expectedAnthropicCost(long baseTokens, long completionTokens, long writes1h, long writes5m) {
        return new BigDecimal(baseTokens).multiply(new BigDecimal("0.000003"))
                .add(new BigDecimal(completionTokens).multiply(new BigDecimal("0.000015")))
                .add(new BigDecimal(writes1h).multiply(new BigDecimal("0.000006")))
                .add(new BigDecimal(writes5m).multiply(new BigDecimal("0.00000375")));
    }

    @Test
    public void testCalculate_AnthropicMixedTtlCacheWritesArePricedPerBucket() {
        String response = """
                {
                  "usage": {
                    "input_tokens": 10,
                    "cache_creation_input_tokens": 50000,
                    "cache_creation": { "ephemeral_1h_input_tokens": 20000, "ephemeral_5m_input_tokens": 30000 },
                    "cache_read_input_tokens": 0,
                    "output_tokens": 100
                  }
                }
                """;

        BigDecimal cost = calculateCost(cacheWriteTtlModel(), tokenUsage(50010, 100), null,
                Buffer.buffer(response), InterfaceType.ANTHROPIC_MESSAGES, null);

        // cacheWrite: 20000 * 0.000006 + 30000 * 0.00000375 = 0.2325
        assertEquals(0, expectedAnthropicCost(10, 100, 20000, 30000).compareTo(cost));
        assertEquals(0, new BigDecimal("0.23403").compareTo(cost));
    }

    @Test
    public void testCalculate_AnthropicCacheWritesNotCoveredByCacheWriteBucketsArePricedWithoutTtl() {
        String partialBreakdown = """
                {
                  "usage": {
                    "input_tokens": 10,
                    "cache_creation_input_tokens": 50000,
                    "cache_creation": { "ephemeral_1h_input_tokens": 20000, "ephemeral_5m_input_tokens": 10000 }
                  }
                }
                """;
        String noBreakdown = """
                { "usage": { "input_tokens": 10, "cache_creation_input_tokens": 50000 } }
                """;

        BigDecimal partial = calculateCost(cacheWriteTtlModel(), tokenUsage(50010, 100), null,
                Buffer.buffer(partialBreakdown), InterfaceType.ANTHROPIC_MESSAGES, null);
        BigDecimal none = calculateCost(cacheWriteTtlModel(), tokenUsage(50010, 100), null,
                Buffer.buffer(noBreakdown), InterfaceType.ANTHROPIC_MESSAGES, null);

        // the 20000 uncovered tokens have no ttl and fall to the ifFalse rate, as does the whole write without a breakdown
        assertEquals(0, expectedAnthropicCost(10, 100, 20000, 30000).compareTo(partial));
        assertEquals(0, expectedAnthropicCost(10, 100, 0, 50000).compareTo(none));
    }

    @Test
    public void testCalculate_AnthropicCacheWriteBucketsAreNeverBilledBeyondTheCacheWriteTotal() {
        String inconsistent = """
                {
                  "usage": {
                    "input_tokens": 10,
                    "cache_creation_input_tokens": 20000,
                    "cache_creation": { "ephemeral_1h_input_tokens": 20000, "ephemeral_5m_input_tokens": 30000 }
                  }
                }
                """;

        BigDecimal cost = calculateCost(cacheWriteTtlModel(), tokenUsage(20010, 100), null,
                Buffer.buffer(inconsistent), InterfaceType.ANTHROPIC_MESSAGES, null);

        // the longest-TTL bucket is served first, so the 5m bucket is the one cut
        assertEquals(0, expectedAnthropicCost(10, 100, 20000, 0).compareTo(cost));
    }

    @Test
    public void testCalculate_AnthropicMixedTtlCacheWritesInTranslationMode() {
        String translatedResponse = """
                {
                  "usage": { "prompt_tokens": 50010, "prompt_tokens_details": { "cache_write_tokens": 50000 } },
                  "custom_fields": {
                    "upstream_usage": {
                      "interface": "anthropicMessages",
                      "usage": {
                        "input_tokens": 10,
                        "cache_creation_input_tokens": 50000,
                        "cache_creation": { "ephemeral_1h_input_tokens": 20000, "ephemeral_5m_input_tokens": 30000 }
                      }
                    }
                  }
                }
                """;

        BigDecimal cost = calculateCost(cacheWriteTtlModel(), tokenUsage(50010, 100), null,
                Buffer.buffer(translatedResponse), InterfaceType.OPENAI_CHAT_COMPLETIONS, null);

        assertEquals(0, expectedAnthropicCost(10, 100, 20000, 30000).compareTo(cost));
    }

    @Test
    public void testCalculate_ResponsesCacheWritesArePricedPerTtl() {
        Model model = new Model();
        Pricing pricing = new Pricing();
        pricing.setUnit("token");
        pricing.setPrompt(flatRate("1"));
        pricing.setCacheWrite(node("ttl", Operator.EQ, "12h", flatRate("2.5"), flatRate("1.25")));
        model.setPricing(pricing);
        String response = """
                {"usage":{"input_tokens":7000,"input_tokens_details":{"cache_write_tokens":7000,
                  "cache_write_tokens_details":{"ttl_30m_tokens":3000,"ttl_12h_tokens":4000}}}}
                """;

        BigDecimal cost = calculateCost(model, tokenUsage(7000, 0), null,
                Buffer.buffer(response), InterfaceType.OPENAI_RESPONSES, null);
        assertEquals(0, new BigDecimal("13750").compareTo(cost));
    }

    private static Pricing gpt56TerraStylePricing() {
        Pricing pricing = new Pricing();
        pricing.setUnit("token");
        pricing.setPrompt(node("promptTokens", Operator.GT, 272000, flatRate("0.000004"), flatRate("0.000002")));
        pricing.setCompletion(node("promptTokens", Operator.GT, 272000, flatRate("0.000018"), flatRate("0.000012")));
        pricing.setCacheRead(node("promptTokens", Operator.GT, 272000, flatRate("0.0000004"), flatRate("0.0000002")));
        pricing.setCacheWrite(node("promptTokens", Operator.GT, 272000, flatRate("0.000005"), flatRate("0.0000025")));
        return pricing;
    }

    /** All four rate types are decision trees keyed off the same promptTokens>272000 threshold. */
    @Test
    public void testCalculate_DecisionTree_AllFourRateTypesBelowThreshold() {
        Model model = new Model();
        model.setPricing(gpt56TerraStylePricing());

        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setPromptTokens(100000);
        tokenUsage.setCompletionTokens(1000);

        String response = """
                {
                  "usage": {
                    "prompt_tokens": 100000,
                    "prompt_tokens_details": { "cached_tokens": 2000, "cache_write_tokens": 500 },
                    "completion_tokens": 1000
                  }
                }
                """;

        BigDecimal cost = calculateCost(model, tokenUsage, null, Buffer.buffer(response),
                InterfaceType.OPENAI_CHAT_COMPLETIONS, null);

        BigDecimal expected = new BigDecimal("100000").subtract(new BigDecimal("2000")).subtract(new BigDecimal("500"))
                .multiply(new BigDecimal("0.000002"))
                .add(new BigDecimal("1000").multiply(new BigDecimal("0.000012")))
                .add(new BigDecimal("2000").multiply(new BigDecimal("0.0000002")))
                .add(new BigDecimal("500").multiply(new BigDecimal("0.0000025")));
        assertEquals(expected, cost);
    }

    /** Same config as above, but promptTokens crosses the 272000 threshold, so every rate uses its "ifTrue" tier. */
    @Test
    public void testCalculate_DecisionTree_AllFourRateTypesAboveThreshold() {
        Model model = new Model();
        model.setPricing(gpt56TerraStylePricing());

        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setPromptTokens(300000);
        tokenUsage.setCompletionTokens(1000);

        String response = """
                {
                  "usage": {
                    "prompt_tokens": 300000,
                    "prompt_tokens_details": { "cached_tokens": 2000, "cache_write_tokens": 500 },
                    "completion_tokens": 1000
                  }
                }
                """;

        BigDecimal cost = calculateCost(model, tokenUsage, null, Buffer.buffer(response),
                InterfaceType.OPENAI_CHAT_COMPLETIONS, null);

        BigDecimal expected = new BigDecimal("300000").subtract(new BigDecimal("2000")).subtract(new BigDecimal("500"))
                .multiply(new BigDecimal("0.000004"))
                .add(new BigDecimal("1000").multiply(new BigDecimal("0.000018")))
                .add(new BigDecimal("2000").multiply(new BigDecimal("0.0000004")))
                .add(new BigDecimal("500").multiply(new BigDecimal("0.000005")));
        assertEquals(expected, cost);
    }

    @Test
    public void testCalculate_LengthCost_ModerationCountsMessagesAsChat() {
        Model model = new Model();
        model.setType(ModelType.MODERATION);
        Pricing pricing = new Pricing();
        pricing.setPrompt(flatRate("0.1"));
        pricing.setCompletion(flatRate("0.5"));
        pricing.setUnit("char_without_whitespace");
        model.setPricing(pricing);

        String response = """
                {
                   "choices": [
                     {
                       "index": 0,
                       "finish_reason": "stop",
                       "message": {
                         "role": "assistant",
                         "content": "A file is a named collection."
                       }
                     }
                   ],
                   "object": "chat.completion"
                 }
                """;
        String request = """
                {
                  "messages": [
                    {
                      "role": "user",
                      "content": "How are you?"
                    }
                  ]
                }
                """;

        BigDecimal cost = calculateCost(model, null, Buffer.buffer(request), Buffer.buffer(response),
                InterfaceType.OPENAI_CHAT_COMPLETIONS, null);

        assertEquals(new BigDecimal("13.0"), cost);
    }
}
