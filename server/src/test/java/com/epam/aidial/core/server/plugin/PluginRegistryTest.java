package com.epam.aidial.core.server.plugin;

import com.epam.aidial.core.plugin.PluginProvider;
import com.epam.aidial.core.server.config.JarEchoPluginProvider;
import com.epam.aidial.core.server.config.LegacyTypePluginProvider;
import com.epam.aidial.core.server.config.TestEchoPluginProvider;
import com.epam.aidial.core.server.config.TestOriginPluginProvider;
import com.epam.aidial.core.server.data.PluginProviderItem;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import javax.tools.ToolProvider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginRegistryTest {

    // The plugin class loaders keep their jars open as long as the JVM runs, and Windows does not delete an open file
    @TempDir(cleanup = CleanupMode.NEVER)
    Path dir;

    @AfterEach
    void clearRemoteRefUrl() {
        System.clearProperty(JarEchoPluginProvider.RemoteRef.URL_PROPERTY);
    }

    @Test
    void testJarInThePluginDirectoryIsLoaded() throws IOException {
        writeJar("custom/echo/jar-echo.jar", JarEchoPluginProvider.class.getName());

        PluginRegistry registry = TestPlugins.load(settings());

        assertEquals(JarEchoPluginProvider.class.getName(), unwrap(registry.get(JarEchoPluginProvider.ID)).getClass().getName());
        assertInstanceOf(TestEchoPluginProvider.class, registry.get(TestEchoPluginProvider.ID));
    }

    @Test
    void testMissingDirectoryLoadsOnlyTheClasspathProviders() {
        PluginRegistry registry = TestPlugins.load(new JsonObject().put("dir", dir.resolve("missing").toString()));

        assertInstanceOf(TestEchoPluginProvider.class, registry.get(TestEchoPluginProvider.ID));
        assertInstanceOf(TestOriginPluginProvider.class, registry.get(TestOriginPluginProvider.ID));
        assertNull(registry.get(JarEchoPluginProvider.ID));
    }

    @Test
    void testDuplicatePluginIdFailsTheLoadNamingBothDirectories() throws IOException {
        writeJar("builtin/echo/a.jar", JarEchoPluginProvider.class.getName());
        writeJar("custom/echo/b.jar", JarEchoPluginProvider.SameId.class.getName());

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> TestPlugins.load(settings()));

        assertTrue(error.getMessage().contains("'jar-echo'"), error.getMessage());
        assertTrue(error.getMessage().contains("builtin/echo"), error.getMessage());
        assertTrue(error.getMessage().contains("custom/echo"), error.getMessage());
    }

    @Test
    void testUnreadableJarFailsTheLoadNamingTheJar() throws IOException {
        Files.createDirectories(dir.resolve("custom/broken"));
        Files.writeString(dir.resolve("custom/broken/broken.jar"), "not a jar");

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> TestPlugins.load(settings()));

        assertTrue(error.getMessage().contains("broken.jar"), error.getMessage());
    }

    @Test
    void testSameProviderInTwoJarsFailsTheLoad() throws IOException {
        writeJar("custom/echo/echo-1.0.jar", JarEchoPluginProvider.class.getName());
        writeJar("custom/echo/echo-1.1.jar", JarEchoPluginProvider.class.getName());

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> TestPlugins.load(settings()));

        assertTrue(error.getMessage().contains("echo-1.0.jar"), error.getMessage());
        assertTrue(error.getMessage().contains("echo-1.1.jar"), error.getMessage());
    }

    @Test
    void testJarOutsidePluginDirectoryFailsTheLoad() throws IOException {
        writeJar("echo.jar", JarEchoPluginProvider.class.getName());

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> TestPlugins.load(settings()));

        assertTrue(error.getMessage().contains("echo.jar"), error.getMessage());
        assertTrue(error.getMessage().contains("<group>/<plugin>/"), error.getMessage());

        Files.delete(dir.resolve("echo.jar"));
        writeJar("custom/echo.jar", JarEchoPluginProvider.class.getName());

        error = assertThrows(IllegalStateException.class, () -> TestPlugins.load(settings()));

        assertTrue(error.getMessage().contains("echo.jar"), error.getMessage());
        assertTrue(error.getMessage().contains("<group>/<plugin>/"), error.getMessage());
    }

    @Test
    void testPluginDirectoryWithoutProviderFailsTheLoad() throws IOException {
        Files.createDirectories(dir.resolve("custom/empty"));
        Files.writeString(dir.resolve("custom/empty/README.txt"), "not a jar");

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> TestPlugins.load(settings()));

        assertTrue(error.getMessage().contains("custom/empty"), error.getMessage());

        // A library jar alone registers nothing either
        Files.delete(dir.resolve("custom/empty/README.txt"));
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(dir.resolve("custom/empty/library.jar")))) {
            out.putNextEntry(new JarEntry("library.txt"));
            out.closeEntry();
        }

        error = assertThrows(IllegalStateException.class, () -> TestPlugins.load(settings()));

        assertTrue(error.getMessage().contains("custom/empty") && error.getMessage().contains("registers no plugin provider"), error.getMessage());
    }

    @Test
    void testDotAndLostAndFoundDirectoriesAreIgnored() throws IOException {
        writeJar("custom/echo/jar-echo.jar", JarEchoPluginProvider.class.getName());
        Files.createDirectories(dir.resolve("lost+found"));
        Files.createDirectories(dir.resolve(".snapshot/old"));
        Files.createDirectories(dir.resolve("custom/lost+found"));
        Files.createDirectories(dir.resolve("custom/.cache"));

        PluginRegistry registry = TestPlugins.load(settings());

        assertEquals(JarEchoPluginProvider.class.getName(), unwrap(registry.get(JarEchoPluginProvider.ID)).getClass().getName());
    }

    @Test
    void testEachPluginDirectoryLoadsItsOwnClasses() throws IOException {
        writeIsolatedPlugin("custom/a", "id-a");
        writeIsolatedPlugin("custom/b", "id-b");

        PluginRegistry registry = TestPlugins.load(settings());

        // One provider class name and one helper class name in both directories: each provider's id() calls the
        // helper of its own directory
        PluginProvider a = unwrap(registry.get("id-a"));
        PluginProvider b = unwrap(registry.get("id-b"));
        assertNotNull(a);
        assertNotNull(b);
        assertEquals(a.getClass().getName(), b.getClass().getName());
        assertNotSame(a.getClass(), b.getClass());
        // Directory providers are scoped to their own loader; the classpath's are not wrapped
        assertSame(a.getClass().getClassLoader(), assertInstanceOf(ScopedPlugins.ScopedProvider.class, registry.get("id-a")).loader());
        assertSame(b.getClass().getClassLoader(), assertInstanceOf(ScopedPlugins.ScopedProvider.class, registry.get("id-b")).loader());
        assertInstanceOf(TestEchoPluginProvider.class, registry.get(TestEchoPluginProvider.ID));
    }

    @Test
    void testCorePrivateClassesAreHiddenFromPluginDirectories() throws IOException {
        // id() names every Core class its own loader can see: a Core class, Guava and Kotlin, all on Core's classpath
        writeCompiledPlugin("custom/probe", "com.example.ProbeProvider", Map.of("ProbeProvider.java",
                "package com.example; public class ProbeProvider extends " + JarEchoPluginProvider.class.getName() + " {"
                        + " @Override public String id() { StringBuilder seen = new StringBuilder(\"probe\");"
                        + " for (String name : new String[]{\"" + PluginRegistry.class.getName() + "\", \"com.google.common.collect.ImmutableList\","
                        + " \"kotlin.Unit\"}) { try { Class.forName(name, false, ProbeProvider.class.getClassLoader()); seen.append(':').append(name); }"
                        + " catch (ClassNotFoundException e) { } } return seen.toString(); } }"));

        PluginRegistry registry = TestPlugins.load(settings());

        assertNotNull(registry.get("probe"));
    }

    @Test
    void testSamplePluginJarIsLoaded() throws IOException {
        // The jar :plugin-samples builds: its provider lives in a subpackage of the plugin API's package
        Path sample = Path.of(System.getProperty("aidial.test.samplePluginJar"));
        Path pluginDir = Files.createDirectories(dir.resolve("samples/forward"));
        Files.copy(sample, pluginDir.resolve(sample.getFileName()));

        PluginRegistry registry = TestPlugins.load(settings());

        PluginProvider provider = registry.get("forward");
        assertNotNull(provider);
        assertEquals("com.epam.aidial.core.plugin.samples.ForwardOriginPluginProvider", unwrap(provider).getClass().getName());
        assertInstanceOf(PluginClassLoader.class, unwrap(provider).getClass().getClassLoader());
        var settings = JsonNodeFactory.instance.objectNode();
        assertEquals(1, provider.validate(settings).size());
        assertTrue(provider.validate(settings.put("deployment", "chat-gpt-35-turbo")).isEmpty());
    }

    @Test
    void testBlankPluginIdFailsTheLoad() throws IOException {
        writeJar("custom/no-type/no-type.jar", JarEchoPluginProvider.NoId.class.getName());

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> TestPlugins.load(settings()));

        assertTrue(error.getMessage().contains("declares no id"), error.getMessage());
    }

    @Test
    void testProviderOverridingOnlyTypeLoadsUnderThatId() throws IOException {
        writeJar("custom/legacy/legacy.jar", LegacyTypePluginProvider.class.getName());

        PluginRegistry registry = TestPlugins.load(settings());

        assertEquals(LegacyTypePluginProvider.class.getName(), unwrap(registry.get(LegacyTypePluginProvider.ID)).getClass().getName());
    }

    @Test
    void testInvalidSettingsSchemaFailsTheLoad() throws IOException {
        writeJar("custom/bad/bad.jar", JarEchoPluginProvider.BadSchema.class.getName());

        String message = assertThrows(IllegalStateException.class, () -> TestPlugins.load(settings())).getMessage();

        assertTrue(message.contains("'bad'") && message.contains("custom/bad") && message.contains("settings schema"), message);
    }

    @Test
    void testSchemaOfAnotherDraftFailsTheLoad() throws IOException {
        writeJar("custom/bad/bad.jar", JarEchoPluginProvider.OtherDraft.class.getName());

        String message = assertThrows(IllegalStateException.class, () -> TestPlugins.load(settings())).getMessage();

        assertTrue(message.contains("'bad'") && message.contains("custom/bad") && message.contains("$schema"), message);
    }

    @Test
    void testSubschemaOfAnotherDraftFailsTheLoad() throws IOException {
        writeJar("custom/bad/bad.jar", JarEchoPluginProvider.NestedOtherDraft.class.getName());

        String message = assertThrows(IllegalStateException.class, () -> TestPlugins.load(settings())).getMessage();

        assertTrue(message.contains("'bad'") && message.contains("custom/bad") && message.contains("$schema"), message);
    }

    @Test
    void testPropertyNamedSchemaLoads() throws IOException {
        writeJar("custom/good/good.jar", JarEchoPluginProvider.PropertyNamedSchema.class.getName());

        PluginRegistry registry = TestPlugins.load(settings());

        assertNotNull(registry.settingsSchema("good"));
    }

    @Test
    void testRefIntoTheMetaSchemaLoads() throws IOException {
        writeJar("custom/good/good.jar", JarEchoPluginProvider.MetaSchemaPointer.class.getName());

        PluginRegistry registry = TestPlugins.load(settings());

        assertNotNull(registry.settingsSchema("good"));
    }

    @Test
    void testDraft07NamedByItsHttpsAddressLoads() throws IOException {
        writeJar("custom/good/good.jar", JarEchoPluginProvider.HttpsDraft.class.getName());

        PluginRegistry registry = TestPlugins.load(settings());

        assertEquals(JarEchoPluginProvider.HttpsDraft.class.getName(), unwrap(registry.get("good")).getClass().getName());
        assertNotNull(registry.settingsSchema("good"));
        PluginProviderItem listed = registry.list().stream().filter(item -> item.id().equals("good")).findFirst().orElseThrow();
        assertEquals(new ObjectMapper().readTree(JarEchoPluginProvider.HttpsDraft.SCHEMA), listed.settingsSchema());
        assertEquals("custom/good", listed.directory());
    }

    @Test
    void testNoTargetsFailsTheLoad() throws IOException {
        writeJar("custom/bad/bad.jar", JarEchoPluginProvider.NoTargets.class.getName());

        String message = assertThrows(IllegalStateException.class, () -> TestPlugins.load(settings())).getMessage();

        assertTrue(message.contains("'bad'") && message.contains("custom/bad") && message.contains("targets"), message);
    }

    @Test
    void testListIsOrderedByIdWithTheMetadata() throws IOException {
        writeJar("custom/echo/echo.jar", JarEchoPluginProvider.class.getName());

        List<PluginProviderItem> listed = TestPlugins.load(settings()).list();

        List<String> ids = listed.stream().map(PluginProviderItem::id).toList();
        assertEquals(ids.stream().sorted().toList(), ids);
        PluginProviderItem echo = listed.stream().filter(item -> item.id().equals(JarEchoPluginProvider.ID)).findFirst().orElseThrow();
        assertEquals("1.2.0", echo.version());
        assertEquals(JarEchoPluginProvider.DESCRIPTION, echo.description());
        PluginProviderItem classpath = listed.stream().filter(item -> item.id().equals(TestEchoPluginProvider.ID)).findFirst().orElseThrow();
        assertNull(classpath.directory());
        assertNull(classpath.version());
    }

    @Test
    void testRemoteReferenceFailsTheLoadWithNoFetch() throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            System.setProperty(JarEchoPluginProvider.RemoteRef.URL_PROPERTY, server.url("/schema.json").toString());
            writeJar("custom/bad/bad.jar", JarEchoPluginProvider.RemoteRef.class.getName());

            String message = assertThrows(IllegalStateException.class, () -> TestPlugins.load(settings())).getMessage();

            assertTrue(message.contains("'bad'") && message.contains("custom/bad") && message.contains(JarEchoPluginProvider.RemoteRef.url()), message);
            assertEquals(0, server.getRequestCount());
        }
    }

    @Test
    void testRemoteReferenceNoKeywordUsesFailsTheLoad() throws IOException {
        System.setProperty(JarEchoPluginProvider.RemoteRef.URL_PROPERTY, "http://localhost:1/unused.json");
        writeJar("custom/bad/bad.jar", JarEchoPluginProvider.UnusedRef.class.getName());

        String message = assertThrows(IllegalStateException.class, () -> TestPlugins.load(settings())).getMessage();

        assertTrue(message.contains("'bad'") && message.contains("custom/bad") && message.contains("http://localhost:1/unused.json"), message);
    }

    @Test
    void testRemoteReferenceInPropertyNamedDefaultFailsTheLoad() throws IOException {
        System.setProperty(JarEchoPluginProvider.RemoteRef.URL_PROPERTY, "http://localhost:1/unused.json");
        writeJar("custom/bad/bad.jar", JarEchoPluginProvider.PropertyNamedDefault.class.getName());

        String message = assertThrows(IllegalStateException.class, () -> TestPlugins.load(settings())).getMessage();

        assertTrue(message.contains("'bad'") && message.contains("custom/bad") && message.contains("http://localhost:1/unused.json"), message);
    }

    @Test
    void testRefAndSchemaAsDataLoad() throws IOException {
        writeJar("custom/good/good.jar", JarEchoPluginProvider.DataLiterals.class.getName());

        PluginRegistry registry = TestPlugins.load(settings());

        assertNotNull(registry.settingsSchema("good"));
    }

    @Test
    void testThrowingMetadataFailsTheLoad() throws IOException {
        writeJar("custom/bad/bad.jar", JarEchoPluginProvider.ThrowingSchema.class.getName());

        String message = assertThrows(IllegalStateException.class, () -> TestPlugins.load(settings())).getMessage();

        assertTrue(message.contains(JarEchoPluginProvider.ThrowingSchema.class.getName()) && message.contains("custom/bad"), message);
    }

    @Test
    void testMissingProviderClassFailsTheLoad() throws IOException {
        writeJar("custom/missing/missing.jar", "com.example.MissingProvider");

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> TestPlugins.load(settings()));

        assertTrue(error.getMessage().contains("com.example.MissingProvider"), error.getMessage());
    }

    @Test
    void testDefaultLoadsEveryPluginDirectory() throws IOException {
        writeJar("builtin/echo/echo.jar", JarEchoPluginProvider.class.getName());
        writeJar("custom/other/other.jar", OtherPluginProvider.class.getName());

        PluginRegistry registry = TestPlugins.load(settings());

        assertEquals(JarEchoPluginProvider.class.getName(), unwrap(registry.get(JarEchoPluginProvider.ID)).getClass().getName());
        assertEquals(OtherPluginProvider.class.getName(), unwrap(registry.get(OtherPluginProvider.ID)).getClass().getName());
    }

    @Test
    void testExcludedGroupIsNotLoaded() throws IOException {
        writeJar("builtin/echo/echo.jar", JarEchoPluginProvider.class.getName());
        writeJar("custom/other/other.jar", OtherPluginProvider.class.getName());

        // The string form, as an environment variable gives it
        PluginRegistry registry = TestPlugins.load(settings().put("exclude", "builtin/*"));

        assertNull(registry.get(JarEchoPluginProvider.ID));
        assertEquals(OtherPluginProvider.class.getName(), unwrap(registry.get(OtherPluginProvider.ID)).getClass().getName());
    }

    @Test
    void testCommaSeparatedPatternsAreEachApplied() throws IOException {
        writeJar("builtin/echo/echo.jar", JarEchoPluginProvider.class.getName());
        writeJar("custom/other/other.jar", OtherPluginProvider.class.getName());

        PluginRegistry registry = TestPlugins.load(settings().put("exclude", "builtin/echo, custom/other,"));

        assertNull(registry.get(JarEchoPluginProvider.ID));
        assertNull(registry.get(OtherPluginProvider.ID));
        assertInstanceOf(TestEchoPluginProvider.class, registry.get(TestEchoPluginProvider.ID));
    }

    @Test
    void testIncludeListLimitsTheLoad() throws IOException {
        writeJar("builtin/echo/echo.jar", JarEchoPluginProvider.class.getName());
        writeJar("custom/other/other.jar", OtherPluginProvider.class.getName());

        // Array items are stripped and blank ones dropped, as in the string form
        PluginRegistry registry = TestPlugins.load(settings().put("include", new JsonArray().add(" custom/* ").add("")));

        assertNull(registry.get(JarEchoPluginProvider.ID));
        assertEquals(OtherPluginProvider.class.getName(), unwrap(registry.get(OtherPluginProvider.ID)).getClass().getName());
    }

    @Test
    void testEmptyIncludeFailsTheLoad() {
        for (Object include : List.of("", " , ", new JsonArray(), new JsonArray().add(" "))) {
            IllegalStateException error = assertThrows(IllegalStateException.class, () -> TestPlugins.load(settings().put("include", include)));

            assertTrue(error.getMessage().contains("plugins.include is empty"), error.getMessage());
        }
    }

    @Test
    void testExcludedBuiltInIsReplacedByMountedBuild() throws IOException {
        writeJar("builtin/echo/echo.jar", JarEchoPluginProvider.SameId.class.getName());
        writeJar("custom/echo/echo.jar", JarEchoPluginProvider.class.getName());

        PluginRegistry registry = TestPlugins.load(settings().put("exclude", new JsonArray().add("builtin/echo")));

        assertEquals(JarEchoPluginProvider.class.getName(), unwrap(registry.get(JarEchoPluginProvider.ID)).getClass().getName());
        assertNotSame(JarEchoPluginProvider.class, unwrap(registry.get(JarEchoPluginProvider.ID)).getClass());
    }

    @Test
    void testExcludedBrokenPluginDirectoryIsNotOpened() throws IOException {
        Files.createDirectories(dir.resolve("custom/broken"));
        Files.writeString(dir.resolve("custom/broken/broken.jar"), "not a jar");

        PluginRegistry registry = TestPlugins.load(settings().put("exclude", new JsonArray().add("custom/broken")));

        assertInstanceOf(TestEchoPluginProvider.class, registry.get(TestEchoPluginProvider.ID));
    }

    @Test
    void testBundledSharedWarningsAreBoundedAndIncludeVersionedClasses() throws IOException {
        writeJar("custom/echo/provider.jar", JarEchoPluginProvider.class.getName());
        for (int i = 0; i < 12; i++) {
            Path jar = dir.resolve("custom/echo/lib-%02d.jar".formatted(i));
            try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
                for (String entry : List.of("io/vertx/core/Bundled.class", "META-INF/versions/25/io/vertx/core/Bundled.class")) {
                    out.putNextEntry(new JarEntry(entry));
                    out.write(0);
                    out.closeEntry();
                }
            }
        }
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(IgnoredJarContentReport.class);
        var appender = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            TestPlugins.load(settings());
            var warnings = appender.list.stream().filter(event -> event.getLevel() == ch.qos.logback.classic.Level.WARN).toList();
            assertEquals(1, warnings.size());
            String warning = warnings.getFirst().getFormattedMessage();
            assertTrue(warning.contains("custom/echo"));
            assertTrue(warning.contains("12 jars"));
            assertTrue(warning.contains("io.vertx.core.*=24"));
            assertTrue(warning.contains("lib-09.jar"));
            assertFalse(warning.contains("lib-10.jar"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void testManifestClassPathWarningIsBounded() throws IOException {
        writeJar("custom/echo/provider.jar", JarEchoPluginProvider.class.getName());
        for (int i = 0; i < 12; i++) {
            var manifest = new java.util.jar.Manifest();
            manifest.getMainAttributes().putValue("Manifest-Version", "1.0");
            manifest.getMainAttributes().putValue("Class-Path", "lib/dependency.jar");
            try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(dir.resolve("custom/echo/lib-%02d.jar".formatted(i))), manifest)) {
                out.putNextEntry(new JarEntry("lib.txt"));
                out.closeEntry();
            }
        }
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(IgnoredJarContentReport.class);
        var appender = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            TestPlugins.load(settings());
            var warnings = appender.list.stream().filter(event -> event.getLevel() == ch.qos.logback.classic.Level.WARN).toList();
            assertEquals(1, warnings.size());
            String warning = warnings.getFirst().getFormattedMessage();
            assertTrue(warning.contains("custom/echo"));
            assertTrue(warning.contains("Class-Path"));
            assertTrue(warning.contains("12 jars"));
            assertTrue(warning.contains("lib-09.jar"));
            assertFalse(warning.contains("lib-10.jar"));
            assertFalse(warning.contains("provider.jar"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void testMalformedPatternFailsTheLoad() {
        for (String pattern : List.of("a/b/c", "builtin", "builtin/", "/echo", "built*/echo", "built in/echo", "'builtin/echo'")) {
            IllegalStateException error = assertThrows(IllegalStateException.class,
                    () -> TestPlugins.load(settings().put("exclude", new JsonArray().add(pattern))));

            assertTrue(error.getMessage().contains("'" + pattern + "'"), error.getMessage());
        }
        IllegalStateException nullItem = assertThrows(IllegalStateException.class,
                () -> TestPlugins.load(settings().put("exclude", new JsonArray().addNull())));

        assertTrue(nullItem.getMessage().contains("'null'"), nullItem.getMessage());
        // A list in brackets that is not JSON reaches Core as a string, as from an environment variable
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> TestPlugins.load(settings().put("exclude", "[builtin/echo, custom/old]")));

        assertTrue(error.getMessage().contains("'[builtin/echo'"), error.getMessage());
    }

    private JsonObject settings() {
        return new JsonObject().put("dir", dir.toString());
    }

    private void writeJar(String path, String className) throws IOException {
        Path jar = dir.resolve(path);
        Files.createDirectories(jar.getParent());
        JarEchoPluginProvider.writeJar(jar, className);
    }

    private static PluginProvider unwrap(PluginProvider provider) {
        return provider instanceof ScopedPlugins.ScopedProvider scoped ? scoped.delegate() : provider;
    }

    private static void writeClass(JarOutputStream out, String className) throws IOException {
        String entry = className.replace('.', '/') + ".class";
        out.putNextEntry(new JarEntry(entry));
        try (var input = PluginRegistryTest.class.getClassLoader().getResourceAsStream(entry)) {
            assertNotNull(input);
            input.transferTo(out);
        }
        out.closeEntry();
    }

    /**
     * Writes {@code <pluginDir>/plugin.jar} with the classes {@code com.example.Shared}, whose {@code id()} answers
     * {@code type}, and {@code com.example.IsolatedProvider}, which declares the type {@code Shared} answers. Neither
     * class is on the test classpath, so the plugin's own class loader defines them.
     */
    private void writeIsolatedPlugin(String pluginDir, String id) throws IOException {
        writeCompiledPlugin(pluginDir, "com.example.IsolatedProvider", Map.of(
                "Shared.java", "package com.example; public class Shared { public static String id() { return \"%s\"; } }".formatted(id),
                "IsolatedProvider.java", "package com.example; public class IsolatedProvider extends " + JarEchoPluginProvider.class.getName()
                        + " { static { checkLoader(); } public IsolatedProvider() { checkLoader(); }"
                        + " private static void checkLoader() { if (Thread.currentThread().getContextClassLoader() != IsolatedProvider.class.getClassLoader())"
                        + " throw new IllegalStateException(\"wrong context loader\"); }"
                        + " @Override public String id() { checkLoader(); return Shared.id(); } }"));
    }

    /**
     * Compiles {@code sources} (file name to source) against the test classpath into {@code <pluginDir>/plugin.jar},
     * with {@link JarEchoPluginProvider} and a registration of {@code providerClass}.
     */
    private void writeCompiledPlugin(String pluginDir, String providerClass, Map<String, String> sources) throws IOException {
        Path sourceDir = Files.createTempDirectory("plugin-sources");
        List<String> args = new ArrayList<>(List.of("-d", sourceDir.resolve("classes").toString(), "-cp", System.getProperty("java.class.path")));
        for (var source : sources.entrySet()) {
            args.add(Files.writeString(sourceDir.resolve(source.getKey()), source.getValue()).toString());
        }
        Path classes = sourceDir.resolve("classes");
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, args.toArray(String[]::new)));

        Path jar = dir.resolve(pluginDir).resolve("plugin.jar");
        Files.createDirectories(jar.getParent());
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar));
                Stream<Path> files = Files.walk(classes)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                out.putNextEntry(new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
                out.write(Files.readAllBytes(file));
                out.closeEntry();
            }
            writeClass(out, JarEchoPluginProvider.class.getName());
            out.putNextEntry(new JarEntry("META-INF/services/" + PluginProvider.class.getName()));
            out.write(providerClass.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
    }

    /**
     * A second jar-registered provider, of id {@code jar-other}.
     */
    public static class OtherPluginProvider extends JarEchoPluginProvider {

        static final String ID = "jar-other";

        @Override
        public String id() {
            return ID;
        }
    }
}
