package com.epam.aidial.core.server.data.consent;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

/**
 * Fields a client may echo from the consent answer, such as {@code resourceConsentStatus}, are ignored: a resource
 * consent is given only through {@code resourceConsent}.
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class AcceptConsentRequest {

    /** The deployment consent document, as {@code GET /v1/consent/{id}} returns it. */
    private Consent consent;

    /** The user's decision on the application's resource entries. */
    private ResourceConsentDecision resourceConsent;
}
