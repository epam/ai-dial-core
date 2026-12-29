package com.epam.aidial.core.server.plugin;

import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.stream.Collectors;
import javax.annotation.Nullable;

/**
 * What a plugin directory's jars hold that its loader ignores, one bounded warning for each kind: the copies of shared
 * classes, and manifest Class-Path entries. The loader never takes a class or resource from a jar a Class-Path names,
 * and one held there hides the directory's copy too, so such a plugin fails on some names only.
 */
@Slf4j
final class IgnoredJarContentReport {

    private static final int MAX_JARS_NAMED = 10;
    private static final String VERSIONS = "META-INF/versions/";
    private static final String CLASS = ".class";

    private final Map<String, Long> copiesByEntry = new TreeMap<>();
    private final List<String> jarsNamed = new ArrayList<>();
    private int jars;
    private final List<String> classPathJarsNamed = new ArrayList<>();
    private int classPathJars;

    /**
     * The entry of the shared list, as the list writes it, that covers a jar entry: a class file, at the jar's root
     * or under {@code META-INF/versions/<n>/}. Null for any other jar entry.
     */
    @Nullable
    static String sharedEntryOf(String jarEntry) {
        if (!jarEntry.endsWith(CLASS)) {
            return null;
        }
        String path = jarEntry;
        if (path.startsWith(VERSIONS)) {
            int versionEnd = path.indexOf('/', VERSIONS.length());
            if (versionEnd < 0) {
                return null;
            }
            path = path.substring(versionEnd + 1);
        }
        return SharedPackages.sharedEntry(path.substring(0, path.length() - CLASS.length()).replace('/', '.'));
    }

    void scan(JarFile file, String fileName) throws IOException {
        Manifest manifest = file.getManifest();
        String classPath = manifest == null ? null : manifest.getMainAttributes().getValue(Attributes.Name.CLASS_PATH);
        if (classPath != null && !classPath.isBlank() && classPathJars++ < MAX_JARS_NAMED) {
            classPathJarsNamed.add(fileName);
        }
        Map<String, Long> found = file.stream()
                .map(entry -> sharedEntryOf(entry.getName()))
                .filter(Objects::nonNull)
                .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
        if (found.isEmpty()) {
            return;
        }
        found.forEach((entry, count) -> copiesByEntry.merge(entry, count, Long::sum));
        if (jars++ < MAX_JARS_NAMED) {
            jarsNamed.add(fileName);
        }
    }

    void warn(Path pluginDir) {
        if (jars > 0) {
            log.warn("Plugin directory {}/{} bundles ignored Shared classes: {} jars, first jars {}, copies per shared entry {}",
                    pluginDir.getParent().getFileName(), pluginDir.getFileName(), jars, jarsNamed, copiesByEntry);
        }
        if (classPathJars > 0) {
            log.warn("Plugin directory {}/{} has jars with an ignored manifest Class-Path, which hides the directory's copies of what"
                    + " the listed jars hold: {} jars, first jars {}", pluginDir.getParent().getFileName(), pluginDir.getFileName(),
                    classPathJars, classPathJarsNamed);
        }
    }
}
