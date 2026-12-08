package com.epam.aidial.core.server.service.dependency;

import com.epam.aidial.core.server.data.ResourceLink;

import java.util.List;
import javax.annotation.Nullable;

/** The body as submitted; {@link DependencyRequestParser#parse} checks every field. Any field but {@code resources}, and any but {@code url} in an item, is refused. */
public record DependencyRequestBody(@Nullable List<ResourceLink> resources) {
}
