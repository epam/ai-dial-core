package com.epam.aidial.core.server.config;

import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Key;
import com.epam.aidial.core.config.KeyBudget;
import com.epam.aidial.core.config.SpendingLimitMode;
import com.epam.aidial.core.config.policy.CostObjectIndex;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.annotation.Nullable;

/**
 * Pure-function {@link Key} validation shared by every path that can create/update a project key:
 * single-entity {@code PUT} ({@code ConfigResourceController}), batch apply/precheck
 * ({@code ConfigApplyService}, {@code ConfigValidationService}), and the full-rebuild loader
 * ({@code ApiKeyStore}). Each method returns an error message, or {@code null} if valid.
 *
 * <p>Not covered here: {@code ApiKeyStore}'s blank-{@code key} handling (file keys back-fill it
 * from the map key after validation), and the warn-only collision checks in {@code ApiKeyStore}'s
 * rebuild and {@code MergedConfigStore}'s replica path — both algorithmically different from
 * {@link #isKeySecretChangedAndTakenByAnotherKey} and can't reject anyway. The replica path still
 * calls that method directly for its own warn-only purposes.
 */
public final class KeyValidator {

    private KeyValidator() {
    }

    /**
     * A key id must be {@code keys/platform/<name>} with a name that can be one path element of a budget counter.
     *
     * @param id null when the key has none, which is valid
     */
    public static String validateId(@Nullable String id) {
        if (id == null) {
            return null;
        }
        String name = id.startsWith(Key.ID_PREFIX) ? id.substring(Key.ID_PREFIX.length()) : "";
        if (!ConfigPostProcessor.ENTITY_NAME_PATTERN.matcher(name).matches() || name.indexOf('%') >= 0) {
            return "Key id '" + id + "' must be " + Key.ID_PREFIX + "<name>, the name matching "
                    + ConfigPostProcessor.ENTITY_NAME_PATTERN.pattern() + " without %";
        }
        return null;
    }

    /**
     * Checks the ids of the file keys: each well formed, no two alike. The map key is the secret, so it is never
     * named in a message.
     */
    public static String validateFileKeyIds(Map<String, Key> fileKeysBySecret) {
        Set<String> ids = new HashSet<>();
        for (Key key : fileKeysBySecret.values()) {
            if (key == null) {
                continue;
            }
            String error = validateBudgetShape(key.getBudget());
            if (error == null && key.getBudget() != null && key.getId() == null) {
                error = "A file key of project " + key.getProject() + " has a budget but no id";
            }
            if (error != null) {
                return error;
            }
            if (key.getId() == null) {
                continue;
            }
            error = validateId(key.getId());
            if (error != null) {
                return error;
            }
            if (!ids.add(key.getId())) {
                return "Two file keys have the id '" + key.getId() + "'";
            }
        }
        return null;
    }

    /**
     * The binding's own shape: a policy path and one cost object name.
     *
     * @param budget null when the key has none, which is valid here
     */
    public static String validateBudgetShape(@Nullable KeyBudget budget) {
        if (budget == null) {
            return null;
        }
        if (StringUtils.isBlank(budget.getPolicy()) || StringUtils.isBlank(budget.getCostObject())) {
            return "budget must have a non-blank policy and costObject";
        }
        String costObject = budget.getCostObject();
        if (costObject.contains("/") || costObject.contains("%") || !ConfigPostProcessor.ENTITY_NAME_PATTERN.matcher(costObject).matches()) {
            return "budget.costObject '" + costObject + "' must be one cost object name";
        }
        return null;
    }

    /**
     * While spending limits are on, every key written must be bound.
     */
    public static String validateBudgetRequired(Key key, SpendingLimitMode mode) {
        if (key.getBudget() == null && mode != SpendingLimitMode.OFF) {
            return "budget is required while spendingLimits.mode is " + mode.toValue();
        }
        return null;
    }

    /**
     * The keys bound to no budget: without a binding, or without an id to derive its instance from. A file key whose
     * secret a key of the API also holds, as after its migration, is not counted: the API's key stands for it.
     *
     * @param keysByMapKey the merged keys: a file key by its secret, a key of the API by its canonical id
     * @return the key ids, or "a file key of project ..." for a key without one; never a secret
     */
    public static List<String> findUnboundKeys(Map<String, Key> keysByMapKey) {
        Set<String> apiSecrets = collectApiSecrets(keysByMapKey);
        List<String> unbound = new ArrayList<>();
        keysByMapKey.forEach((mapKey, key) -> {
            if (key == null || (!mapKey.startsWith(Key.ID_PREFIX) && apiSecrets.contains(mapKey))) {
                return;
            }
            if (CostObjectIndex.resolveKeyInstanceId(key) == null) {
                unbound.add(key.getId() != null ? key.getId() : "a file key of project " + key.getProject());
            }
        });
        unbound.sort(null);
        return unbound;
    }

    /**
     * How many file keys have no id; a migrated one is left out, as in {@link #findUnboundKeys}.
     */
    public static int countFileKeysWithoutId(Map<String, Key> keysByMapKey) {
        Set<String> apiSecrets = collectApiSecrets(keysByMapKey);
        return (int) keysByMapKey.entrySet().stream()
                .filter(entry -> !entry.getKey().startsWith(Key.ID_PREFIX) && entry.getValue().getId() == null && !apiSecrets.contains(entry.getKey()))
                .count();
    }

    private static Set<String> collectApiSecrets(Map<String, Key> keysByMapKey) {
        Set<String> apiSecrets = new HashSet<>();
        keysByMapKey.forEach((mapKey, key) -> {
            if (key != null && mapKey.startsWith(Key.ID_PREFIX) && key.getKey() != null) {
                apiSecrets.add(key.getKey());
            }
        });
        return apiSecrets;
    }

    /**
     * A key written through the API has its path as id: a body that names another id is refused.
     */
    public static String validateBodyId(String canonicalId, Key key) {
        if (key.getId() != null && !key.getId().equals(canonicalId)) {
            return "Key id '" + key.getId() + "' differs from the key's path " + canonicalId;
        }
        return null;
    }

    /**
     * A key written through the API may not take the id a file key declares, except the same key, by its secret,
     * moving from the file to the API.
     */
    public static String validateIdNotHeldByFileKey(Config config, String canonicalId, Key candidate) {
        for (Map.Entry<String, Key> entry : config.getKeys().entrySet()) {
            Key other = entry.getValue();
            if (other == null || entry.getKey().equals(canonicalId) || !canonicalId.equals(other.getId())) {
                continue;
            }
            if (!Objects.equals(other.getKey(), candidate.getKey())) {
                return "Key id '" + canonicalId + "' is held by a key of the file config";
            }
        }
        return null;
    }

    /**
     * The two checks shared with {@code ApiKeyStore}'s full-rebuild loader, which validates every
     * key before {@code Key.key} is necessarily populated (see class javadoc).
     */
    public static String validateProjectAndRoles(Key key) {
        if (StringUtils.isBlank(key.getProject())) {
            return "Project key is undefined";
        }
        if (StringUtils.isBlank(key.getRole()) && (key.getRoles() == null || key.getRoles().isEmpty())) {
            return "Invalid key: at least one role must be assigned to the key " + key.getProject();
        }
        return null;
    }

    /**
     * Every blocking write path's full required-field check: {@code Key.key} plus
     * {@link #validateProjectAndRoles}.
     */
    public static String validateRequiredFields(Key key) {
        if (StringUtils.isBlank(key.getKey())) {
            return "Key.key must be provided explicitly";
        }
        return validateProjectAndRoles(key);
    }

    /**
     * Non-null iff {@code candidate}'s secret differs from {@code oldSecret} (its prior value, or
     * {@code null} on create) and is already used by a different key entity in {@code scratch}.
     * Callers must resolve both to plaintext (or to "unchanged") before calling.
     */
    public static String validateSecretNotTaken(Config scratch, String selfMapKey, Key candidate, String oldSecret) {
        if (isKeySecretChangedAndTakenByAnotherKey(scratch, selfMapKey, candidate, oldSecret)) {
            return "Key secret is already used by a different key entity";
        }
        return null;
    }

    /**
     * Returns {@code true} if {@code candidate}'s secret differs from {@code oldSecret} (its own
     * prior value, or {@code null} on create) and that new secret is already used by a different
     * key entity. Skipping the check when the secret is unchanged avoids re-flagging a legacy
     * duplicate pair on an unrelated field update. Also called directly by
     * {@code MergedConfigStore}'s replica path (warn-only there — a replicated write can't be
     * rejected after the fact).
     */
    public static boolean isKeySecretChangedAndTakenByAnotherKey(Config config, String selfMapKey,
                                                                 Key candidate, @Nullable String oldSecret) {
        return !Objects.equals(candidate.getKey(), oldSecret)
                && isKeySecretTakenByAnotherKey(config, selfMapKey, candidate);
    }

    /**
     * Returns {@code true} if {@code candidate}'s secret is already used by a different entry of
     * the folded {@code Config.keys} map — file-sourced entries keyed by their raw secret,
     * blob-sourced entries keyed by canonical id. The entry stored under {@code selfMapKey} is
     * the candidate's own and never counts as a collision. Private — every caller goes through
     * {@link #isKeySecretChangedAndTakenByAnotherKey}, which adds the unchanged-secret skip.
     */
    private static boolean isKeySecretTakenByAnotherKey(Config config, String selfMapKey, Key candidate) {
        String secret = candidate.getKey();
        if (secret == null || secret.isBlank()) {
            return false;
        }
        return config.getKeys().entrySet().stream()
                .filter(entry -> !entry.getKey().equals(selfMapKey))
                .map(Map.Entry::getValue)
                .filter(Objects::nonNull)
                .map(Key::getKey)
                .anyMatch(secret::equals);
    }
}
