package com.epam.aidial.core.server.token;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.math.BigDecimal;
import java.util.Map;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class TokenUsage {
    @JsonAlias({"output_tokens", "completion_tokens", "completionTokens"})
    private long completionTokens;
    @JsonAlias({"input_tokens", "prompt_tokens", "promptTokens"})
    private long promptTokens;
    @JsonAlias({"total_tokens", "totalTokens"})
    private long totalTokens;
    @JsonAlias({"input_tokens_details", "prompt_tokens_details", "promptsTokenDetails"})
    private PromptTokensDetails promptTokensDetails;
    @JsonAlias({"output_tokens_details", "completion_tokens_details", "completionTokensDetails"})
    private CompletionTokensDetails completionTokensDetails;

    private BigDecimal cost;
    private BigDecimal aggCost;
    /**
     * A model call's cache-write tokens by cache TTL, as pricing splits them (see {@code CacheWriteSplit}); null when the
     * usage reports no split. Only the analytics row writes it: it is neither read from a body nor sent to a client.
     */
    @JsonIgnore
    private Map<String, Long> cacheWriteTokensByTtl;
    @JsonIgnore
    private Long cacheWriteTokensForAnalytics;
    /**
     * The rates per token Core priced a model call at, null unless Core priced it per token at a positive cost. Only the
     * analytics row writes it: it is neither read from a body nor sent to a client.
     */
    @JsonIgnore
    private AppliedRates rates;

    public boolean isEmpty() {
        return completionTokens == 0 && promptTokens == 0 && totalTokens == 0
                && promptTokensDetails == null && completionTokensDetails == null;
    }

    public void increase(TokenUsage other) {
        if (other == null) {
            return;
        }
        completionTokens += other.completionTokens;
        promptTokens += other.promptTokens;
        totalTokens += other.totalTokens;
        if (promptTokensDetails == null) {
            promptTokensDetails = other.promptTokensDetails;
        } else {
            promptTokensDetails.increase(other.promptTokensDetails);
        }
        if (completionTokensDetails == null) {
            completionTokensDetails = other.completionTokensDetails;
        } else {
            completionTokensDetails.increase(other.completionTokensDetails);
        }
        increaseAggCost(other.aggCost);
    }

    /**
     * Overwrites every field from {@code other} except {@code aggCost}, which keeps
     * accumulating - an ancestor may have already rolled a descendant's cost into this
     * span before its own deployment self-reports.
     */
    public void assign(TokenUsage other) {
        if (other == null) {
            return;
        }
        completionTokens = other.completionTokens;
        promptTokens = other.promptTokens;
        totalTokens = other.totalTokens;
        promptTokensDetails = other.promptTokensDetails;
        completionTokensDetails = other.completionTokensDetails;
        cacheWriteTokensByTtl = other.cacheWriteTokensByTtl;
        cacheWriteTokensForAnalytics = other.cacheWriteTokensForAnalytics;
        cost = other.cost;
        rates = other.rates;
        increaseAggCost(other.aggCost);
    }

    public void increaseAggCost(BigDecimal val) {
        if (val == null) {
            return;
        }
        if (aggCost == null) {
            aggCost = val;
        } else {
            aggCost = aggCost.add(val);
        }
    }

    @Override
    public String toString() {
        return "completion=" + completionTokens
                + ", prompt=" + promptTokens
                + (promptTokensDetails != null ? ", cached_prompt=" + promptTokensDetails.getCachedTokens()
                        + ", cache_write=" + promptTokensDetails.getCacheWriteTokens() : "")
                + (completionTokensDetails != null ? ", reasoning=" + completionTokensDetails.getReasoningTokens() : "")
                + ", total=" + totalTokens;
    }
}