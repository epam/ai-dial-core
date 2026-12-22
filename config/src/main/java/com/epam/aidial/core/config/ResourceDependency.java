package com.epam.aidial.core.config;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import lombok.Data;
import lombok.experimental.Accessors;

import java.util.Set;

/**
 * A declared resource dependency — a request, not a grant. Core checks approval or user consent and the initiator's
 * reach before adding an entry to the application's per-request key. An ungranted entry never prevents the call from
 * starting. A valid delegated link is separate: it grants only permitted READ by the holder's authority. The legacy
 * {@code required} property is unsupported and ignored regardless of presence or JSON value; Core accepts and discards
 * it from model serialization and application/consent API output. Raw system-export/import payloads remain unchanged.
 */
@Data
@Accessors(chain = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@JsonIgnoreProperties("required")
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
