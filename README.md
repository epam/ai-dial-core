<h1 align="center">
         DIAL Core
    </h1>
    <p align="center">
        <p align="center">
        <a href="https://dialx.ai/">
          <img src="https://dialx.ai/logo/dialx_logo.svg" alt="About DIALX">
        </a>
    </p>
<h4 align="center">
    <a href="https://discord.gg/ukzj9U9tEe">
        <img src="https://img.shields.io/static/v1?label=DIALX%20Community%20on&message=Discord&color=blue&logo=Discord&style=flat-square" alt="Discord">
    </a>
</h4>

- [Overview](#Overview)
- [OpenAPI Specification](#openapi-specification)
- [Build](#build-)
- [Run](#run-)
- [Helm Deployment](#helm-deployment)
- [Configuration](#configuration-)
    - [Static settings](#static-settings)
    - [Storage requirements](#storage-requirements)
    - [Dynamic settings](#dynamic-settings)
- [Claude Code commands](#claude-code-commands)
- [License](#license)


## Overview

> [!NOTE]
> HTTP Proxy provides unified API to different chat completion and embedding models and applications.
> Written in Java 25 and built on top of [Eclipse Vert.x](https://vertx.io/).

![ai-dial-core](./dial-core.png)

**[Read more about the DIAL Core](https://docs.dialx.ai/platform/core/about-core)**

---

## OpenAPI Specification

DIAL Core exposes an OpenAPI specification describing all available REST endpoints, request and response models, and common error responses.

The specification is generated automatically from the source code using the `openapi-generator` module. Do not edit the generated OpenAPI files manually, as any changes will be overwritten during the next generation.

The latest OpenAPI 3.0 specification is available in docs/open_api_core.yaml:
https://github.com/epam/ai-dial-core/blob/development/docs/open_api_core.yaml

### Preview endpoints

Endpoints that are still under development are marked with the vendor extension:

```yaml
x-preview: true
```

These endpoints are considered experimental and may change or be removed in future releases without backward compatibility guarantees.


## Build 🏗

DIAL Core has a dependency on GitHub packages of [JClouds](https://github.com/epam/jclouds).
Github doesn't provide anonymous [access to packages](https://github.com/orgs/community/discussions/26634#discussioncomment-8527086).

That requires to pass credentials GitHub for access to published JClouds packages. See the code snippet below:

```groovy
repositories {
        maven {
            url = uri("https://maven.pkg.github.com/epam/jclouds")
            credentials {
                username = project.findProperty("gpr.user") ?: System.getenv("GPR_USERNAME")
                password = project.findProperty("gpr.key") ?: System.getenv("GPR_PASSWORD")
            }
        }
        mavenCentral()
    }
```

> [!IMPORTANT]
> You should set env variables `GPR_USERNAME` and `GPR_PASSWORD` to valid values, where `GPR_USERNAME` - GitHub username and `GPR_PASSWORD` - GitHub personal access token.

> [!IMPORTANT]
> The access token requires the permission `read:packages`.
> 
> See more details [here](https://docs.github.com/en/authentication/keeping-your-account-and-data-secure/managing-your-personal-access-tokens) to generate personal access token in GitHub.

Build the project with Gradle and Java 25:

```
./gradlew build
```

---

## Run ▶️

Run the project with Gradle:

```
./gradlew :server:run
```

Or run [com.epam.aidial.core.server.AiDial](server/src/main/java/com/epam/aidial/core/server/AiDial.java) class from your favorite IDE.

---

## Helm Deployment

You have the option to deploy the DIAL Core on the Kubernetes cluster by utilizing an _umbrella_ [dial](https://github.com/epam/ai-dial-helm/blob/main/charts/dial/README.md) Helm chart, which also deploys other DIAL components. Alternatively, you can use [dial-core](https://github.com/epam/ai-dial-helm/blob/main/charts/dial-core/README.md) Helm chart to deploy just Core. 

> [!NOTE]
> Refer to [Examples](https://github.com/epam/ai-dial-helm/blob/main/charts/dial/examples/README.md) for guidelines.

In any case, in your Helm values file, it is necessary to provide application's configurations described in the [Configuration](#configuration) section.

---

## Configuration ⚙️

* [Static settings](#static-settings)
* [Dynamic settings](#dynamic-settings)

### Static settings

> [!NOTE]
> Static settings are used on startup and cannot be changed while application is running. Refer to [example](sample/aidial.settings.json) to view the example configuration file. 

Priority order:

1. Environment variables with extra "aidial." prefix. E.g. "aidial.server.port", "aidial.config.files".
2. File specified in "AIDIAL_SETTINGS" environment variable.
3. Default resource file: src/main/resources/aidial.settings.json.

| Setting                                  |      Default       | Required | Description                                                                                                                                                                                                                                                                                                     |
|------------------------------------------|:------------------:|:--------:|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| config.*                                 |         -          |    No    | Dynamic-config loading and validation settings. See the **Config Loading Configurations** block below.                                                                                                                                                                                                     |
| plugins.dir                              |      plugins       |    No    | Preview. Directory Core loads plugin code from at start, relative to the working directory: each plugin in a plugin directory `<group>/<plugin>` of its own, with its own class loader. A jar directly in this directory or in a group directory stops the start. A missing directory loads none. Refer to [Plugins](/docs/dynamic-settings/plugins.md#plugin-code). |
| plugins.include                          |       ["*"]        |    No    | Preview. Patterns of the plugin directories Core loads: `*` or `<group>/<plugin>`, where either part may be `*`. A JSON array or one comma-separated string. Env: `aidial.plugins.include`. Refer to [Plugins](/docs/dynamic-settings/plugins.md#including-and-excluding-plugins). |
| plugins.exclude                          |         []         |    No    | Preview. Patterns of the plugin directories Core does not load or open, even when `plugins.include` names them; same form as `plugins.include`. Env: `aidial.plugins.exclude`, e.g. `builtin/echo,custom/old`. Refer to [Plugins](/docs/dynamic-settings/plugins.md#including-and-excluding-plugins). |
| vertx.*                                  |         -          |    No    | Vertx settings. Refer to [vertx.io](https://vertx.io/docs/apidocs/io/vertx/core/VertxOptions.html) to learn more.                                                                                                                                                                                               |
| server.*                                 |         -          |    No    | Vertx HTTP server settings for incoming requests. Refer to [HTTP server options](https://vertx.io/docs/apidocs/io/vertx/core/http/HttpServerOptions.html) to learn more.                                                                                                                                        |
| server.instances                         |         1          |    No    | Number of HTTP servers Core starts on `server.port`. Vert.x hands each new client connection to the next one, so connections spread over that many event loops; the event-loop count (`vertx.eventLoopPoolSize`) is the useful maximum. A value above 1 lets a pod serve more requests per second; where analytics rows carry request and response bodies (API keys without `secured`), the analytics writer can then fall behind and fill the heap, so set `analytics.maxPendingBodyHeapPercent` there, or keep 1. With a value above 1, `server.port` must not be 0 (use a fixed port, or -1 for one shared random port). Env: `aidial.server.instances`. |
| client.*                                 |         -          |    No    | Vertx HTTP client settings for outbound requests. Refer to [HTTP client options](https://vertx.io/docs/apidocs/io/vertx/core/http/HttpClientOptions.html) to learn more.                                                                                                                                        |
| client.proxyOptions.*                    |   _(disabled)_      |    No    | Outbound HTTP proxy (`host`, `port`, `username`, `password`, `type` — `HTTP`, `SOCKS4` or `SOCKS5`) for Core's own outbound calls to external services — the shared `client` (upstreams, MCP/OAuth discovery, application schema fetch) and, per identity provider, JWKS fetching (`identityProviders.*.jwksUrl`). Refer to [ProxyOptions](https://vertx.io/docs/apidocs/io/vertx/core/net/ProxyOptions.html) to learn more.                                                                                                                                        |
| client.nonProxyHosts                     |     _(empty)_       |    No    | JSON array of host patterns (`*` wildcard supported) excluded from `client.proxyOptions`; matching requests connect directly instead of through the proxy.                                                                                                                                                     |
| webSocketClient.*                        |         -          |    No    | Vertx web socket client settings for outbound requests. Refer to [WebSocket client options](https://vertx.io/docs/apidocs/io/vertx/core/http/WebSocketClientOptions.html) to learn more.                                                                                                                        |
| invitations.ttlInSeconds                 |       259200       |    No    | Default invitation time to live, in seconds (must be a positive integer), rounded up to whole hours. Used when a user's role does not define `share.<RESOURCE_TYPE>.invitation_ttl` (see `roles.*.share.*`) for a shared resource type.                                                                        |
| orgUnits.enabled                         |       false        |    No    | Preview. Turns on org units: shared-space folders recorded as units, managed through `/v1/org-units/public`. Off, those routes answer 404. See [org units](docs/org-units.md). |
| perRequestApiKey.ttl                     |        1800        |    No    | The TTL in seconds of per request API key                                                                                                                                                                                                                                                                       |
| deploymentStats.ttlMs                    |      3600000       |    No    | The TTL in milliseconds (must be positive) of the per-trace usage record kept in Redis, refreshed on each write. A trace whose root is a background Responses job keeps it for at least `backgroundJob.jobTtlMs` + `backgroundJob.scanIntervalMs`                                                               |
| asyncTaskExecutor.useVirtualThreads      |        true        |    No    | The flag determines if virtual threads are used to run blocking tasks or platform threads.                                                                                                                                                                                                                      |
| apiKeyValidation.proxyCount              |         0          | No | The count of trusted proxies between the client and DIAL Core server. See [selecting an IP address in HTTP header X-Forwarded-For](https://developer.mozilla.org/en-US/docs/Web/HTTP/Reference/Headers/X-Forwarded-For#selecting_an_ip_address) for more details. The default value means there are no proxies. |
| printAuthorizationHeader                 |       false       | No | If `true`, logs the raw `Authorization` header value at `DEBUG` level for each request. Intended for debugging JWT/identity provider setup only. **Note**: the header may contain sensitive tokens; do not enable in production. |
| mcpHttpClient.connectTimeout             |        10000        |    No    | Connect timeout in milliseconds for the shared `java.net.http.HttpClient` used when the server calls out to MCP servers (toolset tool listing/execution, API key sign-in validation).                                                                                                                          |
| analytics.collectClaims                  |       false        |    No    | If `true`, adds a `claims` object (`user_id`, `roles`, `user_display_name`) to each analytics log entry. **Note**: these claims may contain personal data (e.g. user id or display name); enable only where logging such data is acceptable.                                              |
| analytics.claimsAllowlist                |     _(empty)_      |    No    | JSON array of claims to add to the `claims` object of each analytics log entry, taken verbatim from the identity provider's token or user info response. Each entry is a dot-separated path (e.g. `email`, `resource_access.roles`) and is emitted under that exact path as its key; missing claims are omitted. `["*"]` collects every top-level claim. See [Collecting claims](#collecting-claims) below. **Note**: claim values are written unhashed, so this puts plain-text personal data in logs.        |
| analytics.collectHeaders                 |       false        |    No    | If `true`, adds a `headers` object with the request headers to each analytics log entry, filtered by `analytics.headersAllowlist` / `analytics.headersBlacklist`. **Note**: enabling this may write sensitive data to logs; curate the lists for your setup.                                                                  |
| analytics.headersBlacklist               | ["authorization", "api-key", "cookie", "proxy-authorization"] | No | JSON array of case-insensitive regex patterns (full-match); request headers whose name matches any pattern are excluded when `analytics.collectHeaders` is enabled. Literal names (e.g. `authorization`) match themselves; use patterns like `x-stainless-.*` to drop a whole family of headers.                                                                                                                                                                           |
| analytics.headersAllowlist               |     _(disabled)_     | No | Optional JSON array of case-insensitive regex patterns (full-match). When present, only request headers whose name matches at least one pattern are collected (`analytics.headersBlacklist` still wins over the allowlist). Omit the key to disable the allowlist and collect all non-blocked headers. Example — keep just OTel and useful client headers: `["traceparent", "tracestate", "user-agent", "x-forwarded-.*"]`.                                                                                                                                                                           |
| analytics.maxPendingBodyHeapPercent      |         10         |    No    | Limit on the request and response bodies held by analytics log rows that wait to be written, as a percent of the JVM's maximum heap. It is a number, for example `10` or `2.5`. The default is `10`; 0 or below, such as `-1`, means no limit. With a positive value, while the waiting rows hold that share of the heap or more, Core writes new rows without `request.body`, `response.body` and `assembled_response`, and every other field is still written, until the writer catches up. Lower it where bodies are logged under high load, or where `server.instances` is above 1. Env var: `aidial.analytics.maxPendingBodyHeapPercent`. The gauge `dial_analytics_log_pending_body_bytes` shows the bytes held now, and the counter `dial_analytics_log_bodies_skipped_total` counts the rows written without bodies because of this limit (not those of `secured` keys), see [Tracing](/docs/tracing.md#wait-metrics). |
| analytics.collectFailedRequests          |        true        |    No    | If `true` (the default), Core also writes an analytics log row for every error answer it gives itself on the LLM surfaces (chat completions, embeddings, Responses, Messages), on a deployment's feature calls (tokenize, truncate and rate; `configuration` is a GET, and a request that is not a POST writes no row), on the MCP proxy and on routes: a request that used up its upstreams, a connection that could not be made, an origin that sent no response headers, a rate limit, `403`, `404`, `415` and `400`, and the same answers Core logs at WARN as `Responding with error`. It also writes a row when an origin breaks a stream after its headers on the LLM surfaces, and when a client leaves an application mid-stream (the status Core had set, `200` for a normal stream, and no tokens except the usage a Messages stream had already relayed, which is neither priced nor charged). For an answer Core gave itself, `response.status` is the status the client got, and the row has no tokens and is written without `request.body` and `response.body`, as for a `secured` key, unless the status is `400`, `422` or `500`, which the body may have caused, and spending limits did not refuse the call; no row has a new field. An origin's error answer that Core relays keeps its one row. It adds one row per such request, so a consumer that sums requests from the rows counts it too. `401`, `413`, the call to an interceptor, a router that fails before it decides or whose chosen candidate does not resolve, and a stream that breaks on a feature call, an MCP request or a route still write no row. Set it to `false` to write no error rows; `analytics.maxPendingBodyHeapPercent: 0` also restores the old unbounded bodies. Env var: `aidial.analytics.collectFailedRequests`. |
| tracing.genAiSpanAttributes              |       true        |    No    | If `true`, adds [OTel GenAI semantic-convention](https://opentelemetry.io/docs/specs/semconv/gen-ai/) `gen_ai.*` and `dial.*` attributes to the request span and to OTel log records. Prompts, completions and tool payloads are never published. Refer to [Tracing](/docs/tracing.md) to learn more. |
| tracing.responseTraceHeaders             |       true        |    No    | If `true`, every response carries the W3C `traceparent` of Core's own root span, plus `X-DIAL-TRACE-ID` and `X-DIAL-SPAN-ID`, all exposed via CORS. Omitted when no OpenTelemetry SDK is attached and the span context is invalid.                                                                   |
| tracing.conversationIdHeaders            | ["x-claude-code-session-id", "thread-id", "x-session-id", "x-dial-client-channel-id", "X-CONVERSATION-ID"] | No | JSON array of request headers, in priority order, that may carry a conversation or session id; the first usable one present is published as `gen_ai.conversation.id` when `tracing.genAiSpanAttributes` is enabled, and is always written to each analytics log entry as `session.id` (omitted when no header matches). Matching is case-insensitive, and a value over 256 characters is skipped in favour of the next header. The known credential header names are rejected with a warning. The defaults cover Claude Code, OpenAI Codex CLI, OpenCode and DIAL Chat; an operator-supplied array replaces them outright. |
| proxy.additionalHopByHopHeaders          |     _(empty)_       |    No    | JSON array of extra header names to strip from requests/responses forwarded through the proxy, on top of the built-in hop-by-hop headers (`Connection`, `Keep-Alive`, `Host`, etc.). Names are matched case-insensitively; blank entries are ignored.                                                          |

#### Collecting claims

`analytics.collectClaims` and `analytics.claimsAllowlist` are independent: either one alone is enough to emit the
`claims` object, and each contributes only its own members. While `collectClaims` is on, an allowlist entry named
`user_id`, `roles` or `user_display_name` is skipped whenever that member was already written from the fixed set.

Because each allowlist entry is emitted under the exact path it was configured with, one list can cover several
providers that name the same thing differently — e.g. `["email", "upn", "preferred_username"]`. Paths that are not
dot-separated claim names (`"."`, `"a..b"`) are rejected at startup with a warning. A claim value larger than 4 KB is
emitted as a truncated string ending in `>>`, the same marker used for oversized headers and bodies.

Prefer the hashed user id where you can: when `identityProviders.*.loggingKey` points at the email claim and
`identityProviders.*.obfuscateUserEmail` is left enabled, `user.id` already identifies the same user as a salted hash,
without putting the raw address in the log.


<details> 
<summary><b>Config Loading Configurations</b></summary>

How the [dynamic settings](#dynamic-settings) file is read, merged and validated, and what happens to an
entity that does not survive validation.

| Setting                                  |      Default       | Required | Description                                                                                                                                                                                                                                                                                                                       |
|------------------------------------------|:------------------:|:--------:|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| config.files                             |         []         |    No    | List of paths to dynamic settings. Refer to [example](sample/aidial.config.json) of the file with [dynamic settings](#dynamic-settings).                                                                                                                                                                                          |
| config.reload                            |       60000        |    No    | Config reload interval in milliseconds.                                                                                                                                                                                                                                                                                           |
| config.jsonMergeStrategy.overwriteArrays |       false        |    No    | Specifies a merging strategy for JSON arrays. If it's set to `true`, arrays will be overwritten. Otherwise, they will be concatenated.                                                                                                                                                                                             |
| config.onInvalidEntity                   |       abort        |    No    | What an entity that fails validation does to the merged config: see **Invalid entities** below.                                |
| config.write.softValidation              |       false        |    No    | If `true`, a Configuration API write whose entity has only cross-reference warnings (e.g. a model naming an interceptor that does not exist yet) is accepted instead of rejected with `422`. Under `skip` it is recorded as invalid at once; under `abort`, and under `skipOnStartup` after startup, it is accepted as valid and fails at request time. Invalid `overridePaths` stay fatal in every mode.                            |

**Invalid entities**

A model, application, interceptor, translator, route, toolset, router, alias, plugin, package, policy or policy assignment that violates
a runtime invariant — an interface that resolves to no provider url, a duplicate deployment id — is an *invalid
entity*. A dropped budget policy leaves its cost object without a budget, and a dropped package drops every policy that names it. `config.onInvalidEntity` decides what that costs:

| Mode            | Startup (initial merge)                  | Every rebuild and Configuration API write after it                                            |
|-----------------|------------------------------------------|-----------------------------------------------------------------------------------------------|
| `abort`         | Core refuses to start                    | Rebuild aborts and the merged config stays at its previous state; the offending write fails   |
| `skip`          | Entity dropped and recorded; core starts | Rebuild: entity dropped and recorded. Write: rejected with `422` (see `softValidation`)        |
| `skipOnStartup` | Entity dropped and recorded; core starts | Same as `abort`                                                                                |

A dropped entity is not lost: it is kept in the invalid-entity store, reported by
`GET /v1/admin/health/config` as `skipped[]` with a reason, returned with `"status": "invalid"` and its
validation warnings by the admin `GET` for that entity, and counted by the `dial_config_skipped_entities`
gauge and `dial_config_skip_events_total` counter. Fixing the entity clears it on the next rebuild.

`skipOnStartup` trades a failed start for a stalled reload: while the offending entity is still there,
every later full rebuild aborts and logs a warning each `config.reload`, so the pod keeps serving the config it
booted with and misses what only a full rebuild applies: file edits, direct storage writes, `POST /v1/ops/config/reload`
(answered `500`) and a system import, until the entity is fixed or removed. Single-entity Configuration API writes,
on this pod or another, usually still apply in place; one whose in-place apply fails (for example a policy assignment
that reaches a pod before its policy) falls back to a full rebuild, which aborts, so it waits for the fix or a restart.
The invalid entity is listed by the health endpoint the whole time.

An entity whose blob body fails to parse, bind or decrypt is always skipped per-entity, in every mode; so is a stored
alias that fails its field checks (for example a missing target). Entities defined in the `config.files` file itself
are validated when that file is loaded: a violation there fails the load, and at startup that fails the pod regardless
of `config.onInvalidEntity`. The checks only the merged rebuild runs (references across entities, a deployment id that
a blob entity also uses) follow the mode for file entities too.

</details>

<details> 
<summary><b>Identity Providers Configurations</b></summary>

| Setting                                       | Default | Required | Description                                                                                                                                                                                                                                                                                                                                                                             |
|-----------------------------------------------|:-------:|:--------:|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| identityProviders                             |    -    |   Yes    | Map of identity providers. **Note**: At least one identity provider must be provided. Refer to [examples](sample/aidial.settings.json) to view available providers. Refer to [IDP Configuration](https://github.com/epam/ai-dial/blob/main/docs/tutorials/2.devops/2.auth-and-access-control/2.configure-idps/0.overview.md) to view guidelines for configuring supported providers.    |
| identityProviders                             |    -    |   Yes    | Map of identity providers. **Note**: At least one identity provider must be provided. Refer to [examples](sample/aidial.settings.json) to view available providers. Refer to [IDP Configuration](https://github.com/epam/ai-dial/blob/main/docs/tutorials/2.devops/2.auth-and-access-control/3.configure-idps/0.overview.md) to view guidelines for configuring supported providers.    |
| identityProviders.*.jwksUrl                   |    -    | Optional | Url to jwks provider. **Required** if `disabledVerifyJwt` is set to `false`. **Note**: Either `jwksUrl` or `userInfoEndpoint` must be provided.                                                                                                                                                                                                                                         |
| identityProviders.*.userInfoEndpoint          |    -    | Optional | Url to user info endpoint. **Note**: Either `jwksUrl` or `userInfoEndpoint` must be provided or `disableJwtVerification` is unset. Refer to [Google example](sample/aidial.settings.json).                                                                                                                                                                                              |
| identityProviders.*.rolePath                  |    -    |   Yes    | Path(s) to the claim user roles in JWT token or user info response, e.g. `resource_access.chatbot-ui.roles` or just `roles`. Can be single String or Array of Strings. Refer to [IDP Configuration](https://github.com/epam/ai-dial/blob/main/docs/tutorials/2.devops/2.auth-and-access-control/2.configure-idps/0.overview.md) to view guidelines for configuring supported providers. |
| identityProviders.*.costObjectPath            |    -    |    No    | Path(s) to the claim in JWT token or user info response, e.g. `azp`, `aud` or `some.path.client` from which the cost object can be taken. Can be single String. The resolved value is the JWT user's cost object: the analytics `project.id` and `cost_object.id`, the budget cost object, the caller's project an origin plugin receives, and `project` and `costObject` in `GET /v1/user/info`. Refer to [IDP Configuration](https://github.com/epam/ai-dial/blob/main/docs/tutorials/2.devops/2.auth-and-access-control/2.configure-idps/0.overview.md) to view guidelines for configuring supported providers. |
| identityProviders.*.projectPath               |    -    |    No    | Deprecated name of `costObjectPath`, read when `costObjectPath` is not set. Core logs a warning at start when it is set, and ignores it when `costObjectPath` is set too. |
| identityProviders.*.rolesDelimiter            |    -    |    No    | Delimiter to split roles into array in case when list of roles presented as single String. e.g. `"rolesDelimiter": " "`                                                                                                                                                                                                                                                                 |
| identityProviders.*.loggingKey                |    -    |    No    | User information to search in claims of JWT token. `email` or `sub` should be sufficient in most cases. **Note**: `email` might be unavailable for some IDPs. Please check your IDP documentation in this case.                                                                                                                                                                         |
| identityProviders.*.loggingSalt               |    -    |    No    | Salt to hash user information for logging.                                                                                                                                                                                                                                                                                                                                              |
| identityProviders.*.positiveCacheExpirationMs | 600000  |    No    | How long to retain JWKS response in the cache in case of successfull response.                                                                                                                                                                                                                                                                                                          |
| identityProviders.*.negativeCacheExpirationMs |  10000  |    No    | How long to retain JWKS response in the cache in case of failed response.                                                                                                                                                                                                                                                                                                               |
| identityProviders.*.issuerPattern             |    -    |    No    | Regexp to match the claim "iss" to identity provider.                                                                                                                                                                                                                                                                                                                                   |
| identityProviders.*.disableJwtVerification    |  false  |    No    | The flag disables JWT verification. *Note*. `userInfoEndpoint` must be unset if the flag is set to `true`.                                                                                                                                                                                                                                                                              |
| identityProviders.*.audience                  |    -    |    No    | If the setting is set it will be validated against the claim `aud` in JWT                                                                                                                                                                                                                                                                                                               |
| identityProviders.*.userDisplayName           |    -    |    No    | Path to the claim in JWT token or user info response where user display name can be taken. The resolved value is returned as `userDisplayName` by `GET /v1/user/info`.                                                                                                                                                                                                                                                                                              |
| identityProviders.*.userIdPath           |   sub   |    No    | Path to the claim in JWT token or user info response where user ID can be taken. Can differ based on each IDP. E.g. Microsoft Entra ID uses `oid`.                                                                                                                                                                                                                                                                                                        |
| identityProviders.*.userEmailPath        |  email  |    No    | Path to the claim in JWT token or user info response where the user's email address can be taken, e.g. `upn` for Microsoft Entra ID when the tenant has no guest users, whose `upn` is not their address; otherwise add the `email` optional claim and keep the default. A rule or an org-unit role assignment on the `email` source matches this value. |
| identityProviders.*.offlineClient             |    -    |    No    | OAuth client core uses to obtain a user's platform-wide offline credentials for `DIAL_NATIVE` external services (`/v1/user/offline-credentials`). Object with `clientId` (required), `tokenEndpoint` (required), `authorizationEndpoint` (required), `clientSecret`, `redirectUri` and `scopes` (default `["openid", "offline_access"]`). **Note**: `issuerPattern` must also match the issuer of **ID tokens** minted by this client — on Microsoft Entra ID, v1 access tokens (`sts.windows.net/...`) and v2 ID tokens (`login.microsoftonline.com/.../v2.0`) carry different issuers, and a pattern covering only one of them breaks the later credential refresh. |

</details>

<details> 
<summary><b>Toolsets Security Configurations</b></summary>

| Setting                                           |      Default      | Required | Description                                                                                                                                                                                                                                                                                                                                                                                                              |
|---------------------------------------------------|:-----------------:|:--------:|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| toolsets.security.allowedRedirectUris             |        []         | Conditional | List of redirect URIs clients can provide during OAuth sign-in. A URI is accepted only if listed here or equal to the toolset's own `redirect_uri`; for dynamic client registration of a toolset or an application's external service all URIs from this list are registered with the authorization server (an external service may register only these, so the list must be set for it). **Required when more than one client can start a sign-in** (e.g. Chat and Admin panel), since a toolset can pin only one `redirect_uri` of its own.                                                                                                                                                                    |
| toolsets.security.authorizationServers            |         -         |    No    | Path(s) to the authorization server URLs trusted to issue access tokens for MCP clients.                                                                                                                                                                                                                                                                                                                                 |
| toolsets.security.resourceSchema                  |       https       |    No    | Schema of the resource server. This URL schema is used to construct the resource identifier for token validation, as defined in RFC 9728. If not specified, the default value will be applied.                                                                                                                                                                                                                           |
| toolsets.security.resourceHost                    |         -         |    No    | The public, fully-qualified hostname of this resource server (e.g., api.example.com). This is used to construct the resource identifier for token validation per RFC 9728. If not set, the host is derived from the incoming request.                                                                                                                                                                                    |
| toolsets.security.scopesSupported                 |         -         |    No    | List of scope values, as defined in OAuth 2.0 [RFC6749], that are used in authorization requests to request access to this protected resource.                                                                                                                                                                                                                                                                           |
| toolsets.security.kms.provider                    |    unencrypted    |    No    | Specifies KMS provider. Supported providers: aws, azure, gcp, unencrypted                                                                                                                                                                                                                                                                                                                                                |
| toolsets.security.kms.keyId                       |         -         |    No    | Identifies the KMS key to use in the encryption operation.                                                                                                                                                                                                                                                                                                                                                               |
| toolsets.security.kms.region                      |         -         |    No    | Geo region where the KMS is located. **Required** if `provider` is set to `aws`.                                                                                                                                                                                                                                                                                                                                         |
| toolsets.security.kms.encryptionAlgorithm         |         -         |    No    | Encryption algorithm. **Required** if `provider` is set to `azure`. **Note** Refer to [aws](https://docs.aws.amazon.com/kms/latest/APIReference/API_Encrypt.html#API_Encrypt_RequestSyntax), [azure](https://learn.microsoft.com/en-us/java/api/com.azure.security.keyvault.keys.cryptography.models.keywrapalgorithm) to get the list of supported algorithms for azure. Default value for `aws` is `SYMMETRIC_DEFAULT` |
| toolsets.security.kms.cache.enabled               |       true        |    No    | The flag determines if CEK cache is enabled.                                                                                                                                                                                                                                                                                                                                                                             |
| toolsets.security.kms.cache.maxSize               |       10000       |    No    | Maximum number of cached CEK.                                                                                                                                                                                                                                                                                                                                                                                            |
| toolsets.security.kms.cache.expiration            |      600000       |    No    | Expiration in milliseconds for cached CEK.                                                                                                                                                                                                                                                                                                                                                                               |
| toolsets.security.encryption.algorithm            |        AES        |    No    | The encryption algorithm to use for content encryption operations. Commonly `"AES"`, but may be changed to support other algorithms supported by the JCE provider.                                                                                                                                                                                                                                                       |
| toolsets.security.encryption.keySize              |        256        |    No    | Key size in bits for the encryption algorithm. For AES, valid values are 128, 192, or 256, depending on the algorithm and provider policy.                                                                                                                                                                                                                                                                               |
| toolsets.security.encryption.cipherTransformation | AES/GCM/NoPadding |    No    | The cipher transformation specifying the algorithm, mode, and padding (e.g., `"AES/GCM/NoPadding"`). Must be compatible with the selected algorithm.                                                                                                                                                                                                                                                                     |
| toolsets.security.encryption.ivLengthBytes        |        12         |    No    | Length of the initialization vector (IV) in bytes. For AES-GCM, 12 bytes (96 bits) is recommended by NIST.                                                                                                                                                                                                                                                                                                               |
| toolsets.security.encryption.gcmTagLengthBits     |        128        |    No    | Length of the authentication tag in bits when using GCM mode. NIST recommends 128 bits for maximum integrity protection.                                                                                                                                                                                                                                                                                                 |

</details>

<details> 
<summary><b>Storage Configurations</b></summary>

| Setting                     |  Default   | Required | Description                                                                                                                                                                                        |
|-----------------------------|:----------:|:--------:|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| storage.provider            | filesystem |   Yes    | Specifies blob storage provider. Supported providers: s3, aws-s3, azureblob, google-cloud-storage, filesystem. See examples in the sections below.                                                 |
| storage.endpoint            |     -      | Optional | Specifies endpoint url for s3 compatible storages. **Note**: The setting might be required. That depends on a concrete provider.                                                                   |
| storage.identity            |     -      | Optional | Blob storage access key. Can be optional for filesystem, aws-s3, google-cloud-storage providers. Refer to [sections in this document](#aws-s3-blob-store) dedicated to specific storage providers. |
| storage.credential          |     -      | Optional | Blob storage secret key. Can be optional for filesystem, aws-s3, google-cloud-storage providers.                                                                                                   |
| storage.bucket              |     -      |    No    | Blob storage bucket.                                                                                                                                                                               |
| storage.overrides.*         |     -      |    No    | Key-value pairs to override storage settings. `*` might be any specific blob storage setting to be overridden. Refer to [examples](#temporary-credentials-1) in the sections below.                |
| storage.createBucket        |   false    |    No    | Indicates whether bucket should be created on start-up.                                                                                                                                            |
| storage.prefix              |     -      |    No    | Base prefix for all stored resources. The purpose to use the same bucket for different environments, e.g. dev, prod, pre-prod. Must not contain path separators or any invalid chars.              |
| storage.maxUploadedFileSize | 536870912  |    No    | Maximum size in bytes of uploaded file. If a size of uploaded file exceeds the limit the server returns HTTP code 413                                                                              |

</details>

<details> 
<summary><b>Encryption Configurations</b></summary>

| Setting           | Default | Required | Description                                                                                                            |
|-------------------|:-------:|:--------:|------------------------------------------------------------------------------------------------------------------------|
| encryption.secret |    -    |    No    | Secret is used for AES encryption of a prefix to the bucket blob storage. The value should be random generated string. |
| encryption.key    |    -    |    No    | Key is used for AES encryption of a prefix to the bucket blob storage. The value should be random generated string.    |

</details>

<details> 
<summary><b>Resources Configurations</b></summary>

| Setting                                 | Default  | Required | Description                                                                                        |
|-----------------------------------------|:--------:|:--------:|----------------------------------------------------------------------------------------------------|
| resources.maxSize                       | 67108864 |    No    | Max allowed size in bytes for a resource.                                                          |
| resources.maxSizeToCache                | 1048576  |    No    | Max size in bytes for a resource to cache in Redis.                                                |
| resources.syncPeriod                    |  60000   |    No    | Period in milliseconds, how frequently check for resources to sync.                                |
| resources.syncDelay                     |  120000  |    No    | Delay in milliseconds for a resource to be written back in object storage after last modification. A rate-limit counter is written back this long after its first change since the last write-back. |
| resources.syncBatch                     |   4096   |    No    | How many resources to sync in one go.                                                              |
| resources.cacheExpiration               |  300000  |    No    | Expiration in milliseconds for synced resources in Redis.                                          |
| resources.compressionMinSize            |   256    |    No    | Compress a resource with gzip if its size in bytes more or equal to this value.                    |
| resources.resourceTypesExpiration       |      |    No    | Define expiration time per resource type in milliseconds                                           |
| resources.resourceTypesExpiration.FILE |      |  5 mins  | Define expiration time for files                                                                   |
| resources.resourceTypesExpiration.CONVERSATION |      |  5 mins  | Define expiration time for converations                                                            |
| resources.resourceTypesExpiration.PROMPT |      |  5 mins  | Define expiration time for prompts                                                                 |
| resources.resourceTypesExpiration.APPLICATION |      | 30 days  | Define expiration time for applications                                                            |
| resources.resourceTypesExpiration.TOOL_SET |      | 30 days  | Define expiration time for toolsets                                                                |
| resources.resourceTypesExpiration.RULES |      | 30 days  | Define expiration time for public rules                                                            |

</details>

<details> 
<summary><b>Complex Resource Limits Configurations</b></summary>

Per-resource limits for folder-as-resource complex resources (skills, projects), enforced on whole-resource
PUT, single-file PUT and the files written by copy/move. Exceeding a limit rejects the request and leaves nothing
observable written. A same-resource rename checks the final file set and commits one version.
These limits also bound listing reads, archive (ZIP download) size and how long a mutation holds the
resource lock (a single-file mutation copies the current version under the lock).
See [Universal File API](docs/universal-file-api.md) for v1 file routes and cross-group copy/move.

| Setting                            | Default  | Required | Description                                                      |
|-------------------------------------|:--------:|:--------:|--------------------------------------------------------------------|
| complexResource.maxFiles           |   100    |    No    | Max number of files a complex resource may contain.               |
| complexResource.maxTotalBytes      | 16777216 |    No    | Max aggregate size in bytes of all files in a complex resource.   |
| complexResource.maxFileSizeBytes   | 1048576  |    No    | Max size in bytes of a single file within a complex resource.     |
| complexResource.types.\<group\>    |    -     |    No    | Per-type override keyed by URL group (`skills`, `projects`) with any subset of `maxFiles`, `maxTotalBytes`, `maxFileSizeBytes`; unset fields fall back to the values above. The built-in `projects` override is 1000 files, 67108864 total bytes, 5242880 bytes per file; setting `types` replaces it. |

</details>

<details> 
<summary><b>Complex Resource Sweep Configurations</b></summary>

Periodic job that reclaims storage for folder-as-resource complex resources (e.g. skills): it finishes
reclaiming resources tombstoned by DELETE and GCs stale versions left behind by a failed/interrupted write.

| Setting                                | Default  | Required | Description                                                                                                                                          |
|-----------------------------------------|:--------:|:--------:|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| complexResourceSweep.period              |  10000   |    No    | Period in milliseconds between sweep ticks.                                                                                                          |
| complexResourceSweep.batch               |   1000   |    No    | Number of references listed (and potentially processed) per batch.                                                                                   |
| complexResourceSweep.activeBatches       |    5     |    No    | Max number of batches this instance may have mid-processing in parallel at any moment. Enforced locally per instance; not a cluster-wide total.      |
| complexResourceSweep.gracePeriod         | 3600000  |    No    | Minimum age in milliseconds a tombstoned resource or a superseded version must reach before the sweep physically deletes it, to protect any reader that started before the delete/supersession. |

</details>

<details> 
<summary><b>Budget Counter Sweep Configurations</b></summary>

Periodic job that deletes the spend counters of withdrawn budgets: a row is removed once both its windows have closed
and no assignment or self-applying policy exists for its budget.

| Setting                                | Default  | Required | Description                                                                                                                                          |
|-----------------------------------------|:--------:|:--------:|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| budgetCounterSweep.period                |  300000  |    No    | Period in milliseconds between sweeps of the spend counters of withdrawn budgets. A row is deleted once both its windows have closed and no assignment or self-applying policy exists for its budget. |
| budgetCounterSweep.batch                 |   500    |    No    | Number of counter rows handled per sweep tick.                                                                                                       |

</details>

<details> 
<summary><b>Background Job Configurations</b></summary>

Background responses are polled through this Core instance's own HTTP endpoint, so polling requests pass
through the interceptor chain.

| Setting                    | Default                               | Required | Description                                                                                                  |
|-----------------------------|:-------------------------------------:|:--------:|--------------------------------------------------------------------------------------------------------------|
| backgroundJob.localBaseUrl | http://localhost:{actual server port} |    No    | Base URL that background job polling and the [alias](/docs/dynamic-settings/aliases.md) requests not served in process (MCP, feature endpoints, Messages `count_tokens`, background Responses, stored-response operations) use to reach this Core instance's own HTTP endpoint. |
| backgroundJob.pollTimeoutMs | 300000                               |    No    | Timeout in milliseconds of a single polling request. A request exceeding it fails and counts as a poll failure. |
| backgroundJob.pollGiveUpStatusCodes | [401, 403, 404]               |    No    | HTTP status codes of a polling response that make the job give up immediately instead of retrying.         |
| backgroundJob.jobTtlMs     | 86400000                              |    No    | Lifetime in milliseconds of a background job and its per-request API key. The scheduler's next scan expires a job older than this. |
| backgroundJob.scanIntervalMs | 600000                              |    No    | Interval in milliseconds between the scheduler's scans of stored jobs. A scan schedules each job for polling or expires it. |

</details>

<details> 
<summary><b>Client Channel Configurations</b></summary>

Server-Sent Events channel used to relay JSON-RPC requests/responses between a toolset deployment and
its subscribed client (e.g. the toolset sign-in pop-up flow). A background watchdog periodically
verifies the underlying Redis pub/sub subscription is still alive and forces a resubscribe if Redis
silently dropped it (e.g. an idle connection killed by a NAT/load balancer), which otherwise would leave
the client subscribed with no events ever reaching it.

| Setting                       | Default | Required | Description                                                                                                                                                    |
|--------------------------------|:-------:|:--------:|--------------------------------------------------------------------------------------------------------------------------------------------------------------|
| clientChannel.watchdog.period | 10000   |    No    | Period in milliseconds between watchdog checks of the Redis pub/sub subscription used to relay JSON-RPC requests/responses for the client channel feature.   |

</details>

<details> 
<summary><b>Admin System Export Configurations</b></summary>

Settings of `POST /v1/admin/system-export`, which streams the `public` and `platform` buckets (or those listed in the optional `scope` query parameter) as a ZIP archive.
Refer to [Admin system export](docs/admin-system-export.md) to learn more.

| Setting                        | Default | Required | Description                                                                                                                                              |
|--------------------------------|:-------:|:--------:|----------------------------------------------------------------------------------------------------------------------------------------------------------|
| adminSystemExport.stallTimeout | 60000   |    No    | Time in milliseconds the export waits for a slow client to take the buffered data before it fails and the connection is reset. Raise it if clients with slow connections fail. It must be positive and below the 5 minute lock period (300000), otherwise Core does not start. |

</details>

<details> 
<summary><b>Admin System Import Configurations</b></summary>

Settings of `POST /v1/admin/system-import`, which merges the archive
`POST /v1/admin/system-export` produces into the `public` and `platform` buckets, or replaces them with it (`mode=replace`). Refer to [Admin system import](docs/admin-system-import.md) to learn more.

| Setting                            | Default | Required | Description                                                                                                                                              |
|-------------------------------------|:-------:|:--------:|----------------------------------------------------------------------------------------------------------------------------------------------------------|
| adminSystemImport.stallTimeout     | 60000   |    No    | Time in milliseconds the stage phase waits for the next chunk of the upload before failing it with `408` and releasing the guard. Must be positive, otherwise Core does not start. |
| adminSystemImport.progressInterval | 15000   |    No    | Time in milliseconds between progress lines on the response while the replace phase runs. Must be positive, otherwise Core does not start.              |
| adminSystemImport.parallelism      | 4       |    No    | Blob storage calls a system import runs at a time while it stages, wipes, copies and deletes its staging. Must be at least 1, otherwise Core does not start. Above 5, also raise the JVM option `-Dhttp.maxConnections` to at least this value, so idle connections to blob storage are reused instead of reopened. |

</details>

<details> 
<summary><b>Redis Configurations</b></summary>

| Setting                                  | Default | Required | Description                                                                                                                                                                                                                                                                                                                                                                                    |
|------------------------------------------|:-------:|:--------:|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| redis.singleServerConfig.address         |    -    |   Yes    | Redis single server addresses, e.g. "redis://host:port". Either `singleServerConfig` or `clusterServersConfig` must be provided.                                                                                                                                                                                                                                                               |
| redis.clusterServersConfig.nodeAddresses |    -    |   Yes    | Json array with Redis cluster server addresses, e.g. ["redis://host1:port1","redis://host2:port2"]. Either `singleServerConfig` or `clusterServersConfig` must be provided.                                                                                                                                                                                                                    |
| redis.singleServerConfig.* / redis.clusterServersConfig.* | - | No | Any other Redisson setting, e.g. `retryAttempts`, `retryInterval`, `timeout`, `pingConnectionInterval`, `keepAlive`, `connectionPoolSize`. Top-level Redisson settings such as `nettyThreads`, `threads` and `sslVerificationMode` go directly under `redis`. Core fails to start on a setting Redisson does not know, so check the names against the [Redisson configuration docs](https://redisson.pro/docs/configuration/) when upgrading. To detect dead connections early, set `pingConnectionInterval` (e.g. 30000) and `keepAlive` to `true`. |
| redis.provider.*                         |    -    |    No    | Provider specific settings                                                                                                                                                                                                                                                                                                                                                                     |
| redis.provider.name                      |    -    |   Yes    | Provider name. The valid values are `aws-elasti-cache`(see [instructions](https://docs.aws.amazon.com/AmazonElastiCache/latest/red-ug/auth-iam.html)), `gcp-memory-store`(see [instructions](https://cloud.google.com/memorystore/docs/cluster/access-control)), `azure-redis-cache`(see [instructions](https://learn.microsoft.com/en-us/azure/azure-cache-for-redis/cache-managed-identity). |
| redis.provider.userId                    |    -    |   Yes    | IAM-enabled user ID. **Note**. It's applied to `aws-elasti-cache`                                                                                                                                                                                                                                                                                                                              |
| redis.provider.accountName               |    -    |   Yes    | The resource name of the service account for which the credentials are requested, in the following format: `projects/-/serviceAccounts/{ACCOUNT_EMAIL_OR_UNIQUEID}`. The `-` wildcard character is required; replacing it with a project ID is invalid. **Note**. It's applied to `gcp-memory-store`                                                                                           |
| redis.provider.region                    |    -    |   Yes    | Geo region where the cache is located. **Note**. It's applied to `aws-elasti-cache`                                                                                                                                                                                                                                                                                                            |
| redis.provider.clusterName               |    -    |   Yes    | Redis cluster name. **Note**. It's applied to `aws-elasti-cache`                                                                                                                                                                                                                                                                                                                               |
| redis.provider.serverless                |    -    |   Yes    | The flag indicates if the cache is serverless. **Note**. It's applied to `aws-elasti-cache`                                                                                                                                                                                                                                                                                                    |

</details>

<details> 
<summary><b>Access Configurations</b></summary>

| Setting                   | Default | Required | Description                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
|---------------------------|:-------:|:--------:|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| access.admin.rules        |    -    |    No    | Matches claims from identity providers with the rules to figure out whether a user is allowed to perform admin actions (READ and WRITE access to any resource, approving publication requests from DIAL users. <br /> **Configuration example for DIAL Core**:<br /> "access": {"admin": {"rules": [{"function": "EQUAL","source": "roles","targets": ["admin"]}]}} <br /> **Where**, <br /> `function` - a matching function one of TRUE (any user is admin), FALSE (noone is admin), EQUAL, CONTAIN, REGEX <br /> `source` - the path to the claim in the JWT token payload that should be evaluated against the targets. <br /> `targets` - is an array of values that the system checks for in the source claim. |
| access.globalReader.rules      |    -    |    No    | Matches claims from identity providers with the rules to figure out whether a user is allowed to perform global reader actions (READ access to all public and private resources). Intended for background or scheduled jobs that need to read user data without write privileges. Applications (per-request API keys) are excluded even if they carry a matching role. <br /> **Configuration example**:<br /> "access": {"globalReader": {"rules": [{"function": "EQUAL","source": "roles","targets": ["global-reader"]}]}} |
| access.createCodeAppRoles |    -    |    No    | The list of user roles to be allowed to create custom code applications or run code interpreter. **Note**. Calls by per request key are permitted even if the originator doesn't have permissions.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |

</details>

<details> 
<summary><b>Applications Configurations</b></summary>

| Setting                                    | Default | Required | Description                                                                                                                                                                                                                                                                                                                                 |
|--------------------------------------------|:-------:|:--------:|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| applications.includeCustomApps             |  false  |    No    | The flag indicates whether applications should be included into openai listing (required for Code Apps, Custom Apps, Quick Apps, etc)                                                                                                                                                                                                       |
| applications.controllerEndpoint            |    -    |    No    | The endpoint to Application Controller Web Service that manages deployments for applications with functions                                                                                                                                                                                                                                 |
| applications.controllerTimeout             | 240000  |    No    | The timeout of operations to Application Controller Web Service                                                                                                                                                                                                                                                                             |
| applications.allowUserAuthoredDependencies |  true   |    No    | Whether user-authored applications may declare `resource_dependencies` (scoped access to the calling user's resources outside the appdata sandbox). A declared list grants nothing until consented, and never more than the calling user can reach. Set `false` to let only admins declare. Admin-authored applications are not gated. The setting gates writes only: an application saved earlier keeps resolving while its admin consent stands; withdraw the consent to stop it. |

</details>

<details> 
<summary><b>Code Interpreter Configurations</b></summary>

| Setting                         | Default | Required | Description                                                                                                                       |
|---------------------------------|:-------:|:--------:|-----------------------------------------------------------------------------------------------------------------------------------|
| codeInterpreter.sessionImage    |    -    |    No    | The code interpreter session image to use                                                                                         |
| codeInterpreter.sessionProxyUrl |    -    |    No    | The code interpreter will be deployed as a pod instead of knative deployment and all requests will be proxied through nginx proxy |
| codeInterpreter.sessionTtl      | 600000  |    No    | The session time to leave after the last API call                                                                                 |
| codeInterpreter.checkPeriod     |  10000  |    No    | The interval at which to check active sessions for expiration                                                                     |
| codeInterpreter.checkSize       |   256   |    No    | The maximum number of active sessions to check in single check                                                                    |

</details>

### Storage requirements

DIAL Core stores user data in the following storages:
* **Blob Storage** keeps permanent data.
* **Redis** keeps volatile in-memory data for fast access.

> [!NOTE]
> Refer to [Storage Requirements](docs/storage-requirements.md) to learn more.

### Dynamic settings

> [!NOTE]
> Dynamic settings are stored in JSON files, specified via "config.files" static setting, and reloaded at interval,
> specified via "config.reload" static setting. Refer to [example](sample/aidial.config.json).

**Dynamic settings can include the following parameters:**

| Parameter              | Description                                                                                                                                                                                                                                                                     |
|------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| routes                 | A list of registered routes in DIAL Core. Refer to [Routes](/docs/dynamic-settings/routes.md) to see dynamic settings.                                                                                                                                                          |
| interceptors           | A list of deployed DIAL Interceptors and their parameters. Refer to [Interceptors](/docs/dynamic-settings/interceptors.md) to see dynamic settings.                                                                                                                             |
| plugins                | Preview. Plugin instances DIAL Core runs in process: the id (`pluginId`) of their plugin code and their settings. Refer to [Plugins](/docs/dynamic-settings/plugins.md) to see dynamic settings.                                                                                           |
| globalInterceptors     | A list of interceptors to be executed for any deployment on chat completion request. Refer to [Interceptors](/docs/dynamic-settings/interceptors.md) to learn more.                                                                                                             |
| applications           | A list of deployed applications and their parameters. Refer to [Applications](/docs/dynamic-settings/applications.md) to see dynamic settings.                                                                                                                                  |
| models                 | A list of deployed models and their parameters. Refer to [Models](/docs/dynamic-settings/models.md) to see dynamic settings.                                                                                                                                                    |
| toolsets               | A list of available toolsets and their parameters. Refer to [Toolsets](/docs/dynamic-settings/toolsets.md) to see dynamic settings.                                                                                                                                             |
| routers                | A list of routers: deployments that pick the model serving a request. Refer to [Routers](/docs/dynamic-settings/routers.md) to see dynamic settings.                                                                                                                            |
| aliases                | Admin-managed deployments of their own that forward calls to a model, application or toolset and grant callers the right to call it. Refer to [Aliases](/docs/dynamic-settings/aliases.md) to see dynamic settings. |
| roles                  | API key or JWT roles and their parameters. Refer to [Roles](/docs/dynamic-settings/roles.md) to see dynamic settings.                                                                                                                                                           |
| keys                   | API keys and their parameters. Refer to [API Keys](/docs/dynamic-settings/keys.md) to see dynamic settings.                                                                                                                                                                     |
| retriableErrorCodes    | List of Retriable Error Codes for handling outages at LLM Providers. This list extends the existing error codes (429, 502, 503, 504) but doesn't override them.                                                                                                                 |
| rateLimitSchedule      | Deployment-wide anchor (timezone, week start day, reset time) for the DAY/WEEK/MONTH fixed calendar rate-limit windows. Refer to [Roles](/docs/dynamic-settings/roles.md#ratelimitschedule) to see dynamic settings.                                                            |
| orgUnitRoles           | Roles that can be assigned at an org unit, replacing or adding to the built-in `admin`, `editor` and `viewer`. Refer to [Org units](/docs/org-units.md#roles) to learn more.                                                                                    |
| spendingLimits         | Budget based spending limits: `mode` (`off`, `shadow` or `enforce`, default `off`), `defaultCostObject` (default `ORG`), the cost object of a call that carries no project, `autoBudgetSelection` (default `true`: the priority walk picks the budget of a call that indicates none and has no default budget in effect; `false` refuses such a call with `403` `no_budget`) and `budgetMandatory` (default `false`: `true` refuses a JWT call to a deployment that indicates no budget with `400` `budget_indication_required`, in every mode). A JWT caller declares the budget that pays with `X-DIAL-BUDGET: <costObject>/<id>`, else their default budget pays, else the walk; where the identity provider sets no `costObjectPath`, `X-DIAL-COST-OBJECT` names the cost object; see [Which budget pays a call](docs/dynamic-settings/policies.md#which-budget-pays-a-call) for the rules and the `400`/`403` codes. In `shadow` budgets are checked, metered and charged but never reject, and the legacy `costLimit` decides; in `enforce` a JWT caller is checked against budgets only (`429` with `budget_exhausted` and `retry-after` when every budget is used up; `403` with error code `no_budget` when no budget covers the model, except on the Claude Code and Codex routes, which answer `402` and `400`) and the legacy `costLimit` is ignored. API key callers always use the legacy `costLimit`. When the mode is `shadow` or `enforce` and `defaultCostObject` has no unexpired cost budget, Core logs a warning on each config rebuild and sets the gauge `dial_budget_personal_missing` to 1. In `shadow`, a call that `enforce` would reject is logged at INFO with its reason (the error code), user, cost object and model. In `enforce`, the Claude Code and Codex routes (`/anthropic/v1/messages`, `/anthropic/api/oauth/usage`, `/openai/v1/responses`, `/openai/responses`) also report the budget that pays the call as their spend caps (the usage endpoint only when the caller has exactly one budget in the cost object); see [Claude Code spend limits](docs/anthropic-spend-limits.md) and [Codex spend limits](docs/codex-spend-limits.md). A JWT caller's cost object is the claim named by `identityProviders.*.costObjectPath`, so set it to the claim that holds the project. |
| analytics              | `securedSubject`: the callers (by role, email or claim) whose analytics log rows carry no request, response or assembled body, as a secured key's rows do. Default `[]`. A dynamic setting, not one of the static `analytics.*` settings. Refer to [Analytics](/docs/dynamic-settings/analytics.md) to see dynamic settings. |
| applicationTypeSchemas | Map of application schemas where key - schema ID, value - schema itself in JSON format. All schemas must be conformed to the root schema `https://dial.epam.com/application_type_schemas/schema#`. See [link](config/src/main/resources/custom-application-schemas/schema.json) |

Budget policies are managed through the policy API or admin manifests. See
[Budget policy display names](docs/dynamic-settings/policies.md) for naming budgets shown in user statistics.

## Claude Code commands

This repository ships custom [Claude Code](https://claude.com/claude-code) slash commands under [`.claude/commands/`](.claude/commands). Each command file documents its own usage and prerequisites.

The workflow is split across three commands so each invocation maps to a single phase. Use them in order: `/start-issue` → implement → `/finish-issue` → `/open-pr`.

| Command         | Description                                                                            | Prerequisites                                                            |
|-----------------|----------------------------------------------------------------------------------------|--------------------------------------------------------------------------|
| [`/start-issue <issue-number>`](.claude/commands/start-issue.md) | Fetch a GitHub issue and create a branch from latest `development`.                  | [GitHub CLI (`gh`)](https://cli.github.com/) installed and authenticated (`gh auth login`). |
| [`/finish-issue`](.claude/commands/finish-issue.md)              | Run pre-commit checks (`checkstyleMain`, `checkstyleTest`, relevant tests) and commit using conventional commit format. |                                                                                              |
| [`/open-pr`](.claude/commands/open-pr.md)                        | Push the current branch and open a PR against `development`.                          | [GitHub CLI (`gh`)](https://cli.github.com/) installed and authenticated (`gh auth login`). |

> [!NOTE]
> To add a new command, drop a Markdown file into [`.claude/commands/`](.claude/commands) and append a row to the table above.

## Spec-driven process (OpenSpec)

Behaviour specs and change proposals live under [`openspec/`](openspec) and follow [OpenSpec](https://github.com/Fission-AI/OpenSpec):
`openspec/specs/<capability>/spec.md` describes current behaviour, `openspec/changes/<id>/` holds a proposal with its spec deltas, design and tasks, and `openspec/config.yaml` holds the project rules. See the "Process" section of [`CLAUDE.md`](CLAUDE.md) for the propose / apply / archive steps.

Prerequisites: [Node.js](https://nodejs.org/) 20.19 or newer. The OpenSpec CLI is pinned and run through `npx`, so no global install is required:

```bash
npx -y @fission-ai/openspec@1.14.3 validate --all --strict
```

Claude Code entry points: the `/opsx:*` commands under [`.claude/commands/opsx/`](.claude/commands/opsx) (`explore`, `propose`, `apply`, `update`, `sync`, `archive`) and the `sdd-*` workflows under [`.claude/workflows/`](.claude/workflows).

## License

Copyright (C) 2024 EPAM Systems

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.

