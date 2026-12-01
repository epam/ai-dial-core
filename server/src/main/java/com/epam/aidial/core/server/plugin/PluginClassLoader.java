package com.epam.aidial.core.server.plugin;

import com.epam.aidial.core.plugin.SharedPackages;

import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URL;
import java.net.URLClassLoader;
import java.security.CodeSigner;
import java.security.CodeSource;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.jar.Manifest;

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
     * there is never defined; a listed jar further on that holds the same class still supplies it.
     */
    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        if (SharedPackages.isSharedClass(name)) {
            throw new ClassNotFoundException(name);
        }
        String path = name.replace('.', '/') + ".class";
        URL first = super.findResource(path);
        if (first == null) { // no class in any of jars, so short circuit
            throw new ClassNotFoundException(name);
        }
        // check that class file belongs to one of root jars this plugin owns, not manifest's Class-Path:
        if (isDirectoryResource(first)) {
            return super.findClass(name);
        }

        // a Class-Path jar came first: a root jar further  may still hold the class
        URL listed = findInDirectoryJars(path);
        if (listed == null) {
            throw new ClassNotFoundException(name);
        }
        return defineFrom(name, listed);
    }

    private boolean isDirectoryResource(URL resource) {
        return resource != null && jarRoots.stream().anyMatch(resource.toExternalForm()::startsWith);
    }

    @Override
    public URL findResource(String name) {
        if (SharedPackages.isSharedResource(name)) {
            return null;
        }
        URL first = super.findResource(name);
        return first == null || isDirectoryResource(first) ? first : findInDirectoryJars(name);
    }

    /** The first copy in a jar directly in the directory, skipping the jars a manifest Class-Path names. */
    private URL findInDirectoryJars(String name) {
        try {
            Enumeration<URL> copies = super.findResources(name);
            while (copies.hasMoreElements()) {
                URL copy = copies.nextElement();
                if (isDirectoryResource(copy)) {
                    return copy;
                }
            }
            return null;
        } catch (IOException e) {
            return null;
        }
    }

    @Override
    public Enumeration<URL> findResources(String name) throws IOException {
        if (SharedPackages.isSharedResource(name)) {
            return Collections.emptyEnumeration();
        }
        return Collections.enumeration(Collections.list(super.findResources(name)).stream().filter(this::isDirectoryResource).toList());
    }

    /**
     * Defines the class from the given jar entry. {@code super.findClass} always defines the first copy in search
     * order, which here is a Class-Path jar's, and URLClassLoader cannot be told to define another copy.
     */
    private Class<?> defineFrom(String name, URL resource) throws ClassNotFoundException {
        try {
            JarURLConnection connection = (JarURLConnection) resource.openConnection();
            byte[] bytes;
            try (InputStream input = connection.getInputStream()) {
                bytes = input.readAllBytes();
            }
            URL jar = connection.getJarFileURL();
            int dot = name.lastIndexOf('.');
            if (dot > 0) {
                String packageName = name.substring(0, dot);
                if (getDefinedPackage(packageName) == null) {
                    Manifest manifest = connection.getManifest();
                    try {
                        if (manifest == null) {
                            definePackage(packageName, null, null, null, null, null, null, null);
                        } else {
                            definePackage(packageName, manifest, jar);
                        }
                    } catch (IllegalArgumentException e) {
                        // another thread defined it first
                    }
                }
            }
            return defineClass(name, bytes, 0, bytes.length, new CodeSource(jar, (CodeSigner[]) null));
        } catch (IOException | ClassCastException e) {
            throw new ClassNotFoundException(name, e);
        }
    }
}
