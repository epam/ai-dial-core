package com.epam.aidial.core.server.data.consent;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * @param consent               the deployment consent document; for an application, also when accepted
 * @param accepted              the stored deployment consent covers the document, or nothing requires one
 * @param resourceConsentStatus what covers the application's resource entries for the caller; null for other deployments
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ReviewConsentResponse(Consent consent, boolean accepted, ResourceConsentStatus resourceConsentStatus) {
}
