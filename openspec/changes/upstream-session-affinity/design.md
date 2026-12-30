# Design

## Context

For a model request, Core builds an upstream route from the model's `upstreams`. The balancer groups the upstreams by
tier, takes the highest tier that has an available upstream, and picks one at random in proportion to `weight`. An
upstream that answered a retriable status cools down and is skipped until its time is over. Three pins replace the
random pick: a client `X-UPSTREAM-ID` and, on Responses, the upstream stamped in echoed reasoning items both narrow the
list to one upstream, and an upstream cache entry, found in Redis by the hash of the prompt prefix, names the upstream
of the first attempt. Attempts after the first go through the balancer, within `maxRetryAttempts`, unless the request
sends `X-DIAL-CACHE-POLICY: cache-priority`: then every attempt goes to the entry's upstream. Core already
resolves a session id from the `tracing.conversationIdHeaders` request headers for spans and for the analytics
`session.id`, but upstream choice does not use it. So a request of a session that no pin catches, such as a harness
side request, lands on a random upstream, where the provider's prompt cache for that session is cold.

## Decisions

### D1. Session keys are bound by weighted rendezvous hashing

For each candidate upstream Core computes `u = hash(session key, upstream identity)` in (0, 1) and the score
`-ln(u) / weight`. The upstream with the smallest score wins. This is the same as the largest `weight / -ln(u)`, the
usual form of weighted rendezvous ("highest random weight") hashing. The score is an exponential random value with
rate `weight`, and the smallest of independent exponential values comes from upstream `i` with probability
`weight_i / sum of weights`. So each upstream gets its weight's share of session keys. Each score depends only on its
own upstream. So when an upstream leaves the candidates (cool-down, config), only its keys move, spread over the others
in proportion to their weights, and they return when it comes back. A new upstream takes only its own share, from
every other upstream in proportion. A weight change moves keys only to or from that upstream. These properties hold
while the same tier stays in use: the candidates are the highest tier that has an available upstream, so when that
tier changes (its last upstream leaves, or the config adds an upstream with a lower `tier` value), every key moves to
the new tier, and back when it returns. There is no state to share between Core instances, and the cost is one hash
per upstream.

**Rejected: a plain modulo hash** (`hash(session) mod n`, or a table of weighted buckets) - any change in the set of
candidates, including one upstream cooling down, remaps almost every session, and a weight change rebuilds the table.
**Rejected: a consistent-hash ring with virtual nodes** - weights are only approximate (through the number of virtual
nodes per upstream). The ring must be rebuilt on every config change, and the sessions of an upstream that cools down
go to its ring neighbours, not to all upstreams in proportion to weight. Its faster lookup gains nothing for a list of
tens of upstreams.
**Rejected: a sticky table in Redis** (session id to upstream) - a Redis read on every request and a write on the
first one, a TTL to choose, entries to repair on config changes, and a new stored record. Weights hold only at the
moment of assignment.

### D2. The hash is SHA-256 from the JDK, cut to 52 bits

`u` comes from the first 8 bytes of SHA-256 over the UTF-8 session key, one zero byte and the UTF-8 upstream identity
(D9). The bytes are read as an unsigned 64-bit number `h`, and `u = (floor(h / 2^12) + 0.5) / 2^52`, so `u` is never 0
and, as a `double`, never 1.0 (with 53 bits the largest value would round to 1.0). The session key is the session id,
or the session id, one zero byte and the thread id (D5). The score takes `StrictMath.log`, not `Math.log`, so every JVM
computes the same score, and all Core instances and versions agree until this decision changes.

**Rejected: `String.hashCode` or another 32-bit hash** - similar session ids give correlated values, and 32 bits
leave visible steps in `u`.
**Rejected: xxHash or Murmur3** - faster, but they need a new dependency or a copied implementation. Twenty SHA-256
digests of under 1 KB cost a few microseconds (task 2.4 measures it).

### D3. The toggle is a per-model `Boolean` `sessionAffinity`; unset means off

The benefit depends on the model: it needs several upstreams and a provider cache that is local to one upstream. The
dynamic config is hot-reloaded, so an operator can turn the feature on for one model and off again without a restart.
Unset means off, so nothing changes on upgrade. The field is a `Boolean`, not a `boolean`, so that a global default
added later can apply to the models that leave it unset, without a change to the model field.

**Rejected: a global default in this change** (static settings or dynamic global settings) - it reaches models that
gain nothing. It can be added later as the value of an unset field.
**Rejected: an enum such as `upstreamSelection: "random" | "session"`** - there are two values today. A boolean is
simpler to set and to test.
**Rejected: a request header that turns it on** - the harnesses cannot be changed, and the operator, not the client,
knows which models have many upstreams.

### D4. The session id has its own header list, without the client channel id

New static settings `upstreamSessionAffinity.sessionIdHeaders`, default `x-claude-code-session-id`, `thread-id`,
`x-session-id`, `X-CONVERSATION-ID`. The rules are those of `tracing.conversationIdHeaders`: the first usable header,
trimmed, at most 256 characters, credential header names dropped with a warning. The resolver takes the list as a
parameter, so spans, analytics and routing share one code path with two lists. The default lists live in the new
settings record, in code, and apply when a key is absent; an explicit `[]` turns the lookup off. The bundled
`aidial.settings.json` lists the same values for documentation, but the test-resources copy shadows it, so it cannot
carry the defaults.

The tracing list also has `x-dial-client-channel-id`, ahead of `X-CONVERSATION-ID`. Core creates a client channel id on
each subscribe when the client sends none (`ClientChannelController.subscribe`), so it belongs to a connection, not a
conversation. Measured on a production deployment over 7 days, for chat UI calls: 77% of the calls carried a channel
id, and it changed on almost every turn (99 distinct channel ids per 100 requests), while the conversation id stayed
the same for the whole conversation. With the tracing list, such a conversation would get a new session key on each
turn, so session affinity would do nothing for it. Harness session headers were stable: for one coding harness the
header was present on every call and equal to the session id that analytics stores.

**Rejected: reuse `tracing.conversationIdHeaders`** - the channel id above. Moving `X-CONVERSATION-ID` ahead of it in
the tracing list would also change the analytics `session.id` of chat UI calls, which other readers of the analytics
data rely on.
**Rejected: a hash key that includes the caller (user or API key)** - the shipped harnesses send random session ids,
so two callers rarely share one. When they do, both only land on the same upstream, which any two callers can do
today.

### D5. A thread id splits a session's load

New static settings `upstreamSessionAffinity.threadIdHeaders`, default `x-claude-code-agent-id`, same rules as D4. A
coding harness sends this header only from a sub-agent, so the main conversation and its side requests share one
session key, and each sub-agent gets a key of its own.

A session's sub-agents run in parallel and can send most of a model's traffic in a busy minute. Measured on a
production deployment over 7 days, for models with many upstreams: with the session id alone as the key, the busiest
key-minute (by prompt tokens) came from one sub-agent fan-out, and several key-minutes were above 70% of it. With the
thread id in the key, the busiest key-minute was about 40% lower and none was above 70% of the old peak. A sub-agent
conversation shares little with the main conversation beyond the static system prompt and tools, which are cached on
every upstream anyway, so splitting costs almost no cache hits. Sub-agent conversations already stayed on their
upstream in 98.5% of calls through the cache entry. Side requests, the calls this change is for, carry no thread id.

**Rejected: the session id alone** - one session's fan-out on one upstream (the numbers above).
**Rejected: no session affinity for sub-agent requests** - it needs the same header to tell them apart, and leaves
their first call to the random pick.

### D6. The session pick comes after `X-UPSTREAM-ID`, reasoning items and `cache-priority`, before the cache entry

`X-UPSTREAM-ID` is an explicit choice, and a stamped reasoning item can be decrypted only by its upstream, so both
still win. Requests narrowed to one upstream by them do not compute the hash.

The session pick wins over the upstream cache entry. The cache entry is followed without an availability or session
check, and every successful request rewrites it with the upstream that served it. If the entry won, one retry or one
cool-down that moves the main conversation to another upstream would keep it there: each later request of the main
conversation finds the entry of the previous one, while the session's side requests go back to the session's upstream
when it is available again. The session would stay split until its conversation is compacted, which is the problem
this change fixes. With the session pick first, the main conversation comes back too, and pays one partial miss: its
session upstream still holds the shorter prefix of the turn before the move.

Core still looks up the cache entry, sends its breakpoint path to the upstream (adapters use it to restore a cache
marker) and writes the entry after a `200`, as today. Requests without a session key, and models without the field,
still follow the entry. When the session pick overrules the entry, Core still sends the entry's breakpoint path and
`X-DIAL-CACHE-EXTRA-METADATA`, as a retry to another upstream does today, so adapters already accept both from an
entry that another upstream wrote.

A request with `X-DIAL-CACHE-POLICY: cache-priority` (sent by the client or by the model's `defaultHeaders`) and a
cache entry sends every attempt to the entry's upstream, as today, also with a session key: the policy is an explicit
choice, like `X-UPSTREAM-ID`. Without a cache entry the policy changes nothing and the session pick applies.

**Rejected: the session pick below the cache entry** - the split above.
**Rejected: the session pick below the cache entry only when the entry's upstream is available** - it still splits
after a retry, because the retry's upstream is available.
**Rejected: the session pick also above `cache-priority`** - the policy would do nothing for a model with
`sessionAffinity: true`, also where an operator sets it in the model's `defaultHeaders`.
**Rejected: dropping `X-DIAL-CACHE-EXTRA-METADATA` when the session pick overrules the entry** - retries already send
it to another upstream, so it adds code for a case that adapters handle.

### D7. Retries take the session key's next choices

A later attempt of a request with a session key goes to the session key's best choice among the upstreams that are
available, have a weight above 0 and were not tried by this request, in the highest tier that has one such upstream.
Tried upstreams are removed before the tier walk, so once a request has tried every upstream of a tier, its retry moves
on to a lower tier, even when an upstream it tried is available again. When none is left, the balancer's fallback
over cooled-down upstreams chooses among the untried ones; when that is empty too, the request ends as today. The
session path keeps its own record of tried upstreams: `TieredBalancer.next` adds to `usedUpstreams` only in its
fallback branch. A request that fails on the session's upstream with a retriable status cools that upstream down, so
the session's next requests take the same next choice, and the retry warms the provider cache there. The attempt
bound, the retriable statuses and the error answers do not change.

**Rejected: retries through the weighted balancer** - the retry would warm a random upstream, and its cache entry
would name it, while the session's next requests go to its next choice.
**Rejected: the candidates in a fixed order without skipping tried ones** - an upstream that answered
`Retry-After: 0` is available again at once and would be chosen again by the same request.

### D8. An upstream that cools down is skipped by the same hash

The hash runs over the upstreams that the balancer would use for the first attempt: the available ones with a weight
above 0 in the highest tier that has one. When the session's upstream cools down, the hash names the session's next
choice, the same one for every request until the upstream is available again. When no upstream of any tier is
available, Core uses the balancer's existing fallback. Availability is the state that one Core instance sees, as for
the balancer today.

**Rejected: the weighted random pick while the session's upstream cools down** - a cool-down lasts 30 s by default
after a `429` and up to 5 minutes after repeated `5xx`. Each request of the session would land on a random upstream
and miss the provider cache.
**Rejected: the session's upstream even while it cools down** - every request would go to an upstream known to fail.

### D9. The upstream identity is the id, else the endpoint, numbered when it repeats

The identity is the upstream's `id`, or its `endpoint` when it has no `id`, the same identity that `X-UPSTREAM-ID`
matches. `id` is required only for upstreams that declare `interfaces` (`ConfigPostProcessor.validateUpstreamInterfaces`
rejects the model otherwise), and nothing checks that identities differ. Two upstreams with one identity, such as two
with no `id` behind one adapter endpoint (two cloud projects told apart by `key` or `extraData`) or an `id` equal to
another upstream's `endpoint`, would get equal scores for every session, and the second would get no sessions. So any
repeated identity is numbered: its second occurrence in the model's `upstreams` list uses `<identity>#2`, the third
`#3`, counting every upstream of the list, weight 0 included. Core computes the identities from the model's current
`upstreams` on each request, not from the cached balancer, which `UpstreamRouteProvider` reuses when the set of
upstreams is equal, whatever the order. An upstream with neither `id` nor `endpoint` passes validation only without
`interfaces`, and then has no URL to call; its identity is the empty string, numbered like any other. The docs
recommend a distinct `id` on every upstream of a model with `sessionAffinity: true`.

**Rejected: the list index for every upstream** - adding or removing an upstream near the top of the list would move
almost every session.
**Rejected: rejecting such a config** - it is valid today, and rejecting it would break models that never turn the
field on.

## Differences from today

| What | Today | After | Requirement |
| --- | --- | --- | --- |
| Model config | no such field | `sessionAffinity`, `Boolean`, unset means off | "Session affinity picks the first upstream" |
| Static settings | no such settings | `upstreamSessionAffinity.sessionIdHeaders` and `threadIdHeaders` with defaults | "The session id comes from the session id headers", "A thread id splits a session" |
| First attempt of a request with a session key to a model with `sessionAffinity: true`, no `X-UPSTREAM-ID`, reasoning item or `cache-priority` with a cache entry | cache entry, else weighted random pick in the highest available tier | the session key's pick by weighted rendezvous hash in the same tier | "Session affinity picks the first upstream", "Session shares follow upstream weights and tiers", "Session affinity wins over the upstream cache entry" |
| The same while the session's upstream cools down | cache entry, else weighted random pick | the session key's next choice, the same for every request until the upstream is back | "Sessions move only from an upstream that leaves" |
| Later attempts of such a request | weighted random pick | the session key's best choice among the untried available upstreams in the highest tier that has one, else the balancer's fallback over the untried ones | "Retries follow the session's next choices" |
| `X-UPSTREAM-ID`, reasoning items, `cache-priority` with a cache entry, cache entry lookup, breakpoint path, extra metadata and write | as described in their capabilities | unchanged | "Pins that win over session affinity", "Session affinity wins over the upstream cache entry" |
| Model without the field, request without a session key | cache entry, else weighted random pick | unchanged | "Requests without a session key are balanced as today" |

## Effect per request

| What | Today | After, field off or no session key | After, field on with a session key | How measured |
| --- | --- | --- | --- | --- |
| Core passes, body copies, parses of a forwarded body | 1 pass, none, none | the same | the same | inspection of the diff |
| Redis and blob round trips | the cache entry lookup | the same | the same; no new read or write | inspection of the diff |
| Session key resolution | done for the analytics log and the span | field off: none; field on: up to 4 more header lookups that find nothing | up to 5 more header lookups; the session key is resolved only for a model with `sessionAffinity: true` | inspection of the diff |
| Hashing | none | none | one SHA-256 per upstream with a weight above 0, once per request and before the balancer lock; retries reuse the scores; none when `X-UPSTREAM-ID` or a reasoning item applies | timing loop, task 2.4 |
| Balancer lock | held for the random pick | the same | held for a comparison of the scores; the digests run before the lock is taken | inspection of the diff |

## Risks / Trade-offs

- [Session keys differ in size] → weights split the session keys, not the requests or the tokens. A few heavy keys,
  or a client that sends one constant value as its session id, put their whole load on one upstream. Measured on a
  production deployment (D5): the busiest key-minute carried about 12 times the prompt tokens that the random pick put
  on one upstream in the same minute. Compare the busiest session-minute with the per-upstream token quota before
  turning the field on. A `429` moves the key to its next choice (D8); the analytics `session.id` shows heavy keys, and
  the operator can turn the field off for the model.
- [A `429` moves a share of all keys] → the upstream cools down for every key that maps to it, so about 1/n of the
  model's keys move at once, and back when it recovers. Each of them misses the provider cache on the move and
  partly on the way back.
- [Cool-down state is per Core instance, as today] → during a cool-down one instance can send a session to its first
  choice and another instance to its next choice.
- [Config changes] → adding, removing or reweighting an upstream moves the keys that map to it or away from it, and a
  change of the tier in use moves all of them (D1). Each of them misses the provider cache once.
- [Config reload skew] → Core instances reload the dynamic config at different moments, so for a short window they map
  some keys differently, and a session can alternate between two upstreams until every instance has the new config.
- [Repeated identities] → removing the first of two upstreams with one identity renames the second (`e#2` becomes
  `e`), so its sessions move; reordering such upstreams moves their sessions (D9). A distinct `id` avoids both.
- [A cool-down can end early] → any `200` from the cooled-down upstream ends its cool-down
  (`UpstreamState.succeeded`), for example a request that was already in flight there or one pinned there by
  `X-UPSTREAM-ID`, so its keys can move back before the `Retry-After` time is over.
- [Turning the field on] → requests that followed a cache entry now follow the hash, so each live session moves at
  most once.
- [A client can steer] → a client can choose a session id that maps to a given upstream. `X-UPSTREAM-ID` already lets
  it name one, so this adds nothing.
- [Not a strict binding] → content that only one upstream can read (for example web search results that the provider
  encrypted for one cloud project) still fails when a retry, a cool-down or another Core instance moves the
  conversation. Session affinity makes this rarer; a strict binding is a separate change.

## Migration Plan

No data migration, and nothing changes until an operator sets the field. Set `sessionAffinity: true` on a model only
after every Core instance runs this version: `Model` does not ignore unknown properties, so an older Core fails to
load a model that sets the field. For the same reason, remove the field before a rollback. Turning the field on or off
moves the model's sessions once, so each live session misses the provider cache at most once.

## Code map

- `Model.java` - the new field `sessionAffinity` (`Boolean`) with `@JsonAlias({"sessionAffinity",
  "session_affinity"})`, like its neighbours (D3).
- New record `UpstreamSessionAffinitySettings` with `from(JsonObject)` - holds the two default lists in code, used
  when a key is absent; an explicit `[]` stays empty (D4, D5).
- `AiDial.java` - builds the record from `settings("upstreamSessionAffinity")` next to
  `TracingSettings.from(settings("tracing"))` and passes it to the `Proxy` constructor; the controllers read it through
  a `ProxyContext` getter, as `ProxyContext.getTracingSettings` reads `Proxy.getTracingSettings` (D4).
- `server/src/main/resources/aidial.settings.json` - the new `upstreamSessionAffinity` section lists the same two
  defaults, for documentation only (D4, D5); `tracing.conversationIdHeaders` stays as it is.
- `TracingSettings.java:parseConversationIdHeaders` - the parser with the credential filter, shared with the new
  record (D4).
- `GenAiTraceAttributes.java:resolveConversationId` - takes the header list as a parameter, so routing calls it with
  its own lists (D4, D5).
- `ClientChannelController.java:subscribe` - creates a channel id when the client sends none (D4).
- `UpstreamRouteProvider.java:get(Deployment, CacheBreakpointContext, Function, String)` - gains the session key. It
  keeps it only for a `Model` with `sessionAffinity` and when no upstream id narrows the list (D6); the `AliasPass`
  branch stays as it is.
- `UpstreamRouteProvider.java:get(String, List, int, UpstreamCacheContext)` - hands the session key and the model's
  current `upstreams` list to the route; the identities come from that list (D9), because `isUpstreamsTheSame` reuses
  a balancer whatever the order.
- `UpstreamRoute.java:next` - with a session key: every attempt by the session pick over untried candidates (D6, D7),
  with the route's own set of tried upstreams; without one: unchanged (the cache entry, else `TieredBalancer.next`).
  The scores of all upstreams with a weight above 0 are computed here once per request, before the balancer's lock,
  and reused by retries.
- `UpstreamRoute.java:succeed` / `updateUpstreamCache` - unchanged: the entry names the upstream that served (D6).
- `TieredBalancer.java:next`, `RandomizedWeightedBalancer.java:next`, `UpstreamState.java:isUpstreamAvailable` - the
  tier walk, the weight filter and the availability check that the session pick repeats in a new synchronized method
  of `TieredBalancer`, with the tried upstreams removed first, and the fallback rules in `TieredBalancer.next` for when
  nothing is left, over the untried upstreams (D7, D8). `next` adds to `usedUpstreams` only in its fallback branch.
- `BaseDeploymentPostController.java:sendProxyRequest` - sends the entry's breakpoint path and
  `X-DIAL-CACHE-EXTRA-METADATA` (D6).
- `BaseChatCompletionController.java:processChatCompletionsRequestBody` (chat completions and embeddings),
  `ResponsesController.java:handleRequestBody` (header first, then `request.getEncryptedUpstreamId()`),
  `MessagesBaseController.java:prepareUpstreamRoute` - the callers that resolve and pass the session key.
  `ResponseItemController.java:forwardToUpstream`, `McpProxyController`, `ToolSetToolsController` and
  `BaseRouteController` pass none.
- `HashUtil.java:sha256Hex` - the JDK digest pattern: a `MessageDigest` per call (D2).
- Tests to reuse: `TieredBalancerTest`, `UpstreamRouteTest`, `UpstreamRouteProviderTest` (the provider takes a
  `Supplier<Random>`, so a unit test can fix the random pick), `MessagesApiTest.testAutoCachingPinsSecondTurnToSameUpstream`
  and `MessagesApiTest.awaitPin`, `ResponsesApiTest.testEncryptedContentAffinityPinsSecondTurnToSameUpstream`, and the
  test models in `server/src/test/resources/aidial.config.json`.
