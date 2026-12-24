# Design

## Context

Core starts with all its jars on one application classpath. At start it creates one `URLClassLoader` per enabled
plugin directory, with Core's loader as parent, so every class on Core's classpath wins over a plugin's copy and the
plugin also inherits Core's `META-INF/services` descriptors. The registry finds providers once; plugin instances are
created lazily, validated on config writes and rebuilds, and closed off the event loop. Vert.x and Jackson types cross
the plugin API, so those must be one copy. Core calls plugin code without setting the thread context class loader
(TCCL, the loader some libraries use to find services and resources), so plugin code runs with Core's.

Today:

```mermaid
sequenceDiagram
    participant Core as Core loader
    participant Plugin as Plugin loader
    Core->>Plugin: Create loader parented by Core
    Plugin->>Core: Ask for any class
    Core-->>Plugin: Core's class when present
    Plugin->>Plugin: Own jars otherwise
```

After:

```mermaid
sequenceDiagram
    participant Core as Core loader
    participant Filter as Shared filter
    participant Plugin as Plugin loader
    Core->>Plugin: Create loader over Filter
    Plugin->>Filter: Ask for a class
    Filter->>Core: Only a shared-package class
    Core-->>Plugin: Shared class
    Plugin->>Plugin: Any other class from own jars only
```

## Decisions

### D1. Plugins see a fixed list of shared packages, taken from Core's own loader

The plugin loader's parent is a filter whose own parent is the JDK platform loader. The filter forwards a class or
resource request to Core's loader only when the name falls under one of these entries, published in the plugin API
as `SharedPackages.entries()` (the list `shared-packages.txt` holds). The plugin API package is shared alone, without
subpackages, so a plugin may keep its own code in one (the repository's sample does, in
`com.epam.aidial.core.plugin.samples`). An entry ending in `.*` is a package tree, shared with all its subpackages:

```text
com.epam.aidial.core.plugin
io.vertx.core.*
io.netty.*
com.fasterxml.jackson.core.*
com.fasterxml.jackson.databind.*
com.fasterxml.jackson.annotation.*
org.slf4j.*
io.opentelemetry.api.*
io.opentelemetry.context.*
```

Every other class resolves from the JDK platform loader or from the directory's own jars, never from Core or
another directory. JDK modules that the JVM defines to the application loader (`jdk.compiler`, `jdk.attach`,
`jdk.jshell`, `jdk.jdi`) are therefore not visible to plugins.
Loading a shared prefix goes to the filter and never to the plugin's jars, so a missing shared class fails rather
than loading a bundled copy. Only the jars directly in the directory count: `URLClassLoader` also searches the jars
a manifest `Class-Path` names, right after the jar that names them, so the plugin loader skips any class or resource
found there and takes the first one in a listed jar instead. Shared classes are defined by Core's loader, so the
logging backend and the OpenTelemetry SDK stay where they are today and Core keeps configuring them.

**Rejected: a separate Shared loader below Core, started by a launcher** - it also stops shared libraries from
reaching Core-private classes, but it needs a bootstrap module, a split distribution and new start scripts; Logback
in Shared cannot load Core's JSON layout by name, so a custom `logback.configurationFile` would stop working; the
OpenTelemetry SDK and Java agents need new wiring; and the test suite would run on a flat classpath that production
no longer has. Plugins see the same classes either way.
**Rejected: keep Core's loader as the parent** - dependency sharing stays a side effect of Core's build.
**Rejected: share the plugin API package as a tree** - a plugin whose code sits in a subpackage, like the sample,
would have its own classes looked up in Core and fail to load.
**Rejected: follow manifest `Class-Path` into the directory** - the directory's jar list is the one place that says
what a plugin carries; the bundled-class warning and the duplicate checks read only that list.
**Rejected: expose all of Vert.x, Jackson or OpenTelemetry** - plugins would borrow Core's extension modules again.
**Rejected: child-first for every package** - two copies of Vert.x, Netty or Jackson types break the plugin API.

### D2. Service descriptors stay private to each plugin directory

`getResource` and `getResources` for `META-INF/services/*` on a plugin loader return only that directory's
descriptors, and the filter returns none. Core finds `PluginProvider` through the directory's loader, which now finds
only the directory's providers, so the old filter by registered class name is no longer needed; the directory's
registered class names still drive the "no provider" and duplicate-registration checks. A plugin's private
libraries find their own services (HTTP clients, Jackson modules, Kotlin reflection) the same way.

**Rejected: inherit Core's descriptors** - a private library could find a Core provider built against other versions.
**Rejected: decide ownership by the service interface's package** - the shared `PluginProvider` and Jackson `Module`
interfaces have plugin-private implementations.

### D3. Plugin code runs on Vert.x contexts whose class loader is the plugin's

The registry creates each directory's providers and reads what they declare (`id()`, `description()`, `targets()`,
`settingsSchema()`) with the directory's loader as the TCCL. Core's own checks of what it read, the settings
schema compile included, run under Core's TCCL: the schema library finds the bundled draft-07 meta-schema through it.
It wraps each directory provider in a decorator as it creates it, before reading what the provider declares, and
keeps the provider's own class name for its error messages. The decorator forwards every method of
`PluginProvider` that Core calls, default ones included: one it left to the interface's default would hide what the
provider declares. The deprecated `type()` is not forwarded; Core reads it only through `id()`. Providers on Core's
classpath are not wrapped. A `null` plugin, future, response or body stays `null`, so the existing error answers
still apply.

A Vert.x context carries a class loader, which Vert.x sets as the TCCL whenever it runs something on the context: a
callback, a timer, an `executeBlocking` task, a future's listener. So the decorator runs plugin code on contexts of
the plugin's own, created with the directory's loader, one base context per event loop (`PluginDirectoryRuntime`, one per plugin directory):

- `create` runs on the plugin's base context of the current event loop: the timers and clients the plugin sets up
  there keep a context that holds no request, rather than the duplicated context of the request that came first.
- For each attempt, the embedded request calls `handle` on a duplicate of the plugin's base context on the request's
  event loop, the call context, holding a copy of the request context's local data: the `ProxyContext` the log layout
  reads, the OpenTelemetry context, and whatever else Core and Vert.x keep there. Core's calls into the response and
  its body stream run on that context too, and the host completes its answers and `cancelled()` there.
- What a provider declares, `validate` and `close` have no context to run on and set the TCCL alone.

Everything the plugin schedules from its code then gets its loader from Vert.x: timers, `runOnContext`,
`executeBlocking`, the event bus, its own Vert.x clients and the host's futures, with no wrapper per object; threads it
creates inherit it. Core's side goes the other way: the embedded request takes the plugin's answer, and Core's
handlers on the plugin's body run, with the request's context current, and each call's child pass runs on a duplicate
of the request's context. Both contexts share the request's event loop, so Core and the plugin still take turns on
one thread.

**Rejected: set the TCCL in a decorator around each call, and wrap each object a callback can reach** - the host's
futures and answer bodies need wrappers of their own, and the plugin's own Vert.x callbacks (timers,
`executeBlocking`, its clients) and the threads it starts stay under Core's loader.
**Rejected: hand the plugin a decorated `Vertx`** - about 90 methods, and the objects it returns (clients, futures,
streams) would need decorating in turn; Vert.x itself casts a `Vertx` it is given to `VertxInternal`.
**Rejected: set the TCCL at each call site in Core** - five classes would carry the loader alongside the plugin, and
a new call site could forget it.

### D4. Bundled shared classes are ignored with one bounded warning

While opening a directory's jars, Core reads entry names (not class bytes), including `META-INF/versions/<n>/`
entries, and counts those under a shared prefix. One warning per directory names it, the number of such jars, the
first ten jar names and a count per entry of the shared list, as the list writes it (`io.vertx.core.*`). Malformed-jar, duplicate-provider, duplicate-id and missing-provider
errors stay as they are.

**Rejected: refuse such a plugin** - fat jars commonly carry these classes, and the ignored copies are harmless.
**Rejected: ignore silently** - operators lose the first clue to a later linkage error.

### D5. Remove the `kotlin-reflect` metadata rule without a compatibility mode

Kotlin is not a shared package, so Core's `kotlin-stdlib` is invisible to plugins and the #2383 rule has nothing left
to fix. Plugins bundle `kotlin-stdlib` and `kotlin-reflect` together.

**Rejected: a switch back to parent-first loading** - it keeps the accidental contract and hides missing packaging.

### D6. A plugin's blocking tasks run on Core's async task executor

Plugins are Core's own components, and one may sit on a request's critical path. Its contexts are created with Core's
worker pool (`AsyncTaskExecutor.workerPool()`), so `executeBlocking` on them runs as Core's blocking tasks do: a
virtual thread per task when `asyncTaskExecutor.useVirtualThreads` is `true`, Vert.x's worker pool when it is `false`.
Each task is measured as a task submitted to the executor: `dial_async_tasks_queued`, `dial_async_task_start_delay`
and `dial_async_task_duration`. The pool wraps the executor and adds no meter of its own; Vert.x dispatches the task
on the plugin's context, so the plugin's loader and the request's data still apply. A plugin bounds its own work:
timeouts, a limit per external service.

**Rejected: Vert.x's shared worker pool, as before** - `vertx.workerPoolSize` platform threads cap every plugin's
blocking work, Core's own runs elsewhere, and only Vert.x's pool metrics see it.
**Rejected: a worker pool per plugin directory** - a limit that a plugin on the critical path does not need, and one
more setting to size.
**Rejected: a plugin tag on the meters** - more than Core's own tasks get; a task is told apart by its trace.
**Rejected: `VertxInternal.wrapWorkerPool`** - it registers an unnamed Vert.x pool metric next to Core's.

## Differences from today

| What | Today | After | Requirement |
| --- | --- | --- | --- |
| Core's private classes | Visible to plugins, Core's copy wins | Invisible; the plugin's copy is used | plugin-registry: Plugin directories loaded apart |
| Shared packages | Core's copy wins, a missing one loads from the plugin | Core's copy always, never the plugin's | same |
| Plugin service lookup | Directory's and Core's descriptors | Directory's only | same |
| TCCL in plugin code | Core's | The plugin's loader, set by Vert.x on every dispatch on the plugin's own contexts, the plugin's own async work included | plugin-registry: Plugin code runs under its loader |
| Request data in plugin code | The request's context | A copy of it on the plugin's call context; none in `create` | plugin-registry: Plugin calls hold the request's data |
| A plugin's `executeBlocking` threads | Vert.x's shared worker pool, `vertx.workerPoolSize` platform threads | Core's async task executor: a virtual thread per task by default | plugin-registry: Plugin blocking tasks run as Core's |
| Metrics of a plugin's blocking tasks | Vert.x's worker pool metrics only | `dial_async_*`, as Core's tasks; no plugin tag | same |
| Bundled shared classes | Silently shadowed | Ignored, one warning per directory | design D4 |
| `kotlin-reflect` in Core | Added beside `kotlin-stdlib` | Not added | design D5 |
| Manifest `Class-Path` jars | Loaded, e.g. `<plugin>/lib/*.jar` | Ignored; only jars directly in the directory | design D1 |
| JDK modules on the application loader | Visible through Core's loader | Not visible | design D1 |
| Plugin's own Netty module or OpenTelemetry incubator | Core's copy if present, else the plugin's | Core's copy, or not found | plugin-registry: Plugin directories loaded apart |

## Effect per request

| Work | Today | After | How it is measured |
| --- | --- | --- | --- |
| Core passes, body copies and parses | Existing embedded-plugin flow | Unchanged | `Embedded*ApiTest` unchanged |
| Redis / blob round trips | Existing | Unchanged | No storage call in loader or decorator code |
| Plugin contexts | None | One duplicated context per attempt holding a copy of the request's local data (a few entries); a context switch (two thread fields) per call into plugin code and per Core callback from it; one wrapper object per plugin, response and body; one base context per plugin directory per event loop, created once | `ScopedPluginsTest`, `PluginContextApiTest`; no timing measured |
| A plugin's blocking task | A task on Vert.x's worker pool | A virtual thread, one measured-task wrapper, a queued-gauge update and two timer samples, as a Core task | `AsyncTaskExecutorTest`; no timing measured |
| Class resolution | Parent first | Prefix check per class load, at class-loading time only | `PluginClassLoaderTest` |

Startup also reads the entry names of every jar in an enabled plugin directory once.

## Risks / Trade-offs

- **Shared classes can still reach Core-private classes.** Vert.x, Jackson and Netty are defined by Core's loader;
  a lookup they make by name or through their own loader can find Core's private libraries. Plugins cannot do so
  directly. Closing that gap needs the rejected separate Shared loader.
- **Plugins get no tracer through `GlobalOpenTelemetry`.** Core does not register its SDK globally, as today.
  Trace context does cross the boundary (one copy of `io.opentelemetry.context`).
- **Threads made outside plugin code lose the TCCL.** Shared pools (`ForkJoinPool.commonPool`) and global threads of
  shared libraries (Netty's `GlobalEventExecutor`) run under the loader they started with. Plugin authors own it; the
  docs say so.
- **Request locals are copied into the call context, not shared.** What Core puts in the request's context after the
  call starts does not reach the plugin, and what the plugin puts in its own stays there, as for a host call's child
  pass today.
- **The plugin contexts use Vert.x internals** (`VertxInternal.createEventLoopContext` with a `WorkerPool`,
  `VertxInternal.getWorkerPool`, `ContextInternal` dispatch), as the embedded proxy classes already do; a Vert.x
  upgrade needs `PluginContextApiTest` and `AsyncTaskExecutorTest` to pass.
- **Nothing caps a plugin's blocking tasks** (D6). A slow external service holds more virtual threads the longer it
  is slow; the plugin bounds its own calls.
- **A plugin's blocking tasks are not told apart in the metrics**, and an `ordered` batch counts as one task: Vert.x
  submits one runner per batch.
- **A shared tree is wider than the part that crosses the API.** `io.netty.` takes every Netty module, including ones
  Core does not ship (MQTT, STOMP, io_uring transport) and `io.netty.internal.tcnative`; `io.opentelemetry.api.`
  takes the alpha `io.opentelemetry.api.incubator`. A plugin cannot bring its own copy of these. Narrowing the list
  later is a contract change for plugins, so it stays as #2385 drew it.
- **OpenTelemetry context storage is chosen once, through the TCCL.** If it were first chosen inside a plugin call,
  the plugin loader would hide Core's Vert.x storage provider. Core sets up tracing and the logging appender before
  it loads the plugin directories, so the choice is made under Core's TCCL.
- **The shared list fixes one version per shared library.** The bundled-class warning helps diagnosis but does not
  prove a plugin's compiled version matches.
- **Plugins carry their own copies of libraries Core also has**, adding metaspace per directory.
- **Native libraries** can still collide across loaders; this is not process isolation.

## Migration Plan

1. Ship the model-provider plugin PR that bundles Kotlin reflection and its other private libraries and excludes
   exactly the shared packages.
2. Release Core with this change and the rebuilt plugins together. Mounts and settings do not change.
3. Roll back Core and plugins together: a plugin packaged for this loader can carry private copies that parent-first
   Core would override.

## Code map

On `development`:

- `server/src/main/java/com/epam/aidial/core/server/plugin/PluginRegistry.java:load`, `addProviders`, `describe`,
  `listJars`, `Entry`: directory loaders, provider discovery and the reading of what a provider declares under the
  directory's TCCL, the bundled-shared and manifest Class-Path warnings (`IgnoredJarContentReport`), and the wrapping of each directory provider as it is
  created.
- `server/src/main/java/com/epam/aidial/core/server/plugin/PluginManager.java:create`, `createOutsideRequest`,
  `closePlugin`: unchanged callers of the wrapped provider and plugin.
- `server/src/main/java/com/epam/aidial/core/server/config/ConfigPostProcessor.java:validatePlugin`: unchanged caller
  of the wrapped `validate`.
- `server/src/main/java/com/epam/aidial/core/server/proxy/embedded/EmbeddedProxyRequest.java:send`,
  `toProxyResponse`, `EmbeddedProxyResponse.java` and `VertxHostDelegate.java`: the call context of each attempt,
  Core's side back on the request's context, and child passes on duplicates of the request's context.
- `aidial-core-plugin-api/src/main/java/com/epam/aidial/core/plugin/PluginProvider.java`, `Plugin.java`,
  `Response.java`: the interfaces the decorators implement.
- `plugin-samples/src/main/java/com/epam/aidial/core/plugin/samples/ForwardOriginPluginProvider.java`: a provider in a
  subpackage of the plugin API; `server/build.gradle` hands its jar to the server tests.
- `build.gradle`: the `kotlin-stdlib` component metadata rule.
- `server/src/main/java/com/epam/aidial/core/server/vertx/AsyncTaskExecutor.java:workerPool`, `MeasuredExecutor`:
  Core's executor as a Vert.x `WorkerPool`, each task measured as a submitted one (D6); `AiDial.java` hands it to
  `PluginRegistry.load`.
- New, with no counterpart on `development`: `SharedPackages` (plugin API), `PluginClassLoader`,
  `SharedClassLoader`, `CallScope`, `PluginDirectoryRuntime` and `ScopedPlugins` (server `plugin` package), and
  `ContextUtil` (server `vertx` package).
- Tests: `PluginRegistryTest` (`testSamplePluginJarIsLoaded`, `testCorePrivateClassesAreHiddenFromPluginDirectories`),
  `PluginClassLoaderTest`, `CallScopeTest`, `ScopedPluginsTest`,
  `KotlinRuntimeTest`, `PluginContextApiTest` (a directory plugin serving a request end to end),
  `AsyncTaskExecutorTest` (`workerPoolRunsContextBlockingTasksAsMeasuredTasks`, `workerPoolFailedTaskFailsItsFuture`),
  `EmbeddedProxyResponseTest`; `config/JarEchoPluginProvider.java:writeJar` writes real class bytes into fixture jars.
- Docs: `docs/dynamic-settings/plugins.md` (class loading section, the event loop and blocking work), `docs/tracing.md`
  (async task metrics), `README.md` (`asyncTaskExecutor.useVirtualThreads`), `CLAUDE.md` (plugin API module row).
