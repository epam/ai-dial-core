package com.epam.aidial.core.server.config;

import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.storage.resource.ResourceTypes;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import javax.annotation.Nullable;

/**
 * What the store has published at one moment, read together by one volatile read and never changed, so a reader needs no lock to see a
 * consistent view.
 *
 * @param config            the merged configuration; {@code null} before the first rebuild
 * @param fileConfig        the file-sourced configuration that the last full rebuild merged, not the live one of {@link FileConfigStore}; every
 *                          other publication passes it on, the reset of the settings included; {@code null} before the first rebuild
 * @param invalidEntities   the entities that the merged configuration skipped, by type and canonical id
 * @param platformBlobPaths where the platform blobs of the indexed types are
 * @param editTimes         when each stored policy, assignment, package and key was last edited, in epoch millis, by type and map key; a key of
 *                          the file configuration has none
 * @param builtAt           when the last full rebuild started, which every other publication passes on; {@code null} before the first rebuild
 */
public record ConfigState(@Nullable Config config,
                          @Nullable Config fileConfig,
                          Map<ResourceTypes, Map<String, InvalidEntityRecord>> invalidEntities,
                          PlatformBlobPaths platformBlobPaths,
                          Map<ResourceTypes, Map<String, Long>> editTimes,
                          @Nullable Instant builtAt) {

    /** The types of the records a budget is made of, whose edit times are kept. */
    public static final Set<ResourceTypes> BUDGET_RECORD_TYPES = Set.of(ResourceTypes.POLICY, ResourceTypes.POLICY_ASSIGNMENT,
            ResourceTypes.PACKAGE, ResourceTypes.PROJECT_KEY);

    /** A state that no rebuild has published, so without edit times. */
    public ConfigState(@Nullable Config config, @Nullable Config fileConfig, Map<ResourceTypes, Map<String, InvalidEntityRecord>> invalidEntities,
                       PlatformBlobPaths platformBlobPaths) {
        this(config, fileConfig, invalidEntities, platformBlobPaths, Map.of(), null);
    }

    @Nullable
    public Long findEditTime(ResourceTypes type, String mapKey) {
        return editTimes.getOrDefault(type, Map.of()).get(mapKey);
    }
}
