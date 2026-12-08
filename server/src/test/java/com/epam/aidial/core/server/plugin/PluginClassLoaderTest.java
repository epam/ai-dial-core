package com.epam.aidial.core.server.plugin;

import com.epam.aidial.core.plugin.PluginProvider;
import com.epam.aidial.core.plugin.SharedPackages;
import com.epam.aidial.core.server.config.JarEchoPluginProvider;
import io.vertx.core.Vertx;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import javax.tools.ToolProvider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginClassLoaderTest {

    @TempDir
    Path dir;

    @Test
    void testPrivateVersionsAndCoreInvisibility() throws Exception {
        URL first = writeJar("first", "private-one", Map.of());
        URL second = writeJar("second", "private-two", Map.of());
        try (PluginClassLoader a = loader(first); PluginClassLoader b = loader(second)) {
            Class<?> firstClass = a.loadClass("com.example.Private");
            Class<?> secondClass = b.loadClass("com.example.Private");
            assertEquals("private-one", firstClass.getMethod("value").invoke(null));
            assertEquals("private-two", secondClass.getMethod("value").invoke(null));
            assertNotSame(firstClass, secondClass);
            assertThrows(ClassNotFoundException.class, () -> a.loadClass(PluginRegistry.class.getName()));
            assertThrows(ClassNotFoundException.class, () -> a.loadClass("com.google.common.collect.ImmutableList"));
            assertSame(String.class, a.loadClass("java.lang.String"));
            assertSame(javax.tools.JavaCompiler.class, a.loadClass("javax.tools.JavaCompiler"));
        }
    }

    @Test
    void testSharedIdentityAndMissingSharedNeverFallsBack() throws Exception {
        URL jar = writeJar("shared", "private", Map.of(
                "com/epam/aidial/core/plugin/Missing.class", new byte[]{0},
                "io/vertx/core/Vertx.class", new byte[]{0}));
        try (PluginClassLoader loader = loader(jar)) {
            assertSame(PluginProvider.class, loader.loadClass(PluginProvider.class.getName()));
            assertSame(Vertx.class, loader.loadClass(Vertx.class.getName()));
            assertThrows(ClassNotFoundException.class, () -> loader.loadClass("com.epam.aidial.core.plugin.Missing"));
            assertNull(loader.getResource("com/epam/aidial/core/plugin/Missing.class"));
            assertTrue(Collections.list(loader.getResources("com/epam/aidial/core/plugin/Missing.class")).isEmpty());
        }
    }

    @Test
    void testPrivateResourcesAndServices() throws Exception {
        String service = "META-INF/services/" + PluginProvider.class.getName();
        URL first = writeJar("resources-a", "one", Map.of(service, "private-provider".getBytes(StandardCharsets.UTF_8),
                "private.txt", "one".getBytes(StandardCharsets.UTF_8)));
        URL second = writeJar("resources-b", "two", Map.of("other.txt", "two".getBytes(StandardCharsets.UTF_8)));
        try (PluginClassLoader a = loader(first); PluginClassLoader b = loader(second)) {
            assertEquals(1, Collections.list(a.getResources(service)).size());
            try (var input = a.getResourceAsStream(service)) {
                assertEquals("private-provider", new String(input.readAllBytes(), StandardCharsets.UTF_8));
            }
            assertNull(b.getResource(service));
            assertTrue(Collections.list(b.getResources(service)).isEmpty());
            assertNull(a.getResource("other.txt"));
            assertNull(a.getResource(PluginRegistry.class.getName().replace('.', '/') + ".class"));
            assertTrue(Collections.list(a.getResources("logback.xml")).isEmpty());
            assertSameResource(PluginProvider.class, a);
            assertTrue(a.getResource("java/lang/String.class").toString().startsWith("jrt:"));
        }
    }

    @Test
    void testCorePrivateClassCanBeBundledWithoutCoreIdentity() throws Exception {
        String name = JarEchoPluginProvider.class.getName();
        String resource = name.replace('.', '/') + ".class";
        byte[] bytes;
        try (var input = getClass().getClassLoader().getResourceAsStream(resource)) {
            bytes = input.readAllBytes();
        }
        try (PluginClassLoader loader = loader(writeJar("core-conflict", "private", Map.of(resource, bytes)))) {
            Class<?> bundled = loader.loadClass(name);
            assertNotSame(JarEchoPluginProvider.class, bundled);
            assertSame(loader, bundled.getClassLoader());
            assertTrue(PluginProvider.class.isAssignableFrom(bundled));
        }
    }

    @Test
    void testManifestCannotBorrowUnlistedJars() throws Exception {
        URL external = writeJar("external", "outside", Map.of("outside.txt", new byte[]{1}));
        Path local = dir.resolve("local.jar");
        var manifest = new java.util.jar.Manifest();
        manifest.getMainAttributes().putValue("Manifest-Version", "1.0");
        manifest.getMainAttributes().putValue("Class-Path", external.toExternalForm());
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(local), manifest)) {
            out.putNextEntry(new JarEntry("local.txt"));
            out.closeEntry();
        }
        try (PluginClassLoader loader = loader(local.toUri().toURL())) {
            assertThrows(ClassNotFoundException.class, () -> loader.loadClass("com.example.Private"));
            assertNull(loader.getResource("outside.txt"));
            assertTrue(Collections.list(loader.getResources("outside.txt")).isEmpty());
        }
    }

    @Test
    void testSharedFilterDoesNotExposeHiddenResourcesOrServices() throws Exception {
        ClassLoader filter = new SharedClassLoader(getClass().getClassLoader());
        assertSame(PluginProvider.class, filter.loadClass(PluginProvider.class.getName()));
        assertSame(String.class, filter.loadClass("java.lang.String"));
        assertThrows(ClassNotFoundException.class, () -> filter.loadClass(PluginRegistry.class.getName()));
        assertThrows(ClassNotFoundException.class, () -> filter.loadClass("io.vertx.core.Missing"));
        assertNull(filter.getResource("logback.xml"));
        assertNull(filter.getResource("META-INF/services/" + PluginProvider.class.getName()));
        assertTrue(Collections.list(filter.getResources("META-INF/services/" + PluginProvider.class.getName())).isEmpty());
        assertTrue(Collections.list(filter.getResources("logback.xml")).isEmpty());
        assertSameResource(PluginProvider.class, filter);
        assertEquals(1, Collections.list(filter.getResources(PluginProvider.class.getName().replace('.', '/') + ".class")).size());
    }

    @Test
    void testMultiReleasePrivateClasses() throws Exception {
        URL version = writeJar("version", "versioned", Map.of());
        byte[] versionBytes;
        try (var jar = new java.util.jar.JarFile(Path.of(version.toURI()).toFile())) {
            versionBytes = jar.getInputStream(jar.getJarEntry("com/example/Private.class")).readAllBytes();
        }
        URL multiRelease = writeJar("multi-release", "base", Map.of(
                "META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nMulti-Release: true\r\n\r\n".getBytes(StandardCharsets.UTF_8),
                "META-INF/versions/25/com/example/Private.class", versionBytes));
        try (PluginClassLoader loader = loader(multiRelease)) {
            assertEquals("versioned", loader.loadClass("com.example.Private").getMethod("value").invoke(null));
        }
    }

    @Test
    void testExactSharedBoundaryAndVersionedEntryDetection() {
        List<String> entries = SharedPackages.entries();
        assertEquals(List.of("com.epam.aidial.core.plugin"), entries.stream().filter(entry -> !entry.endsWith(".*")).toList());
        assertEquals(8, entries.stream().filter(entry -> entry.endsWith(".*")).count());
        for (String entry : entries) {
            String prefix = prefix(entry);
            assertEquals(entry, SharedPackages.sharedEntry(prefix + "Example"));
            assertTrue(SharedPackages.isSharedClass(prefix + "Example$Inner"));
            assertTrue(SharedPackages.isSharedResource(prefix.replace('.', '/') + "Example.class"));
            assertEquals(entry, IgnoredSharedClassesReport.sharedEntryOf("META-INF/versions/25/" + prefix.replace('.', '/') + "Example.class"));
        }
        // a package tree takes its subpackages, a package does not
        assertTrue(SharedPackages.isSharedClass("io.vertx.core.json.JsonObject"));
        assertFalse(SharedPackages.isSharedClass("com.epam.aidial.core.plugin.samples.ForwardOriginPluginProvider"));
        assertFalse(SharedPackages.isSharedResource("com/epam/aidial/core/plugin/samples/ForwardOriginPluginProvider.class"));
        assertNull(IgnoredSharedClassesReport.sharedEntryOf("com/epam/aidial/core/plugin/samples/ForwardOriginPluginProvider.class"));
        assertNull(IgnoredSharedClassesReport.sharedEntryOf("com/epam/aidial/core/pluginx/Example.class"));
        assertNull(IgnoredSharedClassesReport.sharedEntryOf("io/vertx/ext/Example.class"));
        assertNull(IgnoredSharedClassesReport.sharedEntryOf("io/vertx/corex/Example.class"));
        assertNull(IgnoredSharedClassesReport.sharedEntryOf("io/vertx/core/example.txt"));
        assertNull(IgnoredSharedClassesReport.sharedEntryOf("META-INF/versions/Example.class"));
    }

    @Test
    void testPluginApiSubpackageComesFromThePluginJar() throws Exception {
        String name = "com.epam.aidial.core.plugin.samples.Own";
        String resource = name.replace('.', '/') + ".class";
        byte[] bytes = compile("Own.java", "package com.epam.aidial.core.plugin.samples; public class Own {}", resource);
        try (PluginClassLoader loader = loader(writeJar("api-subpackage", "private", Map.of(resource, bytes)))) {
            assertSame(loader, loader.loadClass(name).getClassLoader());
            assertNotNull(loader.getResource(resource));
        }
    }

    @Test
    void testManifestClassPathDoesNotHideListedJar() throws Exception {
        URL outside = writeJar("outside", "outside", Map.of());
        URL listed = writeJar("listed", "listed", Map.of());
        Path first = dir.resolve("first.jar");
        var manifest = new java.util.jar.Manifest();
        manifest.getMainAttributes().putValue("Manifest-Version", "1.0");
        manifest.getMainAttributes().putValue("Class-Path", outside.toExternalForm());
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(first), manifest)) {
            out.putNextEntry(new JarEntry("first.txt"));
            out.closeEntry();
        }
        try (PluginClassLoader loader = new PluginClassLoader(new URL[]{first.toUri().toURL(), listed}, getClass().getClassLoader())) {
            Class<?> loaded = loader.loadClass("com.example.Private");
            assertEquals("listed", loaded.getMethod("value").invoke(null));
            assertSame(loader, loaded.getClassLoader());
            assertEquals(listed, loaded.getProtectionDomain().getCodeSource().getLocation());
            assertNotNull(loaded.getPackage());
            assertTrue(loader.getResource("com/example/Private.class").toString().startsWith("jar:" + listed.toExternalForm() + "!/"));
            assertEquals(1, Collections.list(loader.getResources("com/example/Private.class")).size());
        }
    }

    @Test
    void testCoreSuppliesEverySharedPackage() throws Exception {
        // One class per published prefix, by name: a prefix added without a probe, or a library Core stops carrying,
        // fails here rather than at a plugin's first request
        Map<String, String> probes = Map.of(
                "com.epam.aidial.core.plugin", "com.epam.aidial.core.plugin.PluginProvider",
                "io.vertx.core.*", "io.vertx.core.Vertx",
                "io.netty.*", "io.netty.buffer.ByteBuf",
                "com.fasterxml.jackson.core.*", "com.fasterxml.jackson.core.JsonFactory",
                "com.fasterxml.jackson.databind.*", "com.fasterxml.jackson.databind.ObjectMapper",
                "com.fasterxml.jackson.annotation.*", "com.fasterxml.jackson.annotation.JsonProperty",
                "org.slf4j.*", "org.slf4j.Logger",
                "io.opentelemetry.api.*", "io.opentelemetry.api.OpenTelemetry",
                "io.opentelemetry.context.*", "io.opentelemetry.context.Context");
        assertEquals(Set.copyOf(SharedPackages.entries()), probes.keySet());
        ClassLoader core = PluginRegistry.class.getClassLoader();
        ClassLoader filter = new SharedClassLoader(core);
        for (var probe : probes.entrySet()) {
            String name = probe.getValue();
            assertEquals(probe.getKey(), SharedPackages.sharedEntry(name), name);
            Class<?> shared = filter.loadClass(name);
            assertSame(core.loadClass(name), shared, name);
            assertNotSame(ClassLoader.getPlatformClassLoader(), shared.getClassLoader(), name);
        }
    }

    /** The class name prefix of a list entry: {@code io.vertx.core.*} and {@code io.vertx.core} give {@code io.vertx.core.}. */
    private static String prefix(String entry) {
        return (entry.endsWith(".*") ? entry.substring(0, entry.length() - 2) : entry) + ".";
    }

    private static void assertSameResource(Class<?> shared, ClassLoader loader) {
        String resource = shared.getName().replace('.', '/') + ".class";
        assertEquals(shared.getClassLoader().getResource(resource), loader.getResource(resource));
    }

    private PluginClassLoader loader(URL jar) {
        return new PluginClassLoader(new URL[]{jar}, getClass().getClassLoader());
    }

    private byte[] compile(String fileName, String code, String resource) throws IOException {
        Path sources = Files.createTempDirectory(dir, "compile-");
        Path source = Files.writeString(sources.resolve(fileName), code);
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", sources.resolve("classes").toString(), source.toString()));
        return Files.readAllBytes(sources.resolve("classes").resolve(resource));
    }

    private URL writeJar(String id, String value, Map<String, byte[]> resources) throws IOException {
        Path sources = Files.createDirectories(dir.resolve(id));
        Path source = Files.writeString(sources.resolve("Private.java"),
                "package com.example; public class Private { public static String value() { return \"" + value + "\"; } }");
        Path classes = sources.resolve("classes");
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", classes.toString(), source.toString()));
        Path jar = sources.resolve("plugin.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry("com/example/Private.class"));
            out.write(Files.readAllBytes(classes.resolve("com/example/Private.class")));
            out.closeEntry();
            for (var entry : resources.entrySet()) {
                out.putNextEntry(new JarEntry(entry.getKey()));
                out.write(entry.getValue());
                out.closeEntry();
            }
        }
        return jar.toUri().toURL();
    }
}
