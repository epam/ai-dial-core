# Proposal

## Why

A Claude answer that used web search carries the results and the citations as encrypted strings: the
`encrypted_content` of each `web_search_result` and the `encrypted_index` of each `web_search_result_location`
citation. The client must send them back unchanged on later turns. Vertex AI encrypts them per Google Cloud project.
A model with web search and two upstreams in two projects fails a later turn that lands on the other project with
`400 messages.N.content.M: Invalid encrypted_content in search_result block`. Core does not retry a `400` and does not
cool the upstream down, so only the client's own retries can reach the right project, and each of them lands on a
random upstream.

Observed on a production deployment over 7 days: about 560 such errors. Most came from a chat UI that calls the model
through chat completions, sends no cache markers (so no upstream cache entry pins the turn) and retries every 3 s
until a try lands on the right project. For other clients, retries after `429` and `5xx`, cool-downs and the upstream
state that each Core instance keeps for itself still move a turn to the other project. An auto-router can also fall
back from the Vertex deployment to a Bedrock deployment of the same model, where the Vertex content is invalid too.

Core already solves this for OpenAI Responses `reasoning` items: it stamps them with their upstream, sends a later
turn back to it, and drops the items that the chosen upstream cannot read. This change does the same for web search
content. The draft change `upstream-session-affinity` maps a session to an upstream; that lowers the errors but cannot
remove them, because retries and cool-downs still move turns. This change is the strict fix.

## What Changes

- New model field `webSearchAffinity` in the dynamic config: a boolean, default `false`, hot-reloaded with the model.
- Stamp. For a model with the field set, Core stamps each `encrypted_content` of a `web_search_result` and each
  `encrypted_index` of a `web_search_result_location` in its answers with the model name and a keyed hash of the
  upstream `id` (an id can name a cloud project, so the id itself does not go to clients): on
  `POST /anthropic/v1/messages` (JSON and streamed) and inside `custom_content.state` of chat completion answers,
  where the Anthropic adapter keeps the Claude content blocks of a turn. The stamp uses the prefix and encoding
  of the reasoning stamps. The client still gets an opaque string that it sends back unchanged.
- Restore and pin. For every model, with or without the field, Core restores stamped values in a request before it
  forwards it: on `POST /anthropic/v1/messages`, `POST /anthropic/v1/messages/count_tokens` and chat completions. It
  sends the request to the newest stamped upstream of the model that is available, with one attempt. The stamp needs
  an `id` on the upstream, so the config rules reject a model that sets the field with an upstream without one, or with two upstreams that share an `id`.
- Drop. Web search content that the chosen upstream cannot read is removed before forwarding, and the request goes
  on: content stamped by another deployment (router fallback, another provider), by an upstream that the model no
  longer has, or by another upstream of the model. A `web_search_tool_result` goes together with its
  `server_tool_use` block, and a stamped citation goes alone. Unstamped content is forwarded as today.
- Unavailable upstream. When the stamped upstream is cooling down on this Core instance or has weight 0, Core drops
  its content and chooses the upstream as today. When the one pinned attempt gets a retriable answer, the client gets
  the error that a pinned request gets today, and the next request moves.
- Precedence: `X-UPSTREAM-ID`, then the web search stamp, then the pins without a stamp (the upstream cache entry, and
  the session pick of the draft `upstream-session-affinity`), then the balancer. With `X-UPSTREAM-ID`, content stamped
  by another upstream is dropped.
- Docs: `docs/dynamic-settings/models.md` (the field, what it stamps, the `id` on every upstream, the rollout and
  rollback rules).

Out of scope:

- Any change in the Anthropic adapter. Core finds the blocks in the state by their Anthropic block types and does not
  read the adapter's own keys.
- Responses `reasoning` items: their stamps and their drop rule stay as they are. This includes that
  `X-UPSTREAM-ID` there does not drop reasoning stamped by another upstream.
- Other provider content that a different upstream may not read: thinking block signatures, web fetch results, code
  execution results.
- Moving a request to another upstream within the same request after its pinned attempt failed (see design.md, D5).
- Web search content from turns made before the field was set: it has no stamp and is forwarded as today, so such a
  conversation can still get the `400`.
- Moving the reasoning requirements of `responses-api` into the new capability.

## Capabilities

New: `encrypted-content-affinity` (seven requirements): how Core keeps provider content that only one upstream can read
with that upstream. Not modified: `responses-api` ("Reasoning item affinity" and the two drop requirements),
`deployment-origin` ("Upstream choice and the attempt bound", "No upstream left": a stamp narrows the upstreams to
one, as `X-UPSTREAM-ID` does), `upstream-cache-affinity` (the cache entry is looked up and written as today).

## Impact

No issue. The change is motivated by the production measurement above. It covers the Messages API path, the chat
completions path that carries most of the errors, the router fallback to another provider, and an upstream that is
cooling down or drained. It leaves out the move within the same request after a failed pinned attempt.

Related: the draft change `upstream-session-affinity`, a separate PR. The two changes do not depend on each other. Each
lists the pins that win over its own pick; the one that lands second adds the other's pin to that list.

Code: `config` (`Model`) and `server` (`EncryptedContentAffinityUtil`, the two affinity functions, the Messages and
chat completions controllers, `UpstreamRouteProvider`). No new dependency, no stored record, no new Redis or blob call.
