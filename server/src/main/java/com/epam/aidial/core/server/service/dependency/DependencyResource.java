package com.epam.aidial.core.server.service.dependency;

import com.fasterxml.jackson.annotation.JsonInclude;

import javax.annotation.Nullable;

/**
 * One resource in the answer: a dependency in a {@link DependencyRootEntry#dependencies() list}, or the identity of a root.
 *
 * <p>A resource that has a URL is written as its {@code url} alone, because the type, the name and the origin are the segments of it. An entity of
 * the file configuration has no URL, so it is written with {@code url} null and the three fields that identify it.
 *
 * @param url    the URL of the resource; {@code null} for an entity of the file configuration
 * @param type   the name of the type, for example {@code model} or {@code interceptor}; only when {@code url} is null
 * @param name   the name of the entity; only when {@code url} is null
 * @param origin {@code file}; only when {@code url} is null
 */
public record DependencyResource(
        @JsonInclude(JsonInclude.Include.ALWAYS) @Nullable String url,
        @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable String type,
        @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable String name,
        @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable String origin) {
}
