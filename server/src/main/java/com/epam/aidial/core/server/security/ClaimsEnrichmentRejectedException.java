package com.epam.aidial.core.server.security;

/**
 * The enrichment of a token's claims rejected the caller: the service answered 401, or it failed under
 * {@code onFailure: reject}. The token is the provider's own, so no other provider may accept it instead.
 */
class ClaimsEnrichmentRejectedException extends RuntimeException {

    ClaimsEnrichmentRejectedException(String message, Throwable cause) {
        super(message, cause);
    }
}
