# Review: plugin-shared-classloaders

## What shipped

- Each plugin directory gets its own `PluginClassLoader`. Its code sees the JDK platform modules, the jars directly in
  its directory, and Core's classes of the shared packages. It sees no other class of Core or of another directory.
  - A jar's manifest `Class-Path` never hides a listed jar.
  - The shared packages are listed in `SharedPackages`, part of the plugin API:
    - the plugin API package alone, without its subpackages;
    - whole trees for Vert.x core, Netty, Jackson core/databind/annotations, SLF4J and OpenTelemetry API/context.
- A shared class always comes from Core. A copy bundled in a plugin's jars is ignored, and a shared class Core lacks is
  not found. Core logs one warning per directory whose jars hold such copies, naming:
  - the number of jars;
  - the first ten jar names;
  - the count of entries per shared package.
- `META-INF/services` lookups through a plugin's code return only its directory's descriptors.
- What a provider declares is read under the directory's thread context class loader (TCCL): `id`, `description`,
  `targets` and `settingsSchema`, which together make the provider's metadata.
- Directory providers are then wrapped in `ScopedPlugins` decorators. `create` runs on the plugin's base context of
  the event loop, `handle` and Core's calls into the answer on a call context of the plugin's holding a copy of the
  request's locals (`PluginDirectoryRuntime`): Vert.x sets the plugin's loader on every dispatch there, so the plugin's timers,
  `executeBlocking` tasks, client callbacks and host answers run under it too. Core's side of the answer goes back to
  the request's context. Checked end to end by `PluginContextApiTest`.
- The plugin contexts get Core's async task executor as their worker pool, so a plugin's `executeBlocking` tasks run
  as Core's do: a virtual thread per task by default, counted in the `dial_async_*` metrics, with no limit of their
  own.
- The `kotlin-reflect` metadata rule is gone from `build.gradle`. A plugin bundles its own Kotlin.
- Docs:
  - the class loading section and the event loop and blocking work rules of `docs/dynamic-settings/plugins.md`;
  - the async task metrics of `docs/tracing.md` and the `asyncTaskExecutor.useVirtualThreads` row of `README.md`;
  - the `aidial-core-plugin-api` row of `CLAUDE.md`.

## Verification

- `npx -y @fission-ai/openspec@1.14.3 validate --all --strict`: pass.
- `./gradlew checkstyleMain checkstyleTest`: pass.
- Targeted tests, all passing in one run:
  - `:server:test` with `com.epam.aidial.core.server.plugin.*`, `com.epam.aidial.core.server.config.*`, `*Plugin*`
    and `Embedded*`, and `com.epam.aidial.core.server.vertx.AsyncTaskExecutorTest`;
  - `:plugin-samples:test`.
- Full `./gradlew test` after the merge of `development`:
  - server: 4779 tests, one failure in `AdminSystemImportApiTest.testModeIsCaseInsensitive`, which is unrelated to
    plugins and passes when re-run on its own;
  - config, credentials, storage, openapi-generator and plugin-samples: 0 failed.

## Drift from design.md

- The settings schema compile runs under Core's TCCL, not the plugin's. The schema library finds the bundled draft-07
  meta-schema through the TCCL. D3 corrected.
- `ScopedProvider` does not forward the deprecated `type()`, which Core reads only through `id()`. D3 corrected.
- The test fixture `JarEchoPluginProvider.writeJar` copies superclasses and nested classes into the jar, because a
  plugin's loader does not see the test classpath. `RemoteRef` reads its URL from a system property, because the
  plugin's copy of the class has its own statics.

- The requirement text no longer lists the shared packages (strict validation caps it at 500 characters). The list
  lives in `SharedPackages` and `docs/dynamic-settings/plugins.md`.

## Not done

- In `ai-dial-model-provider-plugin` (a separate PR, outside this repository):
  - bundle Kotlin reflection and its other private libraries;
  - check that Messages, Responses and translated requests still go through Core.
- Global OpenTelemetry for plugins, and a separate physical shared loader (out of scope, see `proposal.md`).
