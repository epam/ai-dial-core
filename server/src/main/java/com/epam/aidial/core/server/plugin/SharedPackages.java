package com.epam.aidial.core.server.plugin;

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
    private static final String TREE = ".*";

    private static final List<Entry> ENTRIES = readList().stream().map(Entry::parse).toList();
    private static final List<String> NAMES = ENTRIES.stream().map(Entry::name).toList();

    private SharedPackages() {
    }

    /**
     * The entries of the list as written: a package name alone shares that package without its subpackages, so a
     * plugin may put its own code in a subpackage; a name ending in {@code .*} shares the whole package tree.
     */
    public static List<String> entries() {
        return NAMES;
    }

    public static boolean isSharedClass(String className) {
        return sharedEntry(className) != null;
    }

    public static boolean isSharedResource(String resourceName) {
        for (Entry entry : ENTRIES) {
            if (entry.matches(resourceName, entry.pathPrefix(), '/')) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the entry, as written in the list, that makes a class shared, or {@code null} when it is not.
     */
    public static String sharedEntry(String className) {
        for (Entry entry : ENTRIES) {
            if (entry.matches(className, entry.classPrefix(), '.')) {
                return entry.name();
            }
        }
        return null;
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

    /**
     * One entry of the list, with the prefixes of its class names and of its resource paths.
     */
    private record Entry(String name, boolean tree, String classPrefix, String pathPrefix) {

        static Entry parse(String name) {
            boolean tree = name.endsWith(TREE);
            String classPrefix = (tree ? name.substring(0, name.length() - TREE.length()) : name) + ".";
            return new Entry(name, tree, classPrefix, classPrefix.replace('.', '/'));
        }

        /** A tree takes every name under its prefix; a package alone takes none in a subpackage. */
        boolean matches(String name, String prefix, char separator) {
            return name.startsWith(prefix) && (tree || name.indexOf(separator, prefix.length()) < 0);
        }
    }
}
