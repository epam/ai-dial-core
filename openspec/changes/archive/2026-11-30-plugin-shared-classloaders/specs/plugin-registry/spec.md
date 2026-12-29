## MODIFIED Requirements

### Requirement: Plugin directories loaded apart
Each plugin directory SHALL be loaded apart from Core and from the other directories: its code sees the JDK's
platform modules, the jars directly in its directory and Core's classes of the packages listed in `SharedPackages`,
and no other class. A shared-package class SHALL always be Core's, and Core SHALL log one warning per directory whose
jars carry copies. A `META-INF/services` lookup through a directory's code SHALL return only its own descriptors.

#### Scenario: Two plugins with their own copy of a class
- **WHEN** `<plugins.dir>/custom/a/` and `<plugins.dir>/custom/b/` each hold a provider and a different class of the
  same name
- **THEN** Core starts, and each provider's code gets the class of its own directory

#### Scenario: Core's private library not visible
- **WHEN** a plugin directory's code asks for a class Core carries outside the shared packages (a Core class, Guava,
  Kotlin) and its jars do not hold it
- **THEN** the class is not found

#### Scenario: Plugin's copy of a Core-private class
- **WHEN** a plugin directory's jars hold a class of the same name as a Core class outside the shared packages
- **THEN** the plugin's code gets the copy from its own jars

#### Scenario: Provider in a subpackage of the plugin API
- **WHEN** `<plugins.dir>/samples/forward/` holds the jar of the repository's sample plugin, whose provider is
  `com.epam.aidial.core.plugin.samples.ForwardOriginPluginProvider`
- **THEN** Core starts and serves plugin id `forward`

#### Scenario: Jar named by a manifest Class-Path
- **WHEN** a plugin directory holds a jar whose manifest `Class-Path` names a jar outside the directory, and that jar
  and a later jar of the directory both hold a class
- **THEN** the plugin's code gets the class from the directory's jar

#### Scenario: Shared class is Core's
- **WHEN** a plugin directory's jars hold a copy of a shared-package class such as `io.vertx.core.Vertx`, and a
  shared-package class Core does not have
- **THEN** the plugin's code gets Core's `io.vertx.core.Vertx`, and the class Core does not have is not found

#### Scenario: Bundled shared classes warned once
- **WHEN** twelve jars of `<plugins.dir>/custom/echo/` hold classes under `io/vertx/core/`, some under
  `META-INF/versions/25/`
- **THEN** Core starts and logs one warning naming `custom/echo`, `12 jars`, the first ten jar names and the count of
  such entries per shared package

#### Scenario: Service descriptors of the directory only
- **WHEN** a plugin directory's code looks up `META-INF/services/com.epam.aidial.core.plugin.PluginProvider`
- **THEN** it gets the descriptors of its own jars and none of Core's

## ADDED Requirements

### Requirement: Plugin code runs under its loader
Core SHALL run a plugin directory's code with the directory's loader as the thread context class loader: `create`,
`handle`, `validate`, `close`, what a provider declares, and Core's calls into the plugin's answer and its body. The
work the plugin schedules on Vert.x from that code (timers, `executeBlocking` tasks) and the answers of its host calls
SHALL run under it too. Core's handlers on the plugin's answer SHALL run on the request's context.

#### Scenario: A request's plugin code and its asynchronous work
- **WHEN** a directory plugin serving a chat completion sets a timer and runs an `executeBlocking` task from `handle`,
  and calls another deployment through its host
- **THEN** `handle`, the timer, the task, the call's answer and the handlers on the call's body run with the plugin's
  loader as the context class loader

#### Scenario: Timers set up in create
- **WHEN** a directory plugin sets a timer in `create`
- **THEN** `create` and every tick of the timer run with the plugin's loader as the context class loader

#### Scenario: Core's handlers on the answer
- **WHEN** a plugin emits its answer's body on a context other than the request's
- **THEN** Core's handlers on the body run with the request's context current

### Requirement: Plugin calls hold the request's data
Core SHALL call `handle` on a context of the plugin's own, on the request's event loop, holding a copy of the request
context's data, so that the plugin's log records name the request and its trace is the request's. The work the plugin
schedules from `handle` SHALL hold that copy too. `create` SHALL run on a context that holds no request's data.

#### Scenario: The request's trace
- **WHEN** a directory plugin serves a request
- **THEN** the trace id its code sees in `handle` is the one Core returns to the client

#### Scenario: Asynchronous work of a request
- **WHEN** a directory plugin sets a timer and runs an `executeBlocking` task from `handle`
- **THEN** both see the request's data

#### Scenario: Create holds no request
- **WHEN** a directory plugin is created by the first request that names its entry, and sets a timer in `create`
- **THEN** neither `create` nor the timer sees that request's data

### Requirement: Plugin blocking tasks run as Core's
A plugin's `vertx.executeBlocking` tasks SHALL run as Core's own blocking tasks: a virtual thread per task when
`asyncTaskExecutor.useVirtualThreads` is `true` (the default), Vert.x's worker pool when it is `false`, with no limit
of the plugin's own. Each SHALL count in `dial_async_task_start_delay` and `dial_async_task_duration`, as Core's do.
A task that fails SHALL fail its future.

#### Scenario: Virtual thread by default
- **WHEN** a directory plugin runs an `executeBlocking` task while serving a request, with the default settings
- **THEN** the task runs on a virtual thread

#### Scenario: Counted as Core's tasks
- **WHEN** an ordered and an unordered `executeBlocking` task run on a plugin's context, with
  `asyncTaskExecutor.useVirtualThreads` `true` and then `false`
- **THEN** each runs on a virtual thread exactly when the setting is `true`, and each adds one sample to
  `dial_async_task_start_delay` and to `dial_async_task_duration`

#### Scenario: Failed task
- **WHEN** a plugin's `executeBlocking` task throws
- **THEN** its future fails with that exception
