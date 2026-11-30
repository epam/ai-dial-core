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

final class PluginClassLoader extends URLClassLoader {

    static {
        registerAsParallelCapable();
    }

    private final List<String> jarRoots;

    PluginClassLoader(URL[] jars, ClassLoader shared) {
        super(jars, new SharedClassLoader(shared));
        jarRoots = Arrays.stream(jars).map(jar -> "jar:" + jar.toExternalForm() + "!/").toList();
    }

    private boolean isDirectoryResource(URL resource) {
        return resource != null && jarRoots.stream().anyMatch(resource.toExternalForm()::startsWith);
    }

    /**
     * URLClassLoader follows a jar's manifest Class-Path, and searches the jars it names right after that jar. A class
     * there is never defined; a listed jar further on that holds the same class still supplies it.
     */
    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        String path = name.replace('.', '/') + ".class";
        if (isDirectoryResource(super.findResource(path))) {
            return super.findClass(name);
        }
        URL listed = findResource(path);
        if (listed == null) {
            throw new ClassNotFoundException(name);
        }
        return defineFrom(name, listed);
    }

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

    @Override
    public URL findResource(String name) {
        URL resource = super.findResource(name);
        if (resource == null || isDirectoryResource(resource)) {
            return resource;
        }
        try {
            Enumeration<URL> resources = findResources(name);
            return resources.hasMoreElements() ? resources.nextElement() : null;
        } catch (IOException e) {
            return null;
        }
    }

    @Override
    public Enumeration<URL> findResources(String name) throws IOException {
        return Collections.enumeration(Collections.list(super.findResources(name)).stream().filter(this::isDirectoryResource).toList());
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        synchronized (getClassLoadingLock(name)) {
            Class<?> loaded = findLoadedClass(name);
            if (loaded == null) {
                if (SharedPackages.isSharedClass(name)) {
                    // Missing Shared definitions must not fall back to a bundled class.
                    loaded = getParent().loadClass(name);
                } else {
                    try {
                        loaded = ClassLoader.getPlatformClassLoader().loadClass(name);
                    } catch (ClassNotFoundException e) {
                        loaded = findClass(name);
                    }
                }
            }
            if (resolve) {
                resolveClass(loaded);
            }
            return loaded;
        }
    }

    @Override
    public URL getResource(String name) {
        if (name.startsWith("META-INF/services/")) {
            return findResource(name);
        }
        if (SharedPackages.isSharedResource(name)) {
            return getParent().getResource(name);
        }
        URL platform = ClassLoader.getPlatformClassLoader().getResource(name);
        return platform == null ? findResource(name) : platform;
    }

    @Override
    public Enumeration<URL> getResources(String name) throws IOException {
        if (name.startsWith("META-INF/services/")) {
            return findResources(name);
        }
        if (SharedPackages.isSharedResource(name)) {
            return getParent().getResources(name);
        }
        var resources = Collections.list(ClassLoader.getPlatformClassLoader().getResources(name));
        resources.addAll(Collections.list(findResources(name)));
        return Collections.enumeration(resources);
    }
}
