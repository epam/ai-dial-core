package com.epam.aidial.core.server.config;

import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.storage.resource.ResourceTypes;

import java.util.Map;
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
 */
public record ConfigState(@Nullable Config config,
                          @Nullable Config fileConfig,
                          Map<ResourceTypes, Map<String, InvalidEntityRecord>> invalidEntities,
                          PlatformBlobPaths platformBlobPaths) {
}
