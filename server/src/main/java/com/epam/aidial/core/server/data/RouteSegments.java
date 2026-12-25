package com.epam.aidial.core.server.data;

import com.epam.aidial.core.config.ServiceAccount;
import lombok.experimental.UtilityClass;

/**
 * Regex fragments the route templates share.
 */
@UtilityClass
class RouteSegments {

    /**
     * The bucket segment of a resource URL: an encrypted bucket name (Base58, no dash), or the plain id of a service
     * account.
     */
    static final String USER_OR_SERVICE_ACCOUNT_BUCKET = "[a-zA-Z0-9]+|" + ServiceAccount.ID_REGEX;
}
