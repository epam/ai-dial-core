# Proposal

## Why

Coding harnesses send a session id header on every request, and Core already reads it for spans and for the analytics
log. For upstream choice Core ignores it: each request gets the balancer's weighted random pick, unless one of three
pins applies. These are a client `X-UPSTREAM-ID`, the upstream stamped in echoed Responses reasoning items, and the
upstream cache entry that the adapter's `X-DIAL-CACHE-BREAKPOINT-PATH` answer creates. The adapter reports the cached
prefix at the request's last input item, so a later request matches that entry only when it extends the earlier
request. A request of the same session that sends the transcript with a different last item and no reasoning items
matches no pin. Harness side requests (a permission check, prompt suggestions, a summary) are such requests. They go
to a random upstream. A provider's prompt cache is local to one upstream (one region or one account), so on a model
with many upstreams these requests miss the cache that the session built.

Observed on a production deployment over 7 days: for a model with many upstreams, 60% of a harness's main-thread
calls that came less than 5 minutes apart switched upstream. Switched calls were 74% cached, calls that stayed on
their upstream 97%. Sub-agent conversations of the same model stayed on their upstream in 98.5% of calls, and the
conversations of another model in 99.4%.

## What Changes

- New model field `sessionAffinity` in the dynamic config: a `Boolean`, unset means off, hot-reloaded with the model.
- New static settings `upstreamSessionAffinity.sessionIdHeaders` (default `x-claude-code-session-id`, `thread-id`,
  `x-session-id`, `X-CONVERSATION-ID`) and `upstreamSessionAffinity.threadIdHeaders` (default
  `x-claude-code-agent-id`). The session key is the session id, together with the thread id when the request has one,
  so each sub-agent of a session gets its own key and a sub-agent fan-out does not land on one upstream. The client
  channel id is not in the list: it changes from turn to turn.
- With `sessionAffinity: true`, a request with a session key goes to the upstream that a weighted rendezvous hash of
  the session key and the upstream identities picks. The hash chooses among the upstreams that the balancer would
  use: available, with a weight above 0, in the highest tier that has one. Each upstream gets a share of session keys
  in proportion to its `weight`. While an upstream cools down after a retriable answer, its keys go to their next
  choice, and they come back when it is available again. A retry takes the key's next choice among the upstreams that
  the request has not tried yet.
- Precedence: `X-UPSTREAM-ID`, then a stamped reasoning item, then `X-DIAL-CACHE-POLICY: cache-priority` with a cache
  entry, then the session pick. Otherwise, for a request with a session key the upstream cache entry no longer
  chooses the upstream, so a retry cannot split a session for good; Core still looks the entry up, sends its
  breakpoint path and extra metadata and writes it. Requests without a session key follow the entry, else
  the weighted random pick, as today. The attempt bound and the error answers do not change.
- Without the field, or for a request without a session key, nothing changes.
- Docs: `docs/dynamic-settings/models.md` (the field), the static settings table in `README.md` (the two header
  lists), `docs/tracing.md` (why routing has its own list).

Out of scope:

- Sending the session id to Azure or OpenAI as `prompt_cache_key` in the adapter. That is a separate change in the
  adapter.
- A strict binding for content that only one upstream can read, such as web search results that a provider encrypts
  for one cloud project. Session affinity makes a move to another upstream rarer but does not forbid it. That is a
  separate change.
- Any change to the upstream cache entry: its format, its lookup and its write.
- A global default for the field (in the static settings or in the dynamic global settings), session affinity for
  config `routes`, and support for the field in the admin UI.
- A hash on the user or the API key for requests without a session id.

## Capabilities

Modified: `upstream-cache-affinity` (ten added requirements). "A string and its text block are the same prefix" is not
modified: a sentence in the added "Session affinity wins over the upstream cache entry" makes the session pick win
there too. `deployment-origin` (one modified requirement): "Upstream choice and the attempt bound" defers to
`upstream-cache-affinity` for the attempts that a pin decides; the attempt bound and the retriable statuses stay.
`responses-api` ("Reasoning item affinity") does not change. The session pick replaces the balancer's pick and, for
requests with a session key on a model with the field, the cache entry's pick.

## Impact

No issue. The change is motivated by the production measurements above and in `design.md` (D4, D5) and covers the
toggle, the header lists, the session pick, its place in the precedence, retries and the fallback when the session's
upstream is unavailable. It leaves out the `prompt_cache_key` change in the adapter. The two changes do not depend on
each other.

Code: `config` (`Model`), the static settings, and `server` (the `upstream` package, the session id resolver and the
three controllers that build an upstream route). No new dependency, no stored record, no Redis or blob call.
