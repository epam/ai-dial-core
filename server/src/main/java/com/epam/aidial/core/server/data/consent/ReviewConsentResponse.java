package com.epam.aidial.core.server.data.consent;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Map;

/**
 * @param consent                           the deployment consent document; for an application, also when accepted
 * @param accepted                          the stored deployment consent covers the document, or nothing requires one; it
 *                                          says nothing about resources, which the two statuses show
 * @param resourceConsentStatus             what covers the application's resource entries for the caller; null for other deployments
 * @param dependencyResourceConsentStatus   the same for each application of the declared chain other than this one and its
 *                                          alias target, that the caller may call with their own rights; keyed by the id
 *                                          the chain declares it under (an alias's included), the one to post to
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ReviewConsentResponse(Consent consent, boolean accepted, ResourceConsentStatus resourceConsentStatus,
                                    @JsonInclude(JsonInclude.Include.NON_EMPTY)
                                    Map<String, ResourceConsentStatus> dependencyResourceConsentStatus) {
}
