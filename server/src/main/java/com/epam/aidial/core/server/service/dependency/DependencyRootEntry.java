package com.epam.aidial.core.server.service.dependency;


import java.util.List;

/** One root of the answer: its URL, and everything it reaches, each once, breadth first, never the root itself. */
public record DependencyRootEntry(String url, List<DependencyResource> dependencies) {
}
