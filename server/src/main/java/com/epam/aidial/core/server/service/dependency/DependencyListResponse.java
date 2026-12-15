package com.epam.aidial.core.server.service.dependency;

import java.util.List;

/** One entry per selected root, in the order of the request. */
public record DependencyListResponse(List<DependencyRootEntry> resources) {
}
