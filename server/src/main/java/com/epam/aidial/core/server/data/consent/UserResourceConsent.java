package com.epam.aidial.core.server.data.consent;

import lombok.Data;
import lombok.experimental.Accessors;

import java.util.ArrayList;
import java.util.List;

/**
 * A user's consent to an application's resource dependencies: the consented entries, and the creation time of the
 * application they were given to (null for an application without one, which is matched by its name).
 */
@Data
@Accessors(chain = true)
public class UserResourceConsent {
    private Long createdAt;
    private List<Consent.ResourceEntry> entries = new ArrayList<>();
}
