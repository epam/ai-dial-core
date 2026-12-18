package com.epam.aidial.core.server.service.dependency;

import com.epam.aidial.core.openapi.annotations.ApiSchema;
import com.fasterxml.jackson.annotation.JsonInclude;

import javax.annotation.Nullable;

/**
 * One resource, or one folder of type {@code folder}, in the answer. {@code id} is the position in {@code nodes} and means something in one answer
 * only. {@code url} is {@code null} only for an entity of the file configuration, which has no path; a folder's ends with {@code /}, and its
 * {@code name} is empty for the root folder of a bucket. {@code origin} is {@code public}, {@code platform}, {@code file}, or {@code private}
 * for a user bucket, whose location is never disclosed.
 */
public record DependencyNode(
        int id,
        String type,
        @JsonInclude(JsonInclude.Include.ALWAYS) @ApiSchema(nullable = true) @Nullable String url,
        String name,
        String origin) {
}
