package com.epam.aidial.core.server.data;

import com.epam.aidial.core.config.ResourceAccessType;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Set;

/**
 * The star a per-request key carries: the rights it was covered with when the key was issued, and the record that
 * covered it, which every request made with the key reads again.
 *
 * @param access    the star's rights
 * @param coveredBy the record that covered it
 */
public record InitiatorAccess(Set<ResourceAccessType> access, CoveredBy coveredBy) {

    public enum CoveredBy {
        /** The user's own consent to the application's resources. */
        @JsonProperty("user") USER,
        /** The administrator's approval of the application's list. */
        @JsonProperty("admin") ADMIN
    }
}
