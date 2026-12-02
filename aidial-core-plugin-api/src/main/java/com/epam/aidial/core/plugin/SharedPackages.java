package com.epam.aidial.core.plugin;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * The packages a plugin gets from Core, never from its own jars. Every other class comes from the plugin's jars only.
 * The list is {@code shared-packages.txt} beside this class, which aidial-core-plugin-bom reads too.
 */
public final class SharedPackages {

    private static final String LIST = "shared-packages.txt";
    private static final String TREE = "*";

    private static final List<String> ENTRIES = readList();

    /** Packages shared without their subpackages: a plugin may put its own code in a subpackage. */
    public static final List<String> PACKAGES = ENTRIES.stream()
            .filter(entry -> !entry.endsWith(TREE))
            .map(entry -> entry + ".")
            .toList();

    /** Package trees shared with all their subpackages. */
    public static final List<String> PREFIXES = ENTRIES.stream()
            .filter(entry -> entry.endsWith(TREE))
            .map(entry -> entry.substring(0, entry.length() - TREE.length()))
            .toList();

    private static final List<String> PACKAGE_PATHS = PACKAGES.stream().map(entry -> entry.replace('.', '/')).toList();
    private static final List<String> PREFIX_PATHS = PREFIXES.stream().map(entry -> entry.replace('.', '/')).toList();

    private SharedPackages() {
    }

    private static List<String> readList() {
        try (InputStream in = SharedPackages.class.getResourceAsStream(LIST)) {
            if (in == null) {
                throw new IllegalStateException(LIST + " is missing beside " + SharedPackages.class.getName());
            }
            return new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8)).lines()
                    .map(String::strip)
                    .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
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
