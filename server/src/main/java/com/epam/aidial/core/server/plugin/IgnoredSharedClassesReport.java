package com.epam.aidial.core.server.plugin;

import com.epam.aidial.core.plugin.SharedPackages;
import lombok.extern.slf4j.Slf4j;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.jar.JarFile;
import java.util.stream.Collectors;
import javax.annotation.Nullable;

/**
 * The copies of shared classes a plugin directory's jars bundle, which its loader ignores: one bounded warning.
 */
@Slf4j
final class IgnoredSharedClassesReport {

    private static final int MAX_JARS_NAMED = 10;
    private static final String VERSIONS = "META-INF/versions/";
    private static final String CLASS = ".class";

    private final Map<String, Long> copiesByEntry = new TreeMap<>();
    private final List<String> jarsNamed = new ArrayList<>();
    private int jars;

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

    void scan(JarFile file, String fileName) {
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
    }
}
