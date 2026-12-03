# Dynamic Setting for Analytics

The `analytics` object of the dynamic settings (`aidial.config.json`, or `PUT /v1/settings/platform/global`) controls what
the analytics log writes for whom.

> **Note**: this is a dynamic setting and is hot-reloaded. It is not one of the static `analytics.*` settings of
> `aidial.settings.json` (`analytics.collectClaims`, `analytics.maxPendingBodyHeapPercent` and others, see the
> [README](../../README.md)). `securedSubject` placed among the static settings, or set as the environment variable
> `aidial.analytics.securedSubject`, has no effect.

## analytics.securedSubject

The callers whose analytics log rows carry no request body, response body or assembled streamed response, as the rows of a
[secured key](keys.md#keyscore_key) (`keys.<key>.secured`) do. All other fields of the rows are still written, and
the rows keep a [tool trace](#tool-trace).

`securedSubject` is a list of rules in the format of the admin and publication rules. The rules are OR-composed: a
caller is secured when it matches any of them. Each rule has:

* `source`: `roles`, `email`, or a claim path such as `user_name` or `org.dept`.
* `function`: `EQUAL` and `CONTAIN` (both ignore case), `REGEX`, `TRUE` or `FALSE`.
* `targets`: the values the `function` compares the source with.

Default `[]`, which matches nobody; `"analytics": null` reads as the default. A `PUT /v1/settings/platform/global` with an invalid rule (no `source` or `function`,
a `REGEX` target that does not compile) or with `securedSubject: null` answers `400`.

### Matching

* Only text claims and arrays of text match: a claim whose value is a JSON boolean or number (`true`, `3`) never matches.
* A `roles` rule also matches an API key's roles; claim and `email` rules match JWT users only.
* A caller is secured when its key is `secured` or it matches a rule.

### The call chain

The decision follows the call chain: an application called by a secured user writes its own calls without bodies too,
to models, applications, toolsets (MCP) and interceptors alike, and so do the rows of calls that fail.

Core decides when it saves a row, against the settings in force at that moment, so a change applies from the next row
saved. A background Responses API job's row is decided when the job completes, not when it was submitted.

The chain is followed through the per-request key only: Core sends it to the deployment, and a call made with it
carries the roles and claims of the user who started the chain. Core no longer knows that user, and writes the bodies,
when a deployment of the chain:

* calls another deployment with an API key of its own instead of the per-request key, or
* calls another service directly, not through DIAL Core. Core writes no row for such a call.

To keep the bodies of such a deployment out of the analytics log whoever calls it, set
[`analyticsSecured`](#secured-deployments) on it as well.

**Example**:

```json
"analytics": {
  "securedSubject": [
    {"source": "roles", "function": "EQUAL", "targets": ["legal"]},
    {"source": "user_name", "function": "EQUAL", "targets": ["one"]}
  ]
}
```

## Secured deployments

A deployment with `analyticsSecured: true` (or `analytics_secured`) has the conversations it serves kept out of the
analytics log, whoever calls it, while the log still records that the call happened. Its rows have no request body,
response body or assembled streamed response, as the rows of a [secured key](keys.md#keyscore_key) do. Every other
field is still written: user, deployment, execution path, token usage and cost, and the rows keep a
[tool trace](#tool-trace).

Every deployment type takes the field: [models](models.md), [applications](applications.md),
[toolsets](toolsets.md), [interceptors](interceptors.md), [routers](routers.md) and [aliases](aliases.md). The config in
force when a call runs decides, so turning the flag off takes effect on the next call. On a custom application or
toolset only a DIAL admin sets it (the config file, an admin apply, or an admin `PUT` to `public`). A user's write
keeps the stored value, and a new resource or a copy starts without it. A move keeps it only when a DIAL admin makes it. To hide a published agent, publish it, then
set the flag on the `public` copy.

### Down and up the call chain

* Down: the calls the secured deployment's interceptors make, and every call made below it with a per-request key
  minted at or below it, are written without bodies. An interceptor with the flag secures every deployment it fronts. A
  router with the flag secures the deployment it picks, and when a secured candidate of a router fails, the
  candidates the router falls back to are secured as well. An alias with the flag secures the calls made through it, and
  not the direct calls to its target.
* Up: the row of every pass above a secured call in the same trace is written without bodies too, when that row is
  written after the secured call started, its error rows and MCP rows included. An orchestrator that forwards data to a
  confidential agent and repeats its answer therefore does not log it either.
* After: a call started after a secured call, by its caller or by any caller above it, is secured as well, since the
  caller has seen the secured answer and may pass it on. When an application calls a secured model and then another
  model, neither model's row has bodies.
* A background Responses API job keeps the decision made when it was submitted, and takes the "up" rule when its row is
  written.

### Rows the rule does not reach

* A sibling call started before the secured one, for example a model the application called earlier. Calls started
  at the same moment may fall on either side.
* A row already written when the secured call starts, for example the row of an application that answered its caller
  before the call it made below finished. Once the first pass of the trace has ended, the passes still running below it
  are not marked either.
* Requests without a trace: with OpenTelemetry off (all-zero trace ids), only "down" applies.
* Stores other than the analytics log, such as the record of a background job in Redis, and whatever the deployment
  or its adapter keep themselves.

To hide a whole conversation, set the flag on the deployment the client calls.

### Upgrading

Upgrade every DIAL Core replica before setting `analyticsSecured` on any deployment. A DIAL Core version without the
field rejects a config file in which any deployment has it, even as `false`, and cannot read a custom application or
toolset stored with `analytics_secured: true`. To roll back, remove the field from the config file, set it to `false`
on every custom application and toolset that has it (a stored resource leaves out a `false` field), then downgrade.

**Example**:

```json
"applications": {
  "hr-assistant": {
    "endpoint": "http://hr-assistant:5000/openai/deployments/hr-assistant/chat/completions",
    "analyticsSecured": true
  }
}
```

## Tool trace

The analytics log keeps which tools were used, and whether an MCP tool worked, without the tools' inputs and outputs:

* Every MCP row has `mcp`, secured or not:
  * `method`: the JSON-RPC method of the request, for example `tools/call` or `tools/list`;
  * `tool`: the tool name of a `tools/call`;
  * `outcome`, for a `2xx` answer with a JSON-RPC response, plain JSON or an event stream: `success`, `tool_error`
    (the tool answered a result with `isError: true`) or `error` (a JSON-RPC error), and the JSON-RPC `error_code` of
    an `error`. For any other answer, `response.status` says what happened. A tool that failed often answers `200`,
    so count failures by `outcome` as well as by status.
* A secured chat completions row (of a secured key, of a caller matching `analytics.securedSubject`, or one of the
  rows [secured deployments](#secured-deployments) hide) has `tool_calls`: the names of the tool calls in the answer,
  streamed or not, in order, at most 32, each cut at 256 characters. It is left out when the answer has none. A row
  that keeps its bodies has no `tool_calls`: its response body holds them.

The arguments, the results, the ids of the tool calls and the JSON-RPC error message are never written. The names
come from the tools the toolset or the request declares: choose names that do not themselves hold confidential data.

`outcome` and `tool_calls` are read from the answer, so they are not written:

* for rows written without bodies because the log writer is behind, and for alias and router rows: their MCP rows
  have `mcp` with `method` and `tool` only;
* for an answer that does not parse, such as a compressed one.

Neither field is written for the Responses API and the Anthropic Messages API, background Responses jobs included.

**Example** of a secured MCP row (the other fields are left out):

```json
{"mcp": {"method": "tools/call", "tool": "search", "outcome": "error", "error_code": -32602}, "response": {"status": "200"}}
```
