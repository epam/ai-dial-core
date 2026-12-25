# Dynamic Setting for Plugins (preview)

A plugin is Java code that DIAL Core runs in process, instead of calling a service over HTTP. The code comes as a jar that Core loads at start; a `plugins` entry declares one instance of that code with its own settings.

> **Preview.** Plugins are in preview. Until they are declared stable, a DIAL Core release may change them in a backward-incompatible way: the `plugins` entries, the `dial-plugin://` base URLs that name them, the plugin endpoints of the Configuration API (`x-preview` in the OpenAPI specification), and the `aidial-core-plugin-api` module (`com.epam.aidial:aidial-core-plugin-api`) a plugin jar compiles against. A plugin jar is built for one DIAL Core version; rebuild it when you upgrade.

> In this version a plugin can answer a deployment interface in place of an HTTP origin, or an interceptor in place of an interceptor service: see [Origin plugins](#origin-plugins). Request and response filters come in a later version.

## plugins

A map of plugin instances.

* `<plugin_name>`: A unique name for this instance. Keep it URL-safe; a name containing `/` in a config file is dropped with a warning.

### plugins.<plugin_name>

* `pluginId`: **Required.** The id of the plugin code that serves this instance, as its provider declares it. Which ids exist depends on the jars loaded at start (see [Plugin code](#plugin-code)).
* `settings`: An object with the settings of this instance. Only the plugin code reads it; DIAL Core asks that code to check it. Optional, `{}` when absent.

No other field is accepted, except `type`, the deprecated name of `pluginId`. DIAL Core still reads `type` everywhere it reads an entry (the Configuration API, `/v1/admin/validate` and `/v1/admin/apply` manifests, the config files and the entries already in the bucket), but it stores and returns `pluginId` only, so an entry in the bucket moves to `pluginId` on its next write. An entry with both names is refused (`400` on a write). DIAL Core reads each config file on its own before it merges the files, so a later file that gives `pluginId` replaces the `type` of an earlier one, whichever plugin it names. Warnings name `pluginId` whichever name the entry used.

**Example**

```json
"plugins": {
    "my-plugin": {
        "pluginId": "example",
        "settings": {
            "greeting": "hello"
        }
    }
}
```

Here `example` stands for the id of a jar you deploy; DIAL Core ships no plugin code of its own.

`settings` hold no secrets: DIAL Core stores them as written, in the config files and in the `platform` bucket, and returns them as written. A plugin that needs credentials gets them from the environment of the DIAL Core pod.

## How an entry is checked

DIAL Core checks each entry against the plugin code its `pluginId` names, on every write and on every config reload. Two things can be wrong, and they are treated differently:

* **The settings are rejected by the plugin code.** The entry itself is wrong. When the plugin code declares a [settings schema](#settings-schema), DIAL Core checks the settings against it first, and asks the plugin code only when the schema accepts them. Plugin code that fails while checking the settings counts as rejecting them, and so does a schema check that fails. A write through the Configuration API is refused with `422` and a warning whose `field` is `settings` or `settings.<path>`, whatever the mode; in `/v1/admin/validate` and `/v1/admin/apply` the entry's result is `FAILED` with that warning. On a reload, the default `config.onInvalidEntity: abort` keeps the previous config live; with `skip`, the entry alone is dropped and recorded as invalid, visible in `GET /v1/admin/health/config` and, for an entry in the bucket, in the entry's `GET` (`status: "invalid"`).
* **No loaded plugin code declares the id.** This is treated like a model that names an interceptor which does not exist. A write is refused with `422` and a warning on `pluginId`; in `/v1/admin/validate` and `/v1/admin/apply` the entry's result is `FAILED`. Add the query parameter `softValidation=true` to accept the entry anyway: the write answers `200`, `/v1/admin/validate` answers `VALID`, and `/v1/admin/apply` reports `APPLIED_INVALID`. On every reload, whatever `config.onInvalidEntity`, the entry alone is dropped and recorded as invalid until a pod loads code for its id, visible in `GET /v1/admin/health/config` and, for an entry in the bucket, in the entry's `GET` (`status: "invalid"`). A deployment that names the plugin stays valid, and its interface is unserved. This lets you write a declaration before every DIAL Core pod runs the version that carries its jar.

## Origin plugins

An origin plugin answers the requests of a deployment interface inside DIAL Core, in place of the HTTP call to the deployment's endpoint. A model, an application or an interceptor names it by a base URL of the form `dial-plugin://<plugin_name>`, in an interface entry's `base_url`:

```json
"interfaces": {
    "openaiChatCompletions": { "base_url": "dial-plugin://my-plugin" }
}
```

or in the deployment-level `baseUrl`, which serves every interface entry that declares no `base_url` of its own. The name is the text after `dial-plugin://` up to the next `/`; a path may follow it (`dial-plugin://my-plugin/v2`), and DIAL Core keeps it in front of the path it appends, as for an HTTP base URL. The scheme is lowercase. A plugin URL with no name is rejected, and so is one in `endpoint` or `responsesEndpoint`, which no plugin serves.

Any interface type can be served by a plugin: chat completions, embeddings, the Responses API with its item operations, and Anthropic Messages. An entry served by a plugin URL is a pass-through entry: `mode` stays absent or `passthrough`. Refer to [models](models.md) and [applications](applications.md) for the interface fields.

An interceptor's plugin receives what an HTTP interceptor service would, goes on along the chain by calling DIAL Core through its host, and gets no analytics row for its hop: see [Interceptors served by a plugin](interceptors.md#interceptors-served-by-a-plugin). The bullets below are about a model's or an application's plugin.

* **What the plugin receives.** The request DIAL Core would send to an HTTP origin at the plugin URL: the method, the path and query it would append to the base URL (after any path that follows the plugin's name), the same headers and the body. The headers carry the per-request key in `API-KEY`, `X-DIAL-DEPLOYMENT-FEATURES`, and for a model with upstreams the `X-UPSTREAM-*` headers of the chosen upstream. DIAL Core forwards the client's headers too, as it does to an HTTP origin, so trust `X-UPSTREAM-*` only for a model with upstreams: elsewhere the client may have set them. There is no `traceparent` header.
* **More than an HTTP origin gets.** The body as a parsed JSON object as well (`bodyTree`), so the plugin needs no parse of its own; it is read-only unless the plugin passes it to a call. And the caller (`caller`): the user id of a caller with a JWT, the caller's roles, and its project: the API key's, or the one the JWT's identity provider resolves from `costObjectPath`. A routing plugin needs no `/v1/user/info` call.
* **What DIAL Core does with the answer.** The same as with an HTTP origin's: a retriable status moves to the next upstream, the body is relayed as it arrives, usage is parsed and charged, and one analytics row is written. The row's `response.upstream_uri` is the plugin URL, `dial-plugin://<name>` with any path after the name, for a deployment without upstreams.
* **A compressed answer.** As for an HTTP origin, DIAL Core selects decoding from the first `Content-Encoding` header value, trimmed and matched case-insensitively as a whole; later header entries do not select decoding. If that value is `gzip`, `x-gzip`, `deflate`, `x-deflate` (zlib or raw deflate) or `snappy`, Core decodes the body and drops all `Content-Encoding` and `Content-Length` headers, so a plugin can hand over its upstream's body as received. Gzip accepts concatenated members, as for an HTTP origin; a malformed or truncated member fails as a broken body, and a streamed client's response is cut off. A deflate body must be one whole compressed stream: truncation or trailing data fails. This trailing-data check is stricter than the HTTP client's, which discards bytes after a deflate stream. For snappy, an incomplete final frame is discarded and decoding ends normally with the complete frames already decoded, as for an HTTP origin; a body cut between frames cannot be told from a whole one. Any other first encoding value, such as `br` or a comma-separated list, leaves the headers and body as given.
* **When the plugin cannot serve.** DIAL Core answers `502` `Failed to connect to upstream server`, without trying another upstream, when no `plugins` entry has the name, its plugin code is not loaded, or the plugin cannot be created from its settings. A Responses item operation answers `500` `Failed to process response operation` in these cases, as it does when its HTTP origin cannot be reached. A plugin that fails a call counts as an origin that failed to send its response headers.
* **When the client goes away first.** DIAL Core watches the client while the plugin works, and tells the plugin through `HostDelegate.cancelled()` when the client leaves before the answer, so the plugin can stop its upstream work. A plugin that then fails its answer ends the request quietly: no other upstream is tried, and no analytics row is written. An answer it still gives is handled as an HTTP origin's answer after its client went away: a model's answer is read to the end and charged.
* **Settings changes.** DIAL Core creates the plugin from the entry's settings on the first request it serves, and again on the first request after the entry changes, handing it DIAL Core's Vert.x instance for the clients and timers it needs. A settings edit applies to the next request, with no restart. DIAL Core calls the plugin's `close()` on a thread that may block, never on an event loop, so that the plugin releases its clients, caches and timers: on the replaced plugin when the first request after the change creates its replacement, on the plugin of a removed entry at the next request that names the entry, and on every plugin when DIAL Core shuts down. DIAL Core does not wait for the requests still in flight on a plugin it closes: a plugin that wants them to end first waits for them in `close()`. Requests racing on a new or changed entry share one plugin.
* **Log records.** A plugin logs through DIAL Core's SLF4J. The fields it attaches to a record as SLF4J key-value pairs (`log.atInfo().addKeyValue("model", m).log("routed")`) appear in the record's `Attributes` in DIAL Core's JSON log line, after DIAL Core's own attributes, which a field of the same name does not replace. They are not copied to the span.
* **Platform deployments only.** A plugin runs platform code, so only the platform config (the config files and the `platform` bucket) can name one. A custom application in any other bucket with a plugin URL in its `baseUrl`, an interface's `base_url` or an inline translator's `baseUrl` is refused with `422`, and is never served by a plugin.
* **Rollout.** Deploy the DIAL Core image that carries the plugin before writing config that names it: an older DIAL Core does not serve an interface by a plugin. Roll back by writing the HTTP base URL back in place of the plugin URL.

Plugin code runs on DIAL Core's event loop, on a Vert.x context of the plugin's own (see [Rules for plugin code](#rules-for-plugin-code)). It must not block (see [The event loop and blocking work](#the-event-loop-and-blocking-work)), and must answer and stream its body on the context it was called on.

### Calling another deployment

While it answers a request, an origin plugin can call DIAL Core in process with the `HostDelegate` its `handle` receives: another deployment, its caller's user info, or any other route of DIAL Core's API. DIAL Core serves the call as that request sent with the per-request key of the plugin's request, with no HTTP request into DIAL Core, no key lookup and, for a create operation, no second parse of the body.

A file upload or a WebSocket cannot be a call: a call with a multipart `Content-Type` or a WebSocket `Upgrade` header fails. A plugin sends those over HTTP, with the per-request key its request carries in `API-KEY`, as an HTTP origin does; DIAL Core checks that key as for any client.

* **What a call reaches.** A create operation: a `POST` to a deployments action (`/openai/deployments/<name>/chat/completions`, `completions` or `embeddings`), `/openai/v1/chat/completions`, `/openai/v1/responses` (or `/openai/responses`) or `/anthropic/v1/messages`; the last four name the deployment in the body's `model`. Or any other route of DIAL Core's API with its method, such as `new Call(HttpMethod.GET, "/v1/user/info", headers, null)`, whose answer is the one that request gets over HTTP with the key the plugin's calls carry. A call reaches the routes DIAL Core serves once it has authenticated a request, so not `OPTIONS`, `/health`, `/version`, `/openapi.yaml` or the MCP resource metadata. A Responses call with `"background": true` is refused: the call fails, and the plugin decides what to answer.
* **What the plugin passes.** The body, if any, as a parsed JSON object, which DIAL Core takes: a create operation's target changes it in place, so a plugin that calls twice with one body passes a copy; a create operation's call without a body fails. Any other route reads the body as JSON, and a body longer than the `resources.maxSize` setting is answered `413`, as over HTTP. The headers are copied. DIAL Core drops the ones it sets for an origin itself (`X-UPSTREAM-ENDPOINT`, `X-UPSTREAM-KEY`, `X-UPSTREAM-EXTRA-DATA`, `X-DIAL-CACHE-BREAKPOINT-PATH`, `X-DIAL-CACHE-EXTRA-METADATA`, `X-DIAL-OVERRIDE-NAME`, `X-DIAL-DEPLOYMENT-ID`, `X-DIAL-APPLICATION-ID`, `X-DIAL-APPLICATION-PROPERTIES` and `X-DIAL-DEPLOYMENT-FEATURES`) and `Content-Length`, so a plugin may pass its own request's headers on.
* **What the plugin gets back.** The answer as a plugin's own answer looks: the status and headers, then the body as it arrives. Any status is an answer: an unknown deployment gives `404`, one the caller may not use `403`, a limit reached `429`.
* **How the call is checked, charged and logged.** A create operation's call as a request the plugin's deployment sends DIAL Core with its per-request key: the target's role, consent and access checks, its limits against the caller's, a token-stats span under the plugin's request, a per-request key for the target's origin, and an analytics row with `parent_deployment` the plugin's deployment. The row carries its bodies as a row of a request over HTTP does, so a plugin's call logs them twice: in the plugin's row and in the target's row, which holds the body the plugin passed. A call to any other route is answered as that request is over HTTP with that key: no deployment's checks or limits, no per-request key and no row.
* **When a call ends.** When DIAL Core cancels the plugin's answer (the client went away, or a retry moved past it), or the plugin cancels the call's answer, the target's request stops as one whose client went away does: a model target still reads its origin to the end and charges it. When the plugin's request ends, or a router in decision mode falls back from the plugin's deployment to another candidate, DIAL Core cancels the answers of its calls that are still open, and answers a later call `401` `Unknown api key`.

A plugin that calls its own deployment calls itself again and again. DIAL Core stops such a chain at 32 deployments: the call past that gets the answer `400` `Call depth limit reached: 32`.

### Translating for a deployment

A [translator](translators.md#translators-served-by-a-plugin) may name a plugin by its `baseUrl`, `dial-plugin://<plugin_name>`. The interface stays in `translator` mode, and the plugin receives the request DIAL Core would send to the translator service. It converts the request, calls the deployment's `out` interface through its host, and answers with the converted answer.

* **Call `out`, never your own interface.** DIAL Core checks that the deployment serves `out` pass-through; it cannot check what the plugin calls. A plugin that calls the interface it translates is called again and again.
* **Limits.** The client's request is neither limit-checked nor charged; the plugin's call is. A plugin that answers by itself, without the call, is charged nothing.
* **Responses.** A plugin translating `openaiResponses` receives the item operations of the responses it created (`GET`, `DELETE`, `cancel`) and answers them itself. A call through the host refuses `"background": true`.

### Deciding for a router

A [router in decision mode](routers.md#decision-mode) may name a plugin by a plugin URL in an interface's `base_url` or in its `baseUrl`. That plugin then receives the router's decide request in process, `POST /decide` (after any path that follows the plugin's name) with the headers and body DIAL Core would send to a router service, and answers it with the verdict, `{"candidates": [...]}`, as a router service does. DIAL Core serves the deployment the verdict names in the same pass; the plugin's answer is no deployment's answer.

* **The key.** The decide request's `API-KEY` is the decide request's key, and the plugin's calls through its host carry it, as a router service's calls with that header do. Its other calls, such as the caller's user info or a file read, carry that key too. The caller is in the request, so a plugin rarely needs the user info.
* **When its calls end.** When the decide call ends, once DIAL Core has read the plugin's answer, DIAL Core cancels the plugin's calls still open and answers later ones `401`. A notice request (`X-DIAL-ROUTER-NOTICE: true`) carries no key: every call made while answering it is answered `401`.
* **Cancellation.** DIAL Core does not watch the client of a decide request. `HostDelegate.cancelled()` completes only when the plugin has not finished its answer, the status and the whole body, within the router's `decision.timeoutMs`; a plugin that finished its answer is never told.

### The forward sample

The module `plugin-samples` holds an origin plugin of id `forward`, with the settings `{"deployment": "<name>"}`. It sends each request on to that deployment through a call, and answers with the call's answer: a deployments action goes to the same action of that deployment, the other interfaces keep their path with `model` set to it. It forwards the create operations only: a Responses item operation or a Messages `count_tokens` request fails. It is a worked example of a call and the vehicle for measuring one. The default Docker image does not carry it; build an image with `--build-arg SAMPLE_PLUGINS=true` to put its jar in the plugin directory `samples/forward`, that is `/app/plugins/samples/forward`.

## Plugin code

DIAL Core loads plugin code once, at start, from its own classpath and from the plugin directories under the directory named by the static setting `plugins.dir` (default `plugins`, relative to the working directory; `/app/plugins` in the Docker image). A missing directory loads nothing. A jar registers its code, a `PluginProvider` whose `id()` is the id entries name, in `META-INF/services/com.epam.aidial.core.plugin.PluginProvider`, and compiles against the `aidial-core-plugin-api` module of DIAL Core (`com.epam.aidial:aidial-core-plugin-api`). See [Building a plugin](#building-a-plugin).

### Layout

Each plugin has a directory of its own, two levels below `plugins.dir`: `<plugins.dir>/<group>/<plugin>/`, which holds the plugin's jars, its libraries included. `<group>/<plugin>` is the plugin directory's path, which the logs and the settings below use; it is not the plugin id that entries name.

```
/app/plugins/
├── builtin/           plugins the DIAL Core image carries
│   └── echo/
│       └── echo-1.0.jar
└── custom/            plugins an environment mounts
    └── translator/
        ├── translator-2.3.jar
        └── some-library.jar
```

DIAL Core treats every group alike. By convention the DIAL Core image fills `builtin`, and an environment mounts its own plugins under `custom`, one mount per plugin (for example `/app/plugins/custom/translator`, one Kubernetes volume each). A volume mounted over a whole group hides what the image put there, so mount into `custom`, never over `builtin` or over `plugins.dir`. An empty group is fine. Directories whose name starts with a dot, and `lost+found`, which a formatted volume carries, are ignored at both levels.

Each plugin directory gets its own class loader. It sees the JDK's platform modules, its own jars and an explicit set of shared packages, not Core's private classes or another plugin's jars. Core and plugins use one copy of the plugin API, Vert.x core, Netty, Jackson core/databind/annotations, SLF4J and OpenTelemetry API/context. The exact list is published in the plugin API as `SharedPackages.entries()`, the entries of its `shared-packages.txt`: the plugin API package `com.epam.aidial.core.plugin` alone (a plugin may use its subpackages for its own code), and the other packages with all their subpackages. Other Vert.x, Jackson and OpenTelemetry packages are not shared.

A shared package tree is shared whole: every `io.netty` module (including ones DIAL Core does not ship, and `io.netty.internal.tcnative`) and `io.opentelemetry.api.incubator` come from DIAL Core or not at all, so a plugin cannot bring its own. JDK modules that the JVM puts on the application class loader rather than the platform one (`jdk.compiler`, `jdk.attach`, `jdk.jshell`, `jdk.jdi` and a few others) are not visible to plugins.

Shared classes come from DIAL Core's own class loader; every other class comes from the plugin's own jars only, even when DIAL Core carries the same library at another version. A plugin bundles everything outside the shared package list. Only the jars directly in the plugin directory count: a jar named by a manifest `Class-Path` entry (for example `lib/*.jar`) is not loaded, and a class or resource that such a jar also holds is not found, even when a jar of the directory holds it too; so put every jar in the plugin directory itself. DIAL Core logs one startup warning per plugin directory whose jars have a manifest `Class-Path`, with the number of such jars and the first ten of their names. Do not bundle shared classes: DIAL Core ignores those copies and logs one startup warning per plugin directory that has them, with the number of such jars, the first ten of their names and a count of copies per entry of the shared list (`io.vertx.core.*=24`). A shared-package class missing from DIAL Core never falls back to the plugin's copy.

Service discovery through a plugin loader reads only that directory's `META-INF/services` descriptors. How plugin code runs, and where the plugin's class loader does not reach, is in [Rules for plugin code](#rules-for-plugin-code).

DIAL Core does not start when:

* a jar lies directly in `plugins.dir` or directly in a group directory (the flat layout of earlier versions; the message names the jar);
* a jar of a loaded plugin directory cannot be opened, or its plugin code cannot be created;
* two jars of one plugin directory register the same plugin class (an old jar left beside its new version);
* a loaded plugin directory registers no plugin code (often a volume mounted one level off);
* two plugin classes declare the same id, in one plugin directory or in two, or one declares no id;
* a plugin class declares a settings schema DIAL Core refuses (see [Settings schema](#settings-schema)), declares no targets, or fails while DIAL Core reads what it declares; the message names the class and the plugin directory.

At start DIAL Core logs each plugin directory, `Loaded plugin directory custom/translator: ids [...]` or `Excluded plugin directory builtin/echo`. New plugin code needs a restart of DIAL Core; the `plugins` entries and their settings reload with the rest of the config.

### Rules for plugin code

A plugin's class loader keeps its libraries apart from DIAL Core's and from other plugins'. It is not a sandbox: plugin code runs in DIAL Core's JVM, on DIAL Core's threads, with DIAL Core's permissions. This section says how to use DIAL Core's event loops and threads, where the plugin's loader applies, the ways code leaves it, and what it does not isolate at all.

#### The event loop and blocking work

Plugin code runs on DIAL Core's event loops, which serve every request of DIAL Core, not only the plugin's. Time a plugin spends there is time those requests wait.

* Do not block an event loop: no blocking I/O, `Thread.sleep`, waiting on a lock, or long CPU work such as hashing, signing, compressing or encoding a large body. Run such work with `vertx.executeBlocking(task, false)`, and keep the event-loop part short.
* Do not wait on a future on an event loop (`join`, `get`). DIAL Core serves a `HostDelegate.call` on the event loop of the plugin's request, so waiting there for its answer never returns. Compose futures instead.
* Pass `false` as `ordered`. The default, `true`, runs the blocking tasks of every request on an event loop one at a time.
* `vertx.executeBlocking` runs a plugin's blocking tasks as DIAL Core runs its own: a virtual thread per task, with no pool to run out of, or Vert.x's worker pool of `vertx.workerPoolSize` threads when the `asyncTaskExecutor.useVirtualThreads` setting is `false`. They count in the same metrics as DIAL Core's: `dial_async_tasks_queued`, `dial_async_task_start_delay` and `dial_async_task_duration` (see [tracing](../tracing.md)). A pool the plugin creates itself, such as `vertx.createSharedWorkerExecutor(name, size)`, is bounded and not measured: prefer `executeBlocking`.
* A `ThreadLocal` value lasts one blocking task: with virtual threads, the default, each task runs on a new thread. Keep what tasks reuse, such as clients and caches, on the plugin's objects.
* One plugin serves the requests of all event loops: make its state safe for concurrent use.
* Create clients and other costly objects once, in `create`, and reuse them across requests.

#### Threads and the context class loader

Many libraries find classes, services and resources through the thread's context class loader: `ServiceLoader.load(type)` with one argument, Jackson's `findAndRegisterModules()` and class-name type ids, the provider discovery of cloud SDKs. They find the plugin's classes only while the plugin's loader is the context class loader.

DIAL Core runs plugin code on Vert.x contexts of the plugin's own, created with the plugin's loader, and Vert.x sets a context's class loader whenever it runs something on it:

* `create` runs on the plugin's context of the event loop it is called on. What the plugin sets up there (timers, clients) keeps that context, which belongs to no request.
* `handle` runs on a fresh context of the plugin's on the request's event loop, holding a copy of the request's context data: its trace, and the request the log records name. DIAL Core's calls into the answer and its body run there too. Complete the answer and emit its body on that context, the one `Vertx.currentContext()` returns in `handle`.
* What a provider declares, `validate` and `close` run with the plugin's loader set, on no context of the plugin's.

| Code | The plugin's loader is set |
| --- | --- |
| `create`, `handle`, `close`, `validate`, what a provider declares, DIAL Core's calls into the answer and its body | yes |
| What the plugin schedules on Vert.x from that code: timers, `runOnContext`, `executeBlocking` (on DIAL Core's blocking threads), the event bus, its own Vert.x clients' callbacks | yes |
| The futures of `HostDelegate.call` and `HostDelegate.cancelled`, and the handlers set on the body of a call's answer | yes |
| Threads the plugin creates while its code runs, platform or virtual, and the pools that create threads on demand from plugin code: a new thread takes the context class loader of the thread that creates it | yes |
| `ForkJoinPool.commonPool`: `CompletableFuture.*Async` without an executor, parallel streams, and libraries that use it | **no**: its threads always take DIAL Core's loader |
| Threads that existed before the plugin's code ran, or that DIAL Core or another plugin started: global threads of shared libraries, such as Netty's `GlobalEventExecutor` | **no** |
| A thread created with `Thread.Builder.inheritInheritableThreadLocals(false)` | **no**: it takes DIAL Core's loader |
| A Vert.x context the plugin creates on a thread of its own (`vertx.getOrCreateContext()` there, deploying a verticle from there) | only if that thread has the plugin's loader |

Rules:

* Do asynchronous work through Vert.x, from plugin code, and blocking work as [above](#the-event-loop-and-blocking-work). Pass an executor of the plugin's own to `CompletableFuture.*Async`, and avoid parallel streams.
* Where a library runs plugin code on a thread from the **no** rows, set the plugin's loader around it and restore the previous one afterwards, or hand the library a loader explicitly (`ServiceLoader.load(type, loader)`, `ObjectMapper.findAndRegisterModules()` replaced by `registerModules(ObjectMapper.findModules(loader))`).
* A library that sets the context class loader itself owns what follows; set it back if the library does not.
* In `close`, stop every thread, pool and timer the plugin started. DIAL Core does not do it for you: the plugin's contexts live as long as DIAL Core and are never closed. For example, when a settings change replaces the plugin, a timer the old plugin left running keeps firing, with the old settings, next to the new plugin's timer.

#### Ways out of the plugin's classes

The plugin's loader decides which classes the plugin's own code sees. Code can still reach other classes:

| Way | What it reaches | Rule |
| --- | --- | --- |
| A thread from the **no** rows above | DIAL Core's loader, for every context-loader lookup | as above |
| A lookup inside a shared library, which DIAL Core's loader defines: Jackson resolving a class-name type id or finding modules, Vert.x JSON mapping | DIAL Core's loader, when the context class loader does not find the class: DIAL Core's copy of a library, or nothing | keep such lookups on threads with the plugin's loader, or give the library the plugin's loader. Map JSON with an `ObjectMapper` of the plugin's own, not `JsonObject.mapTo` or `Json.decodeValue`, which use DIAL Core's mapper |
| `ClassLoader.getSystemClassLoader()`, the class loader of a shared object (`vertx.getClass().getClassLoader()`), reflection on DIAL Core's objects | every class of DIAL Core | never. DIAL Core's private classes have no compatibility promise, and the isolation is not a security boundary |
| Handing a plugin-private object to DIAL Core or to a shared library's global state: across the plugin API, or by registering a module, codec or provider with a shared singleton such as Vert.x's `DatabindCodec.mapper()` | DIAL Core holds the plugin's classes; other plugins may meet them | only shared types cross the plugin API; keep plugin-private objects out of shared singletons |

#### What the class loader does not isolate

These are one per JVM, shared by DIAL Core and every plugin. A plugin that changes them changes them for all:

* the shared packages' own static state: Vert.x's JSON mapper (`DatabindCodec`), Netty's settings (`ResourceLeakDetector.setLevel`, its `io.netty.*` system properties);
* system properties and environment;
* JDK-wide defaults: security providers (`Security.addProvider`), `SSLContext.setDefault`, `HttpsURLConnection` defaults, `Authenticator`, `ProxySelector`, `CookieHandler`, `URL.setURLStreamHandlerFactory`, the default `Locale` and `TimeZone`, the default uncaught exception handler, `java.util.logging` configuration;
* the process: `System.exit` and `Runtime.halt` stop DIAL Core, and shutdown hooks run only when the JVM ends;
* logging: a plugin logs through DIAL Core's SLF4J backend and configuration; it cannot bring a backend or configuration of its own. The MDC is per thread, and the event loop's threads are DIAL Core's: a value a plugin puts in the MDC shows in DIAL Core's log records on that thread until the plugin removes it;
* OpenTelemetry: DIAL Core registers no `GlobalOpenTelemetry`, so a plugin gets the trace context but no tracer from the global.

Leave these alone. Configure what a library needs on the library's own objects: its `SSLContext`, its proxy, its mapper.

#### Native libraries

* The JVM loads a native library into one class loader only. A second loader that loads the same library file gets `UnsatisfiedLinkError` (`already loaded in another classloader`). Two plugins, or a plugin and DIAL Core, that load one library from the same path collide; a library that extracts its native code to a file of its own per loader does not.
* Netty's native code (transports, `netty-tcnative`) is shared: a plugin gets DIAL Core's, or none. DIAL Core leaves out the epoll transport, so `Epoll.isAvailable()` is `false` and Netty-based libraries fall back to NIO.
* A native library stays loaded until DIAL Core stops: plugin loaders are never closed.

#### Lifetime

* DIAL Core loads plugin code once, at start, and never closes a plugin's loader. New plugin code needs a restart. Do not replace the jars of a running DIAL Core: its loaders keep them open and read classes from them on first use.
* A plugin's own copies of libraries stay in memory for the JVM's life, in every plugin that bundles them.
* A missing class fails on the first request that needs it (`NoClassDefFoundError`), not at start. Test the built jar as DIAL Core loads it: in a class loader of its own that sees only the JDK and the shared packages.

### Settings schema

Plugin code may declare a JSON Schema (draft-07) for its settings, the same draft as the schemas of application types and catalog properties. DIAL Core reads it once, at start, and checks the `settings` of every entry against it on every write and reload, before the plugin code's own check, which it skips when the schema rejects the settings. The outcomes are those of settings the plugin code rejects (see [How an entry is checked](#how-an-entry-is-checked)). Each violation is one warning: its `field` is `settings` plus where the violation is, `settings.greeting` or `settings.items[0].name`; a required property that is missing or a property the schema does not allow names that property, while a violation of the whole object, such as `dependencies`, is on the object itself. A schema check that fails, such as a schema that refers to itself without reading the settings, gives one warning on `settings`. The admin console reads the schema from [`GET /v1/admin/plugin-providers`](#plugin-providers).

A settings schema must be self-contained. DIAL Core does not start when one names another draft in `$schema` (it may be absent, or `http://` or `https://json-schema.org/draft-07/schema`, with or without `#`), when a `$ref` anywhere in it points outside the schema, other than to the draft-07 meta-schema, or when the schema is not valid draft-07. A `$ref` or `$schema` inside a `default`, `const`, `enum` or `examples` value is data and is not checked. DIAL Core loads nothing a schema refers to: put shared definitions under `definitions` and refer to them with `#/definitions/<name>`.

### Including and excluding plugins

The static settings `plugins.include` (default `["*"]`) and `plugins.exclude` (default `[]`) pick the plugin directories DIAL Core loads: one is loaded when its path matches a pattern of `include` and no pattern of `exclude`. A pattern is `*` or `<group>/<plugin>`, where either part may be `*`: `builtin/*` names a group, `*/echo` a plugin in any group. Any other pattern stops the start, and so does an empty `include`; to load no plugin directory, set `exclude` to `*`. A pattern that matches no directory is fine, so one setting can serve environments with different mounts.

Each setting is a JSON array or one string of comma-separated patterns, the form an environment variable takes:

```
aidial.plugins.exclude=builtin/echo,custom/old
```

DIAL Core does not open a plugin directory it does not load, so excluding a broken plugin gets DIAL Core started while the plugin is fixed. To replace a built-in plugin with another build of it, mount the build under `custom` and exclude the built-in one, for example `aidial.plugins.exclude=builtin/echo` with the new build in `custom/echo`; loading both stops the start, as both declare the same id.

### Building a plugin

The plugin API and its BOM are published to the GitHub Packages Maven registry of this repository, with DIAL Core's version, as `com.epam.aidial:aidial-core-plugin-api` and `com.epam.aidial:aidial-core-plugin-bom`. Compiling against the plugin API gives Vert.x core and Jackson, the types its interfaces use. A plugin that uses another shared library, such as SLF4J or the OpenTelemetry API, declares it `compileOnly` with no version: the BOM sets it. The BOM pins the plugin API and every artifact that holds shared classes to the exact versions DIAL Core runs with, Netty included, so a plugin compiles and tests against what it gets at run time; it also imports the Jackson BOM, so the Jackson modules a plugin bundles match DIAL Core's databind. Name the DIAL Core version once, on the BOM.

Gradle:

```groovy
repositories {
    maven {
        url = uri("https://maven.pkg.github.com/epam/ai-dial-core")
        credentials {
            username = System.getenv("GPR_USERNAME")
            password = System.getenv("GPR_PASSWORD") // a token with the read:packages scope
        }
    }
}

def coreBom = "com.epam.aidial:aidial-core-plugin-bom:<DIAL Core version>"

dependencies {
    implementation platform(coreBom)
    compileOnly "com.epam.aidial:aidial-core-plugin-api"
    testImplementation "com.epam.aidial:aidial-core-plugin-api"
}
```

The BOM marks the shared artifacts `provided`. Gradle has no such scope, so leave them out of what the plugin bundles, for example from `runtimeClasspath` or from a Shadow jar:

```groovy
def providedByCore = providers.provider {
    def pom = configurations.detachedConfiguration(dependencies.create("${coreBom}@pom")).singleFile
    new groovy.xml.XmlSlurper().parse(pom).dependencyManagement.dependencies.dependency
            .findAll { it.scope.text() == 'provided' }
            .collect { "${it.groupId.text()}:${it.artifactId.text()}".toString() } as Set
}

// In a ShadowJar task; filter runtimeClasspath the same way when copying jars into the plugin directory
dependencies { exclude { "${it.moduleGroup}:${it.moduleName}".toString() in providedByCore.get() } }
```

Maven applies the BOM's `provided` scope to transitive dependencies too, so importing it is enough:

```xml
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>com.epam.aidial</groupId>
      <artifactId>aidial-core-plugin-bom</artifactId>
      <version><!-- DIAL Core version --></version>
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>

<dependencies>
  <dependency>
    <groupId>com.epam.aidial</groupId>
    <artifactId>aidial-core-plugin-api</artifactId>
    <scope>provided</scope>
  </dependency>
</dependencies>
```

A provider declares its id by overriding `id()`. A jar built against an earlier version overrides `type()` instead, which is now deprecated: `id()` falls back to it, so such a jar loads unchanged.

A provider may also describe itself, for the admin console. DIAL Core reads all of it once, at start, and lists it at [`GET /v1/admin/plugin-providers`](#plugin-providers):

* `description()`: what the plugin does, in a sentence. None by default.
* `targets()`: the places a plugin URL may name its entries, from `PluginTarget`: `MODEL`, `APPLICATION`, `ROUTER`, `TRANSLATOR` and `INTERCEPTOR`, all five by default. A hint for the admin console, which offers the plugin's entries there: DIAL Core does not check a plugin URL against it, so a model, an application, a router, a translator or an interceptor may name the entries of any plugin code. An empty set stops the start.
* `settingsSchema()`: the [settings schema](#settings-schema). None by default; `validate()` accepts everything by default, so a plugin whose rules the schema says needs no check of its own.
* The version is the `Implementation-Version` in the manifest of the jar that registers the provider. Gradle writes it with `jar { manifest { attributes("Implementation-Version": project.version) } }`.

## Configuration API

Plugins live in the `platform` bucket and need the admin role, like the other config entities:

* `GET`, `PUT` and `DELETE /v1/plugins/platform/{name}`, and `GET /v1/metadata/plugins/platform/` to list them.
* Manifest kind `Plugin` with name `plugins/platform/<name>` in `POST /v1/admin/validate` and `POST /v1/admin/apply`. A batch applies plugins after settings and schemas and before every other kind.
* `GET /v1/admin/config/file/plugins[/{name}]` shows the entries of the config files, and `POST /v1/admin/config/file/migrate` with type `plugins` copies them to the bucket.

An entry in the bucket replaces, as a whole, the file entry with the same name.

### Plugin providers

`GET /v1/admin/plugin-providers` (admin role, `x-preview`; `403` for any other caller) lists the plugin code DIAL Core loaded at start, ordered by `id`, whatever the config holds. Each item has the `id` that entries name in `pluginId` and the `targets`, and when the plugin code has them its plugin directory (`directory`), the jar's `version`, a `description` and the `settingsSchema`. Plugin code on DIAL Core's own classpath has no `directory` and no `version`; a plugin directory that `plugins.exclude` names is not listed.

```json
[
    {
        "id": "example",
        "targets": ["model", "application"],
        "directory": "custom/example",
        "version": "1.2.0",
        "description": "Answers with a greeting",
        "settingsSchema": {
            "type": "object",
            "required": ["greeting"],
            "properties": {"greeting": {"type": "string"}}
        }
    }
]
```

The list is of the pod that answered: during a rollout, pods of two versions may answer differently.
