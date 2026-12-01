package com.epam.aidial.core.config;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

/**
 * The one budget a key is bound to: the policy, by its path under {@code policies}, and the cost object the key's
 * calls are charged to. Core derives the key's assignment from it.
 */
@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class KeyBudget {
    private String policy;
    private String costObject;
}
