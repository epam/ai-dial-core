# Tasks

## 1. Plugin class loaders

- [x] 1.1 `SharedPackages` in the plugin API: the plugin API package without subpackages and eight package trees
  (design D1); `testExactSharedBoundaryAndVersionedEntryDetection` checks the boundary, and
  `testCoreSuppliesEverySharedPackage` fails when an entry has no probe or Core stops carrying it.
- [x] 1.2 `SharedClassLoader` (filter over Core's loader, platform parent) and `PluginClassLoader` (shared prefixes
  only through the filter, no fallback; services and resources of listed jars only), with tests in
  `PluginClassLoaderTest`: "Core's private library not visible" `testPrivateVersionsAndCoreInvisibility`; "Plugin's
  copy of a Core-private class" `testCorePrivateClassCanBeBundledWithoutCoreIdentity`; "Shared class is Core's"
  `testSharedIdentityAndMissingSharedNeverFallsBack`; "Service descriptors of the directory only"
  `testPrivateResourcesAndServices`; "Jar named by a manifest Class-Path" `testManifestClassPathDoesNotHideListedJar`;
  plus `testPluginApiSubpackageComesFromThePluginJar`, `testManifestCannotBorrowUnlistedJars`,
  `testSharedFilterDoesNotExposeHiddenResourcesOrServices`, `testMultiReleasePrivateClasses` (design D1, D2).
- [x] 1.3 `PluginRegistry.load` creates a `PluginClassLoader` per directory over Core's loader and finds providers
  through it under its TCCL; "Two plugins with their own copy of a class"
  `PluginRegistryTest.testEachPluginDirectoryLoadsItsOwnClasses`; "Core's private library not visible" also through
  the registry, `testCorePrivateClassesAreHiddenFromPluginDirectories`; "Provider in a subpackage of the plugin API"
  `testSamplePluginJarIsLoaded`, over the jar `:plugin-samples` builds (`server/build.gradle` passes its path).
  `JarEchoPluginProvider.writeJar` writes the class bytes into the fixture jar.
- [x] 1.4 Bundled shared-class warning in `PluginRegistry.listJars` (design D4); "Bundled shared classes warned once"
  `PluginRegistryTest.testBundledSharedWarningsAreBoundedAndIncludeVersionedClasses`.
- [x] 1.5 Run `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests
  "com.epam.aidial.core.server.plugin.*"`; verify both succeed.

## 2. TCCL at calls into plugin code

- [x] 2.1 `PluginClassLoaderScope` and `ScopedPlugins` decorators for provider, plugin, response and body stream;
  the registry wraps directory providers after its checks (design D3). Tests: `PluginClassLoaderScopeTest`,
  `ScopedPluginsTest` (each call under the plugin loader and restored, nested and on exception, restored before the
  future completes, nulls kept, and `id()`, `description()`, `targets()` and `settingsSchema()` forwarded rather than
  left to the interface's defaults).
- [x] 2.2 `PluginContexts`: plugin code on Vert.x contexts whose class loader is the plugin's (design D3), a copy of
  the request's locals in each call context, Core's side back on the request's context; the host wrappers removed.
  Tests: `ScopedPluginsTest` (base context for `create` and its timers, call context on the request's loop with a
  copy of its locals, Core's calls into the answer on the call context), `PluginContextApiTest` (a directory plugin's
  code, timers, `executeBlocking`, host answers and body under its loader with the request's locals, end to end).
- [x] 2.3 `AsyncTaskExecutor.workerPool()`: plugin contexts get Core's executor as their worker pool, each task
  measured as a submitted one (design D6). Tests: "Virtual thread by default" `PluginContextApiTest`; "Counted as
  Core's tasks" `AsyncTaskExecutorTest.workerPoolRunsContextBlockingTasksAsMeasuredTasks`; "Failed task"
  `AsyncTaskExecutorTest.workerPoolFailedTaskFailsItsFuture`. Scenarios of "Plugin code runs under its loader" and
  "Plugin calls hold the request's data": `PluginContextApiTest`, and "Core's handlers on the answer"
  `EmbeddedProxyResponseTest.testCoreHandlersRunOnTheRequestContextWhicheverContextThePluginEmitsOn`.
- [x] 2.4 Run `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests
  "com.epam.aidial.core.server.plugin.*" --tests "com.epam.aidial.core.server.vertx.AsyncTaskExecutorTest"`; verify both
  succeed.
- [x] 2.5 `./gradlew :server:test --tests "com.epam.aidial.core.server.Embedded*"` passes unchanged.

## 3. Kotlin workaround and docs

- [x] 3.1 Remove the `kotlin-stdlib` component metadata rule from `build.gradle` (design D5); `KotlinRuntimeTest`
  checks a plugin cannot borrow Core's Kotlin and that a bundled stdlib does not use Core's reflection.
- [x] 3.2 `docs/dynamic-settings/plugins.md`: shared packages (the plugin API package alone, whole trees for the rest),
  jars directly in the directory only, JDK modules not visible, private Kotlin, directory-private services, TCCL rules
  (Jackson by-name lookups in callbacks included) and native-library limits.
- [x] 3.3 `CLAUDE.md`: the plugin API module row names `SharedPackages`.
- [x] 3.4 `docs/dynamic-settings/plugins.md` (the event loop and blocking work), `docs/tracing.md` (plugin tasks in
  the `dial_async_*` metrics) and `README.md` (`asyncTaskExecutor.useVirtualThreads`).
- [x] 3.5 Run `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests
  "com.epam.aidial.core.server.plugin.*"`; verify both succeed.
