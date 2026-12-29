package com.epam.aidial.core.server.data.consent;

import lombok.Data;

import java.util.List;

/** The resource entries a user consents to; a later decision sets the rights of the URLs it names. */
@Data
public class ResourceConsentDecision {

    /** Each entry's `url` as the application declares it, or `*` for the star, with the rights consented. */
    private List<Consent.ResourceEntry> entries;
}
