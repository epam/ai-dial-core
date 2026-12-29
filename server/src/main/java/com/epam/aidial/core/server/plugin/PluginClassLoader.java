package com.epam.aidial.core.server.plugin;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

/**
 * Parent first, as any class loader: the parent is a {@link SharedClassLoader}, which answers with the JDK and the
 * Shared packages and never with a service descriptor. What it lacks comes from the jars directly in the directory,
 * except a Shared name: a Shared class missing from Core never comes from a bundled copy.
 */
final class PluginClassLoader extends URLClassLoader {

    static {
        registerAsParallelCapable();
    }

    private final List<String> jarRoots;

    PluginClassLoader(URL[] jars, ClassLoader shared) {
        super(jars, new SharedClassLoader(shared));
        jarRoots = Arrays.stream(jars).map(jar -> "jar:" + jar.toExternalForm() + "!/").toList();
    }

    /**
     * URLClassLoader follows a jar's manifest Class-Path, and searches the jars it names right after that jar. A class
     * whose first copy in search order is in such a jar is not found, even when a later jar of the directory holds it.
     */
    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        if (SharedPackages.isSharedClass(name)) {
            throw new ClassNotFoundException(name);
        }
        URL first = super.findResource(name.replace('.', '/') + ".class");
        if (first == null || !isDirectoryResource(first)) {
            throw new ClassNotFoundException(name);
        }
        return super.findClass(name);
    }

    private boolean isDirectoryResource(URL resource) {
        return jarRoots.stream().anyMatch(resource.toExternalForm()::startsWith);
    }

    /** As {@link #findClass}: the first copy in search order, unless a Class-Path jar holds it. */
    @Override
    public URL findResource(String name) {
        if (SharedPackages.isSharedResource(name)) {
            return null;
        }
        URL first = super.findResource(name);
        return first == null || isDirectoryResource(first) ? first : null;
    }

    @Override
    public Enumeration<URL> findResources(String name) throws IOException {
        if (SharedPackages.isSharedResource(name)) {
            return Collections.emptyEnumeration();
        }
        return Collections.enumeration(Collections.list(super.findResources(name)).stream().filter(this::isDirectoryResource).toList());
    }
}
