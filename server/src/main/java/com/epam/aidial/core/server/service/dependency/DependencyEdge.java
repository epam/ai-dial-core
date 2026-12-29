package com.epam.aidial.core.server.service.dependency;

import java.util.List;

/** Every place where the node {@code from} names the node {@code to}; {@code pointers} are RFC 6901 pointers, ordered as text and never empty. */
public record DependencyEdge(int from, int to, List<String> pointers) {
}
