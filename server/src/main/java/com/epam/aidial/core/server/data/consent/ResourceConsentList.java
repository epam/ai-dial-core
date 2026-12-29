package com.epam.aidial.core.server.data.consent;

import java.util.List;

/**
 * The caller's resource consents.
 *
 * @param resourceConsents one per application consented to
 */
public record ResourceConsentList(List<Item> resourceConsents) {

    /**
     * @param application the application's name, as {@code DELETE /v1/consent/{id}} takes it
     * @param entries     the consented entries
     * @param stale       the record covers no call: its application is gone or re-created
     */
    public record Item(String application, List<Consent.ResourceEntry> entries, boolean stale) {
    }
}
