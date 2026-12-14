package com.epam.aidial.core.config;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import lombok.Data;
import lombok.experimental.Accessors;

import java.util.Set;

/**
 * A declared resource dependency: a request, not a grant. The record carries no access of its
 * own — at request start Core verifies the initiator's reach and the required consent,
 * and only then bakes the grant into the per-request key the app already holds. A delegated link
 * ({@link #delegate}) is the exception: a grant by the holder's own authority.
 */
@Data
@Accessors(chain = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public class ResourceDependency {

    public static final String KIND = "dial.resourceLink";

    private String kind;

    @JsonAlias({"linkId", "link_id"})
    private String linkId;

    private Target target;

    /** The access types this dependency requests: READ and/or WRITE. */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    private Set<ResourceAccessType> access = Set.of();

    /**
     * When {@code true}, an unresolvable or unconsented dependency fails the call with an explicit
     * 403 instead of degrading silently. Not allowed on the star ({@code *}): a write answers 400; a config file ignores it.
     */
    @JsonInclude(JsonInclude.Include.NON_DEFAULT)
    private boolean required;

    /**
     * When {@code true}, the entry is a delegated link: a right the holder gives its callers to call the target,
     * whatever their rights on it. It is never resolved as a request.
     */
    @JsonInclude(JsonInclude.Include.NON_DEFAULT)
    private boolean delegate;

    @Data
    @Accessors(chain = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public static class Target {

        /**
         * A DIAL resource URL in one of two forms:
         * <ul>
         *   <li>{@code <type>/<bucket>/<path>}, a concrete bucket: {@code files/public/policies/}</li>
         *   <li>{@code <type>/{current-user}/<path>}, the calling user's own bucket: {@code skills/{current-user}/}</li>
         * </ul>
         */
        private String url;
    }
}
