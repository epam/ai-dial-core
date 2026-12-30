# Dynamic Setting for Aliases

An alias is a deployment of its own, with its own name, catalog entry and `userRoles`, that forwards every call to a
target deployment: a model, an application, a toolset or a router. Aliases are managed by admins only, in the
config file, platform storage, or [public storage](#aliases-in-public-storage). A caller who may use
the alias may call the target through it, even without any rights on the target; it does not let the caller read
the target's definition or credentials.

## aliases

A map of aliases and their [parameters](#aliasesalias_name):

* `<alias_name>` is the name callers call the alias by. It shares the namespace of `models`, `applications`,
  `toolsets`, `interceptors` and `routers`: a config with an alias and another deployment of the same name does not load. Aliases have no version of their own yet; put the version in the name,
  for example `assistant-v1`. It is independent of the target's version.

### aliases.<alias_name>

* `target`: The deployment the alias forwards to. Required.
  * `path`: `models/<name>`, `applications/<name>`, `toolsets/<name>` or `routers/<name>` for a deployment of the
    config, or `applications/<bucket>/<path>` or `toolsets/<bucket>/<path>` for an application or toolset resource,
    for example `applications/public/assistant`. The first segment is the target's type. It cannot name another
    alias.
* `presentAs`: The type the alias is listed and called as: `model`, `application`, `toolset` or `router`. Optional;
  by default, the type of the target. It must fit the target:

  | `presentAs` ↓ / target → | model | application                     | toolset | router |
  |--------------------------|-------|---------------------------------|---------|--------|
  | `model`                  | yes   | yes                             | no      | yes    |
  | `application`            | yes   | yes                             | no      | yes    |
  | `toolset`                | no    | yes, if the application has `mcp` | yes   | no     |
  | `router`                 | no    | no                              | no      | yes    |

  An alias over a router is listed as a router unless it states `presentAs: model` (or `application`), which lists it
  with the models (or applications) instead.

  Changing `presentAs` changes where the alias is listed and which endpoints serve it, not its name.
* `userRoles`: The roles that may use the alias. If not defined, the alias takes the target's: the `userRoles` of a
  config target, or, for a resource target, read access to the resource. An alias never opens its target to more
  callers than the admin listed.
* `defaultHeaders`: Headers the alias sets on each call under every name the client did not send, as a deployment's
  `defaultHeaders` do; a value the client sent wins. The target receives them as client headers. Not for an alias
  of type `toolset`: the config file ignores them there, and a stored alias with them answers `400`.
* `analyticsSecured` (or `analytics_secured`): A boolean, default `false`. When `true`, the calls made through the
  alias are secured: the target's analytics log row of such a call has no bodies, while a direct call to the target
  keeps them. Refer to [Secured deployments](analytics.md#secured-deployments).
* `displayName`, `description`, `iconUrl`, `intro`, `descriptionKeywords`: Shown in listings. When not set, the
  target's are shown, read on every listing, so they follow changes of the target.
* `displayVersion`, `author`, `createdAt`, `updatedAt`, `catalogSchemaId`, `catalogProperties`: Shown in listings.
  They describe the alias's own entry, so they do not fall back to the target's: the alias's version is its own, and
  the target's version is never shown as the alias's.

Other deployment fields (`endpoint`, `interfaces`, `features`, `pricing`, ...) are ignored on an alias: listings
show the target's features, pricing, limits, defaults and interfaces, so they never drift from it.

A config whose alias has no `target.path`, points to an alias, has the type `router` and a target that is not
`routers/<name>`, or has a `presentAs` that does not fit a config target does not load. A config target that does not exist only logs a
warning: the rest of the config loads, calls of the alias answer `503` and listings leave it out. A resource target
is read on every call, so a missing one is found then, and the call answers `503`. `/v1/admin/health/config` reports both as `aliases/<alias_name>` with reason
`alias_target_missing`, or `alias_target_incompatible` when the target no longer fits the alias's type; it reads
the resource targets for the report.

**Example:**

```json
{
  "models": {
    "gpt-4-internal": {
      "endpoint": "http://adapter:7001/openai/deployments/gpt-4/chat/completions",
      "userRoles": ["power-user"]
    }
  },
  "aliases": {
    "assistant-v1": {
      "displayName": "Assistant",
      "description": "General-purpose assistant.",
      "userRoles": ["default-user"],
      "target": { "path": "models/gpt-4-internal" }
    },
    "assistant-model-v1": {
      "presentAs": "model",
      "target": { "path": "applications/public/assistant" }
    }
  },
  "roles": {
    "default-user": { "limits": { "gpt-4-internal": { "day": "2000" } } }
  }
}
```

A user with only `default-user` can call `assistant-v1`, and gets `403` when calling `gpt-4-internal` directly.
`assistant-model-v1` shows the public application `assistant` as a model, with the application's display name and
description, to the callers who can read that application.

Admins can read the aliases of the config file with `GET /v1/admin/config/file/aliases` and
`GET /v1/admin/config/file/aliases/<alias_name>`.

## Calling an alias

An alias of the config file is called by its name; an alias [in public storage](#aliases-in-public-storage) by its
url `aliases/public/<alias_name>`. Either is called through the endpoints of its type (`presentAs`, or the target's
type), with that name as `<alias>`:

* `model`, `application` and `router`: `/openai/deployments/<alias>/chat/completions` (and `/completions`, `/embeddings`),
  `/openai/v1/chat/completions`, `/openai/v1/responses` and `/anthropic/v1/messages` with `model: <alias>`, and
  `/v1/deployments/<alias>/mcp` when the target application has `mcp`.
* `toolset`: `/v1/toolset/<alias>/mcp`.

Core calls the target in a second pass, as an application calls a model. For chat completions, completions,
embeddings, Responses (`/openai/v1/responses` and `/openai/responses`, not with `background: true`) and Messages, the
second pass runs in process: no HTTP request reaches Core, and the body goes over already parsed. Everything else an
alias forwards goes over Core's own HTTP address: MCP, `tokenize`, `truncate_prompt`, `configuration`, `rate`,
Messages `count_tokens`, background Responses and the operations on a stored response. That address is the static
setting `backgroundJob.localBaseUrl`, by default `http://localhost:<server port>`; set it when this port is not
reachable on `localhost`. The second pass:

* records the call chain: `execution_path` is `[alias, target]`, with one token-stats span and one analytics row per
  pass. The target's usage is counted once, by the target pass; the alias's row shows it as an application's row
  shows the usage of the models it called. The alias's row has no `request.body`, `response.body` or
  `assembled_response`, whatever the key: the target's row logs the bodies once. A target that refuses the call before
  calling its origin (a limit, access or interface error) writes no row, as on a direct call, so such a call logs no
  bodies;
* when it runs in process, has no HTTP server span of its own: it writes its request, operation and usage span
  attributes on the alias's span, which then shows the target's model and usage; latency, attempts and the response id
  stay the alias's (see [Tracing](../tracing.md)). An alias that an origin plugin's call reached runs under the
  plugin's span, so its target pass writes no span attributes, as the plugin's call does not;
* checks and charges limits and cost under the **target's** name, to the user who made the request. Several aliases
  to one model share its quota, and a role that reaches a model only through an alias needs its limit defined under
  the model's name; a limit under the alias's name has no effect, and the config load logs a warning for it. The limits
  are those of the caller's roles that the alias's `userRoles` admit: a role of the caller that is not in them does
  not count, even with a limit under the model's name. An alias without `userRoles` takes the target's limits as a
  direct call does;
* runs the target's interceptors and the global interceptors once;
* is not refused by `accessibleByPerRequestKey: false` on the target.

The right to call the target is in the per-request key the alias pass gives the second pass: `READ` on the target's
url in `perRequestSharedResources`. That url is the resource url of a resource target, and
`<models|applications|toolsets|routers>/platform/<name>` for a config target, the url the config store keeps it under.
Next to it the key records the alias's name, `aliasName`: the target pass reads the alias's `userRoles` from the alias
it names for the limits, and a router's answer names the alias. Both go on to the target's interceptors and to calls
back for the target itself (such as a translator's), and to nothing else. The per-request permission API refuses a
`platform` url, so an application cannot pass it on.

The alias relays the target's answer, error statuses included, so an error of the target pass may name the target.
The one exception is the no-budget refusal on the Responses routes and the Anthropic Messages route: the target pass
answers its alias pass 429, and the alias pass answers the client what a direct call of the target gets, the 400 on
Responses (see [Codex spend limits](../codex-spend-limits.md)) and the 402 on Messages (see
[Anthropic spend limits](../anthropic-spend-limits.md)). A background Responses request, whose target pass runs over
HTTP, keeps the 429. For that, the target pass marks its 429 with `X-DIAL-REFUSAL`, a header only Core sets: on these
routes and on `count_tokens` Core removes it from what a model's upstream, an application or an interceptor sends,
and sends it to no caller outside Core.
On Messages and Responses the alias makes no limit check of its own: it reads no spend caps and checks no token,
request or cost limit. It leaves the target's `anthropic-ratelimit-*` and `x-codex-*` headers as they are, on every
status, so Claude Code and Codex see the caps of the deployment that serves the call, also when a router in decision
mode chose the alias (see [Claude Code spend limits](../anthropic-spend-limits.md#which-cap-is-reported) and
[Codex spend limits](../codex-spend-limits.md#aliases)). Answers keep the target's `model` value; for a router
target in decision mode, the answer names the alias where the router would name itself (see [Decision mode](routers.md#decision-mode)). For a router target the alias grants the
router only: the deployment the router chooses is checked against the caller's own rights, unless the router has a
[delegated link](routers.md#delegated-links) to it. The caller's
`Authorization` header is not forwarded through an alias, so a target with `forwardAuthToken` does not receive it.

An alias behind a delegated link of a [router](routers.md#delegated-links) or an
[application](applications.md#delegated-links) is called whatever its `userRoles` say, and grants its target as on
any call. When the caller holds none of the roles the alias admits, the limits of its target are those of the
caller's roles that the deployment the client called first admits, or all of them when it has no `userRoles`. Core's
own poll of a background response reaches the alias by the key it issued to the alias's pass, also after the alias
stops admitting the caller.

When the second pass runs in process, the call behaves as a direct call of the target in four more ways: the
target's origin does not receive an `X-DIAL-OVERRIDE-NAME` from the alias (only one the target declares itself); the
answer carries `Access-Control-Allow-Origin`, `X-DIAL-TRACE-ID` and `X-DIAL-SPAN-ID` once; a file the target's answer
attaches, which the target pass shares with the alias, is shared on with the alias's caller, so an application that
calls an alias can read it; and a client that leaves before the answer cancels the target pass at once.

## Signing in to a toolset through an alias

A toolset target with per-user credentials (`API_KEY` or `OAUTH`) is signed in to through the alias:
`POST /v1/ops/toolset/signin` and `POST /v1/ops/toolset/signout` accept the alias's name as `url`. The caller needs
to be one who may use the alias, not to have rights on the target; the credentials are stored under the target,
where the target pass of an alias call finds them. Organization-level credentials (`credentialsLevel: GLOBAL`) need
an admin. The alias's entry in `/openai/toolsets` carries the target's `auth_settings`, without secrets, with the
caller's sign-in statuses, so that a client knows to sign in.

An application shown as a toolset has no toolset sign-in; its external services sign in on the application.

## Features, stored responses and consent

`tokenize`, `truncate_prompt`, `configuration` and `rate` of an alias of type `model`, `application` or `router` are served by
the target in a second pass, as calls are. A rating reaches the target's rate endpoint, or, when it has none, is
recorded under the target as for a direct rating.

A Responses API response stored through an alias is read, cancelled and deleted through the alias
(`/openai/v1/responses/<id>`, `.../cancel`), by the callers who may use the alias.

When the target requires consent (`features.consentRequired`, or declared `resourceDependencies`), so does the alias. `GET /v1/consent/<alias>` lists the
alias and its target, and the consent accepted with `POST /v1/consent/<alias>` covers both passes of the call; the
caller needs no rights on the target.

Not served through an alias yet: `/v1/toolset/<alias>/tools`.

## Listings

`/openai/models`, `/openai/deployments`, `/anthropic/v1/models`, `/openai/applications`, `/openai/toolsets`,
`/v1/routers`, `/v1/deployments` and `/v1/deployment-names` list an alias under its type, by its short name for a config
or platform alias, or by its resource url for a public alias, for the callers who may use it (one of its `userRoles`, or, when it has none, the callers
who may use its target), and their single-item endpoints answer for that name, for example
`/openai/models/aliases/public/assistant-v1`. Aliases to config deployments and to resources are both listed. An
alias whose target is missing is left out. Every listing that shows aliases lists and reads the public aliases, on
the task executor, except the router listings: an alias in public storage never has the type `router`.

An entry has the alias's name and display fields (with the fallbacks above) and the target's features, pricing,
limits, defaults and interfaces. It never shows the target's path or endpoint, nor any default headers (the alias's
or the target's), nor the target's version as the alias's.

## Aliases in public storage

Admins can also create aliases at run time, stored as resources directly under `aliases/public/<alias_name>`. A
public alias is called and listed by its url `aliases/public/<alias_name>`, the way a public application is
(`/openai/deployments/aliases/public/<alias_name>/chat/completions`, `"model": "aliases/public/<alias_name>"`,
`/v1/toolset/aliases/public/<alias_name>/mcp`). The url is its name everywhere: in the execution path, analytics and
listings. The bare name `<alias_name>` does not reach it; a config alias of that name is a different alias. A public
alias is read on each call, so a change applies to the next call.

| Method and path | What it does |
|---|---|
| `PUT /v1/aliases/public/<alias_name>` | Create or replace the alias. Honours `If-Match` and `If-None-Match` (`412` on a mismatch). |
| `GET /v1/aliases/public/<alias_name>` | Read the definition, target included. |
| `DELETE /v1/aliases/public/<alias_name>` | Delete the alias; the target is not touched. |
| `GET /v1/metadata/aliases/public/` | List the stored aliases. |

Every method is for admins only, `GET` included: other callers get `403`. A bucket other than `public` or `platform`
answers `404`; a folder
(`aliases/public/a/b`) answers `400`, and so does a name with characters other than letters, digits, `.`, `_` and `-`,
so that the id listings show is the id callers send. `GET` of a blob that calls ignore (written around this API, for
example without `target`) answers it with `status: invalid` and its `validationWarnings`. If storage cannot list the
stored aliases, listings answer without them.

**Body.** Only `target`, `presentAs`, `userRoles`, `defaultHeaders`, `analyticsSecured` and the display fields `displayName`,
`displayVersion`, `iconUrl`, `description`, `intro` and `descriptionKeywords`, with the meaning above;
non-empty `defaultHeaders` on an alias of type `toolset` answers `400`. Any other field answers `400` (`status` and a `name` equal to `<alias_name>` from a `GET` answer are ignored, so it can be sent back;
another `name` answers `400`).

**Checks on `PUT`**, before anything is written:

* the rules of the config load (`target.path` present and of a supported form, no alias as target, a `presentAs`
  that fits a config target): `400` with `validationWarnings`;
* the target is a config deployment other than a router, or a resource in the `public` bucket, such as
  `applications/public/assistant`; a router or a resource in any other bucket answers `400`;
* a resource target that exists must fit `presentAs` too: `400`. A target that does not exist is accepted; the alias
  is broken until it exists, calls of it answer `503`, listings leave it out, and `/v1/admin/health/config` reports
  `aliases/public/<alias_name>` with reason `alias_target_missing` (or `alias_target_incompatible`). An alias of the
  config file is reported under `aliases/<alias_name>`.

A public stored alias needs no unique short name among the deployments: its url cannot be the name of a config deployment.
An alias stored under `aliases/platform/<alias_name>` is called by its short name and shares the config deployment
namespace. Its PUT answers `409` without writing if a model, application, toolset, interceptor or router has that name.

**Example:**

```http
PUT /v1/aliases/public/search-tools-v1
Content-Type: application/json

{
  "displayName": "Search",
  "userRoles": ["default-user"],
  "target": { "path": "toolsets/public/internal-search" }
}
```

Callers with the role `default-user` then use `POST /v1/toolset/aliases/public/search-tools-v1/mcp`.

### Access

Who may use a stored alias is decided by its `userRoles`, exactly as for an alias of the config file: a caller with
one of them may call it and sees it in listings, others get `403`; an alias without `userRoles` takes the target's.
The public access rules of the public bucket (publication rules) do not apply to stored aliases: they cannot be set
on the root of the public bucket, where aliases are stored.

### What is refused

* Sharing an alias (`/v1/ops/resource/share/create`), a publication that adds or removes one, and copying or moving
  one (`/v1/ops/resource/copy`, `/v1/ops/resource/move`) answer `400`.
* A public alias is named only by `aliases/public/<alias_name>`: a different bucket, a folder under `aliases/public/`,
  `public/<alias_name>` or `<type>/public/<alias_name>` does not reach it or its target. A platform alias is called
  by its short name.
* Aliases cannot be written through `/v1/admin/validate` or `/v1/admin/apply` (there is no `Alias` manifest kind) or
  in a user bucket. A manifest model named like an alias of the config file fails. The admin system export includes
  the stored aliases, as the rest of the public bucket.
