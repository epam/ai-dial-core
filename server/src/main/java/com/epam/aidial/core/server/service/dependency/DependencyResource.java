package com.epam.aidial.core.server.service.dependency;

import com.epam.aidial.core.openapi.annotations.ApiSchema;
import com.fasterxml.jackson.annotation.JsonInclude;

import javax.annotation.Nullable;

/**
 * One resource in the answer. A resource with a URL is written as its {@code url} alone; an entity of the file configuration has no URL, so
 * {@code type}, {@code name} and {@code origin} ({@code file}) identify it instead.
 */
public record DependencyResource(
        @JsonInclude(JsonInclude.Include.ALWAYS) @ApiSchema(nullable = true) @Nullable String url,
        @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable String type,
        @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable String name,
        @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable String origin) {
}
