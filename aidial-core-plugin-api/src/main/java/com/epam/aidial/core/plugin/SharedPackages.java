package com.epam.aidial.core.plugin;

import java.util.List;

/**
 * The packages a plugin gets from Core, never from its own jars. Every other class comes from the plugin's jars only.
 */
public final class SharedPackages {

    /** Packages shared without their subpackages: a plugin may put its own code in a subpackage. */
    public static final List<String> PACKAGES = List.of(
            "com.epam.aidial.core.plugin.");

    /** Package trees shared with all their subpackages. */
    public static final List<String> PREFIXES = List.of(
            "io.vertx.core.",
            "io.netty.",
            "com.fasterxml.jackson.core.",
            "com.fasterxml.jackson.databind.",
            "com.fasterxml.jackson.annotation.",
            "org.slf4j.",
            "io.opentelemetry.api.",
            "io.opentelemetry.context.");

    private static final List<String> PACKAGE_PATHS = PACKAGES.stream().map(entry -> entry.replace('.', '/')).toList();
    private static final List<String> PREFIX_PATHS = PREFIXES.stream().map(entry -> entry.replace('.', '/')).toList();

    private SharedPackages() {
    }

    public static boolean isSharedClass(String className) {
        return sharedEntry(className) != null;
    }

    public static boolean isSharedResource(String resourceName) {
        return match(resourceName, '/', PACKAGE_PATHS, PREFIX_PATHS) != null;
    }

    /**
     * Returns the entry of {@link #PACKAGES} or {@link #PREFIXES} that makes a class shared, or {@code null} when
     * it is not.
     */
    public static String sharedEntry(String className) {
        return match(className, '.', PACKAGES, PREFIXES);
    }

    private static String match(String name, char separator, List<String> packages, List<String> prefixes) {
        for (int i = 0; i < packages.size(); i++) {
            String entry = packages.get(i);
            if (name.startsWith(entry) && name.indexOf(separator, entry.length()) < 0) {
                return PACKAGES.get(i);
            }
        }
        for (int i = 0; i < prefixes.size(); i++) {
            if (name.startsWith(prefixes.get(i))) {
                return PREFIXES.get(i);
            }
        }
        return null;
    }
}
