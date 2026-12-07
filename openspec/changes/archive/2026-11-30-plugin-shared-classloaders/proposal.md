# Proposal

## Why

A plugin uses Core's copy of every library on Core's classpath, even when it bundles another version, and a library
family split across the two loaders can fail at first use. The provider plugin's Kotlin reflection failure needed
#2383's Core-side workaround, so dependency isolation is a concrete need rather than a future one.

## What Changes

- **BREAKING:** a plugin directory's loader no longer has Core's loader as its parent. It sees the JDK, its own jars
  and a fixed list of shared packages, which it gets from Core's loader: the plugin API, Vert.x core, Netty, Jackson
  core/databind/annotations, SLF4J and OpenTelemetry API/context. The list is published as `SharedPackages` in the
  plugin API. Every other class comes from the plugin's jars only.
- A plugin directory's `META-INF/services` lookups return only that directory's descriptors.
- Core runs plugin code on Vert.x contexts of the plugin's own, whose class loader is the plugin's loader, so the
  plugin's code and the asynchronous work it schedules on Vert.x run under its loader. A request's call holds a copy
  of the request's context data, so the plugin's logs and traces stay attributed to the request.
- A plugin's `executeBlocking` tasks run on Core's async task executor, as Core's own blocking tasks do: a virtual
  thread per task by default instead of Vert.x's bounded worker pool, counted in the same `dial_async_*` metrics.
- A plugin jar's copies of shared classes are ignored, with one bounded startup warning per directory. A shared class
  that Core lacks never falls back to the plugin's copy.
- Remove #2383's rule that adds `kotlin-reflect` beside Core's `kotlin-stdlib`: plugins bundle their own Kotlin.
- Directory layout, `plugins.include` / `plugins.exclude`, startup error checks, launch scripts, Docker image, logging
  and telemetry setup stay as they are.

Out of scope: registering Core's OpenTelemetry SDK as `GlobalOpenTelemetry` for plugins; a separate Shared runtime or
launcher; a compatibility mode; native-library isolation; plugin hot reload; a limit or a metric tag for one
plugin's blocking tasks.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `plugin-registry`: "Plugin directories loaded apart" changes from "sees Core's classes, Core's copy wins" to "sees
  the JDK, the shared packages and its own jars". Added: "Plugin code runs under its loader", "Plugin calls hold the
  request's data" and "Plugin blocking tasks run as Core's".

## Impact

- Addresses [#2260](https://github.com/epam/ai-dial-core/issues/2260): plugin/Core version conflicts and split library
  families are covered; plugin-to-plugin isolation already exists and stays.
- Uses the explicit shared boundary of [#2385](https://github.com/epam/ai-dial-core/issues/2385) (closed as a
  duplicate; its [proposal #2384](https://github.com/epam/ai-dial-core/pull/2384) was not merged).
- Replaces [#2383](https://github.com/epam/ai-dial-core/pull/2383)'s workaround.
- Supersedes: 2026-11-17-plugin-directories D4 (parent-first loading with Core's loader as parent); one loader per
  directory stays.
- Depends on a separate PR in [ai-dial-model-provider-plugin](https://github.com/epam/ai-dial-model-provider-plugin):
  its jar must bundle Kotlin reflection and its other private libraries, and exclude exactly the shared packages. That
  PR must ship before or with the Core release that carries this change.
- Breaking for plugin authors: a plugin that relied on a Core-private library (Guava, Kotlin, Jackson modules, other
  Vert.x modules) now fails with `NoClassDefFoundError` until it bundles that library. No HTTP endpoint, config field
  or stored record changes.
