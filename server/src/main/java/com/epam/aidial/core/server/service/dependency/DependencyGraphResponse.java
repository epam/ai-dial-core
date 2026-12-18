package com.epam.aidial.core.server.service.dependency;

import java.util.List;

/**
 * The answer. {@code roots} are node ids in the order of the request; {@code nodes} holds the roots first, then the other resources breadth first,
 * then the folders in the order of their URLs;
 * {@code edges} is ordered by {@code from} and then {@code to}.
 */
public record DependencyGraphResponse(List<Integer> roots, List<DependencyNode> nodes, List<DependencyEdge> edges) {
}
