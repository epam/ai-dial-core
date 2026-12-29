package com.epam.aidial.core.server.limiter.budget;

import com.epam.aidial.core.config.Key;
import com.epam.aidial.core.server.security.ExtractedClaims;

import java.util.List;
import java.util.Objects;
import javax.annotation.Nullable;

/**
 * The caller a budget's subject is matched against and whose slice it charges: a JWT caller by its claims, or an
 * API key caller by its key id and the key's roles.
 *
 * @param claims   the root initiator's claims, null for a key caller
 * @param keyId    the root key's id, null for a JWT caller
 * @param keyRoles the root key's roles, empty for a JWT caller
 */
public record BudgetCaller(@Nullable ExtractedClaims claims, @Nullable String keyId, List<String> keyRoles) {

    /**
     * The prefix of a key caller's per-key folder in the counter rows.
     */
    public static final String KEY_SUBJECT_PREFIX = "key:";

    // "key:" percent encoded once more than the path, colon included: a stored element with a colon and no letter scheme
    // before it does not parse
    private static final String ESCAPED_KEY_SUBJECT_PREFIX = "%6Bey%3A";

    public static BudgetCaller ofClaims(ExtractedClaims claims) {
        return new BudgetCaller(Objects.requireNonNull(claims), null, List.of());
    }

    public static BudgetCaller ofKey(String keyId, List<String> keyRoles) {
        return new BudgetCaller(null, Objects.requireNonNull(keyId), List.copyOf(keyRoles));
    }

    public boolean isKey() {
        return claims == null;
    }

    /**
     * The caller's per-key folder in the counter rows: the user id, or {@code key:<name>} for the key
     * {@code keys/platform/<name>}.
     */
    public String resolveSubjectId() {
        if (isKey()) {
            // a path element cannot hold the id's "/", and every id starts with the same prefix
            return KEY_SUBJECT_PREFIX + (keyId.startsWith(Key.ID_PREFIX) ? keyId.substring(Key.ID_PREFIX.length()) : keyId);
        }
        String userId = claims.userId();
        // percent encoded once more than the path, as BudgetCounterStore stores a subject called "_", so that a user
        // spelled like a key is kept apart from the key
        return userId.startsWith(KEY_SUBJECT_PREFIX) ? ESCAPED_KEY_SUBJECT_PREFIX + userId.substring(KEY_SUBJECT_PREFIX.length()) : userId;
    }

    /**
     * Who a log line names: the user id, or the key id.
     */
    public String resolveLogName() {
        return isKey() ? keyId : claims.userId();
    }
}
