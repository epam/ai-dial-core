package com.epam.aidial.core.server.token;

import com.epam.aidial.core.config.InterfaceDefinition;
import com.epam.aidial.core.server.util.JsonUtil;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.buffer.Buffer;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@UtilityClass
public class TokenUsageParser {

    public TokenUsage parse(Buffer body) {
        try {
            return parseUsage(body);
        } catch (Throwable e) {
            log.warn("Can't parse token usage: {}", e.getMessage());
            return null;
        }
    }

    /**
     * The usage of an answer of an {@link InterfaceDefinition}, read where the definition says, or null when the answer
     * reports none of its token counters.
     */
    public TokenUsage parse(InterfaceDefinition.UsagePaths usage, Buffer body) {
        JsonNode answer = JsonUtil.tryParse(body.getBytes());
        if (answer.at(usage.promptTokens()).isMissingNode() && answer.at(usage.completionTokens()).isMissingNode()
                && answer.at(usage.totalTokens()).isMissingNode()) {
            return null;
        }
        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setPromptTokens(usage.promptTokens(answer));
        tokenUsage.setCompletionTokens(usage.completionTokens(answer));
        tokenUsage.setTotalTokens(usage.totalTokens(answer));
        long cachedTokens = usage.cachedReadTokens(answer);
        long cacheWriteTokens = usage.cachedWriteTokens(answer);
        if (cachedTokens > 0 || cacheWriteTokens > 0) {
            PromptTokensDetails details = new PromptTokensDetails();
            details.setCachedTokens(cachedTokens);
            details.setCacheWriteTokens(cacheWriteTokens);
            tokenUsage.setPromptTokensDetails(details);
        }
        return tokenUsage;
    }

    private TokenUsage parseUsage(Buffer body) {
        int index = findUsage(body);
        if (index < 0) {
            return null;
        }

        Buffer slice = body.slice(index, body.length());

        return ProxyUtil.convertToObject(slice, TokenUsage.class);
    }

    private int findUsage(Buffer body) {
        String token = "\"usage\"";

        search:
        for (int i = body.length() - token.length(); i >= 0; i--) {
            int j = i;

            for (int k = 0; k < token.length(); k++, j++) {
                if (body.getByte(j) != token.charAt(k)) {
                    continue search;
                }
            }

            while (j < body.length()) {
                byte b = body.getByte(j++);
                if (b == ':') {
                    break;
                }

                if (!isWhiteSpace(b)) {
                    continue search;
                }
            }

            for (; j < body.length(); j++) {
                byte b = body.getByte(j);
                if (b == '{') {
                    return j;
                }

                if (!isWhiteSpace(b)) {
                    continue search;
                }
            }
        }

        return -1;
    }

    private boolean isWhiteSpace(byte b) {
        return switch (b) {
            case ' ', '\n', '\t', '\r' -> true;
            default -> false;
        };
    }

}