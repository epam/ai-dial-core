package com.epam.aidial.core.server.service.dependency;

import io.vertx.core.json.JsonObject;

/**
 * Static settings {@code dependencyList}: {@code maxResources} is the most distinct resources that the roots of a request may reach, whatever their
 * types, the roots included and whether or not a resource exists or may be read.
 */
public record DependencyListSettings(int maxResources) {

    public static final int DEFAULT_MAX_RESOURCES = 1000;

    /**
     * @throws IllegalArgumentException when {@code maxResources} is below 1, because every request would be refused
     */
    public static DependencyListSettings from(JsonObject settings) {
        int maxResources = settings.getInteger("maxResources", DEFAULT_MAX_RESOURCES);
        if (maxResources < 1) {
            throw new IllegalArgumentException("dependencyList.maxResources must be at least 1");
        }
        return new DependencyListSettings(maxResources);
    }
}
