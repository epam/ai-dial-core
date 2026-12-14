package com.epam.aidial.core.server.data.consent;

import com.epam.aidial.core.config.ResourceAccessType;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;
import lombok.experimental.Accessors;

import java.util.List;
import java.util.Set;

/** What covers an application's resource entries for the caller. */
@Data
@Accessors(chain = true)
public class ResourceConsentStatus {

    /**
     * The application's name, in an entry of {@code dependencyResourceConsentStatus}, where the key may name an alias;
     * null for the called application's own status.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String application;

    /** The administrator's approval of the application's current list holds. */
    private boolean adminConsented;

    /** One per declared request entry, and one for a consented star the list does not declare. */
    private List<Entry> entries;

    @Data
    @Accessors(chain = true)
    public static class Entry {

        /** As declared, or `*`. */
        private String url;

        /** The rights declared; for a star the list does not declare, the rights consented. */
        private Set<ResourceAccessType> access;

        /** The rights the caller consented to. */
        private Set<ResourceAccessType> consented;

        /** The rights the application gets for the caller. */
        private Set<ResourceAccessType> covered;

        /** True for an entry other than the star declared {@code required}; left out otherwise. */
        @JsonInclude(JsonInclude.Include.NON_DEFAULT)
        private boolean required;
    }
}
