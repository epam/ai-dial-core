# Design

## Context

For a Responses `reasoning` item, Core stamps the upstream `id` and the model name into the item's `id` and
`encrypted_content` on the answer. On a later request it restores the item and narrows the model's upstreams to the
stamped one, the same way as for `X-UPSTREAM-ID`, so the request gets one attempt; items that this upstream cannot read
are removed. On `POST /anthropic/v1/messages` Core forwards the parsed body as it is, apart from the model name. Core
already parses each event of a streamed Messages answer for token usage, but it parses a JSON answer only when a router
decision renames the model. On chat completions, the Anthropic adapter keeps the raw Claude content blocks of an
assistant turn, web search blocks included, in `custom_content.state` as `{"claude_message_content": [...]}`, sends that
state in one chunk, and on a later turn sends those blocks to Claude in place of the message text. Core parses every
chat completion chunk already, and it never reads or changes `custom_content.state`. Nothing in Core knows which
upstream produced a web search result, so only the upstream cache entry, when there is one, sends a later turn back to
it.

## Decisions

### D1. The stamp goes inside each encrypted string and holds a keyed hash of the upstream id, not the id

Core replaces the `encrypted_content` of each `web_search_result` and the `encrypted_index` of each
`web_search_result_location` with `dialenc:<base64url of {"h": upstream hash, "d": model name}>;<original value>`.
The prefix, the payload encoding and the unwrap are those of the reasoning `encrypted_content` stamp, so that code is
shared; only the upstream field differs. The provider docs already require clients to send both values back unchanged,
and clients do not read them, so a longer opaque string comes back to Core in the same place.

`h` is the first 12 bytes of HMAC-SHA256 over the upstream `id`, in base64url (16 characters). The model is not part
of the hash: `d` carries it in plain form, and the stamp is only read for the model that matches `d`, so hashing it as
well would add nothing to the match. The HMAC key is derived from the static `encryption` settings (`secret` and
`key`), which Core always requires (it does not start without them) and which every Core instance of an installation
shares; the derivation uses its own label, so the key is not the AES key. On a request, Core computes `h` for each
upstream of the model and compares. The stamp is encoded, not encrypted, so a client that decodes it sees the model
name but not the upstream id. Upstream ids can name internal resources (for example a region and a cloud project), and
a keyed hash cannot be reversed by hashing likely names. `h` is left out when the model has no configured `upstreams`:
Core never puts an endpoint into a stamp. Each result and each citation carries its own stamp, so Core can judge each
of them alone (D4).

**Rejected: the upstream id in plain form** (as reasoning stamps carry it today) - a client that decodes the stamp
sees ids that may name cloud projects. The reasoning stamps of Responses (`{"u", "d", "o"}`) still carry the plain
`id`, so one installation hides it in one stamp and shows it in the other. This change does not touch them: moving them
to `h` needs a read of the old `u` stamps for as long as such conversations live (Open Questions).
**Rejected: a hash without a key** - ids follow patterns, so a client could find an id by hashing likely names.
**Rejected: the id encrypted with `EncryptionService`** - longer, and with its fixed IV the same id always gives the
same value, so it hides no more than the keyed hash; the hash also needs no decryption.

**Rejected: the model name in the hash** - `d` already names the model in plain form, so the hash would only make `d`
tamper-evident, which protects nothing: a forged `d` can only make Core drop content.

**Rejected: a new field on the block** (for example `dial_upstream` next to `encrypted_content`) - typed client SDKs can
drop a field they do not know when they rebuild a message, and Core would have to remove it before forwarding anyway.
**Rejected: a wrapper around the whole `custom_content.state`** - it covers only the chat path, it changes the shape of
a state that an application may read, and on a mismatch Core could only drop the whole state, thinking blocks included.
**Rejected: stamping only `encrypted_content`** - Core could not tell which citations to remove. Vertex AI rejects the
`encrypted_index` of another project even when its result is gone (task 6.1), so the drop must be exact.

### D2. Core finds web search content by its block types, also inside the chat completion state

On Messages, Core walks `messages[*].content`. On chat completions, it walks every array inside
`messages[*].custom_content.state` (and inside the state of `choices[*].message` or `choices[*].delta` on the answer)
and treats an object with an Anthropic block type as a block. It does not read the adapter's key
`claude_message_content`. Core removes blocks only as elements of an array, where Messages and the adapter keep them.
So the adapter needs no change: it stores the blocks and sends them back as they are, Core
stamps them on the way out and restores them on the way in, and the adapter never sees a stamp. One walk serves both
paths and every adapter that keeps Anthropic blocks in its state.

**Rejected: an adapter change that keeps the upstream in the state** - the adapter gets the upstream's endpoint and key
in headers, not its `id`, and the change would not cover Messages clients.
**Rejected: reading the state through the adapter's own format** - it ties Core to one adapter's private keys.

### D3. The chosen upstream is the header's, else the newest stamped upstream that is available; one attempt

Order: `X-UPSTREAM-ID`; then the stamps in message order, taking the last one that names the current model and an
upstream in its `upstreams` that is available (D5); then the upstream cache entry; then the balancer. A chosen
upstream is passed to `UpstreamRouteProvider.get` as an upstream id, the path that `X-UPSTREAM-ID` and reasoning stamps
use, so the request gets one attempt on that upstream. The stamp wins over the cache entry: the entry only saves cost,
the stamp decides whether the request can succeed at all. With `X-UPSTREAM-ID`, content stamped by another upstream is
dropped (D4), because the provider would reject it. Web search stamps and reasoning stamps never meet on one request:
the first are on the Messages and chat completions routes, the second on Responses. The session pick of the draft
`upstream-session-affinity` comes after the stamp; that draft puts it before the cache entry, and this change does
not depend on that order.

Two upstreams in one conversation happen only after a move (D5): the stamped upstream cooled down, its content was
dropped, and later turns searched on another upstream. The newest stamp wins, so the conversation stays where it
moved: it keeps the newest search results, which matter most for the next answer, and it does not move back and drop
every search made since the move when the first upstream recovers. The price is that the search content from before the
move stays unreadable for the rest of the conversation: the client keeps it stamped and sends it again, and Core removes
it on every later turn, also after the first upstream has recovered. `docs/dynamic-settings/models.md` says so.

**Rejected: the first stamp wins** (as `drop-conflicting-reasoning` does for reasoning) - after the first upstream
recovers, the next turn goes back to it and drops all the newer searches; the turns before the move keep their prompt
cache there, but the body changes after the first dropped block anyway.
**Rejected: the model's retries for a pinned request** - a retry goes to another upstream, which answers the `400` of
today.
**Rejected: `X-UPSTREAM-ID` wins but foreign content is forwarded** (as Responses does for reasoning) - the request
then fails with the provider's `400`.

### D4. Content that the chosen upstream cannot read is dropped, with what belongs to it

Core drops content when its stamp names another model, an upstream not in the model's `upstreams`, or an upstream
other than the chosen one (any upstream when none is chosen). It removes the whole `web_search_tool_result` and every
`server_tool_use` whose `id` is its `tool_use_id`, in any message, because the API rejects a `server_tool_use` without
its result in a finished turn. It removes a stamped citation by the same rule, and a `citations` list that ends empty;
the text stays. Unstamped content, and stamps of the current model without `h`, are kept. Core logs one warning per
request with the count, like `drop-conflicting-reasoning`. The turn goes on with less context instead of failing.

The removal takes more than the provider forces: only `encrypted_content` and `encrypted_index` are unreadable, but the
`url`, `title` and `page_age` of a result and the `url`, `title` and `cited_text` of a citation go with the block, so a
later "open the second source" cannot be answered from the history. Keeping them needs a block of another shape (the
text note below), which changes what the client sent, so it stays out of this change. The signal of a removal is the
warning in the log only: the answer, the response headers and the analytics row do not say that a turn ran with less
context. Both are in the Open Questions.

**Rejected: an error answer (`400` or `409`)** - the chat UI and the coding harnesses cannot remove the blocks, so every
later turn of the conversation would fail. `drop-conflicting-reasoning` removed the `409` for reasoning for this reason.
**Rejected: dropping the whole state of a chat message** - it also drops the thinking blocks of that turn, which the
API needs in the last assistant turn of a tool loop with thinking on.
**Rejected: a text note in place of the dropped results** - Core would add content to the conversation. A note that
lists only the `url` and `title` of the removed results repeats what the history held, but it still changes the block
structure of the client's message; see the Open Questions.

### D5. An upstream that cools down or has weight 0 is skipped before the request; a failed pinned attempt is not moved

Before it pins, Core checks the stamped upstream on this Core instance: weight above 0, and not cooling down in the
model's balancer or in the balancer of the narrowed route for that upstream, where the failures of pinned requests are
recorded. If the upstream is not available, Core takes the upstream of the stamp before it; with none left, it drops the stamped
content (D4) and chooses the upstream as today, with the model's retries. When the pinned attempt itself gets a
retriable answer, the client gets what a pinned request gets today (deployment-origin, "No upstream left"). The
upstream now cools down, so the client's next try moves. The cost is one failed request per Core instance per
cool-down.

**Rejected: strict pinning while the upstream cools down** - every turn of the conversation fails until the upstream
recovers, which repeats today's retry loop; for an upstream drained with weight 0, forever.
**Rejected: moving within the same request after the pinned attempt failed** - Core would remove the blocks after the
first attempt, serialize the body again, compute the cache prefix hashes again (the block indexes shift) and switch the
route in the middle of the retry loop of three controllers. It saves the client one retry. See Open Questions.

### D6. Stamping is turned on per model by `webSearchAffinity`, default `false`; restoring always runs

Only models whose provider encrypts per upstream need stamps. Stamps go into the conversations that clients store, and
a Core version without this change forwards them as they are, so the provider rejects them: the flag keeps that
rollback risk to the models that need it. With the default `false`, nothing changes on upgrade. Restoring and dropping
run for every model, whatever the field, so a stamped body that reaches a model without the field (a router fallback
to another provider) is cleaned, and turning the field off later leaves no stamp unread. An operator sets the field on
every deployment that a router can pick for the same conversation, so content made by any of them carries a stamp.
A model that sets the field must give every upstream a distinct `id`, and the config rules enforce it on every write
surface (a stamp without `h` cannot pin a turn, and two upstreams with one `id` would send content of the second to the first).

**Rejected: always on for every model with `upstreams`, as for reasoning stamps** - it reaches models whose content any
upstream can read, and a rollback then breaks their conversations too.
**Rejected: a global default in the static settings** - it needs a restart and has the same reach. It can be added
later as the value of an unset field.

### D7. Core parses an answer only when it can hold web search content

Streamed answers are already parsed event by event. On Messages, Core stamps only a `content_block_start` with a
`web_search_tool_result` (the provider sends the result block whole in that event) and a `content_block_delta` with a
`citations_delta`. On chat completions, it walks only a chunk with `custom_content.state`. A JSON answer is parsed and
serialized again only when the field is set and a search of the body as a string finds `"encrypted_content"` or `"encrypted_index"`. Requests are parsed already; the
walk reads the block `type` of each Messages block, or each node of each chat state, and changes the tree in place.

**Rejected: parsing every JSON Messages answer** - Core does not parse them today, and most of them hold no search.

## Differences from today

| What | Today | After | Requirement |
| --- | --- | --- | --- |
| Model config | no such field | `webSearchAffinity`, boolean, default `false` | "Web search results stamped with their upstream" |
| Messages answer of a model with the field | values as the provider sent them | `encrypted_content` and `encrypted_index` stamped | "Web search results stamped with their upstream" |
| Chat completion state of a model with the field | not read | the same two values stamped, nothing else changed | "Web search content stamped in the chat completion state" |
| Request with stamped content (Messages, count_tokens, chat) | - (no stamps exist) | values restored; sent to the stamped upstream with one attempt | "Stamped web search content restored and sent to its upstream" |
| Request with content from another upstream, another model or a removed upstream | forwarded; the provider answers `400` | that content removed, the request goes on | "Web search content the chosen upstream cannot read is removed" |
| Stamped upstream cooling down or with weight 0 | - | its content removed, upstream chosen as today | "Upstream chosen for stamped web search content" |
| `X-UPSTREAM-ID` with content stamped by another upstream | - | the header wins, the foreign content is removed | "Upstream chosen for stamped web search content" |
| Pinned attempt gets a retriable answer | - | no second attempt; the next request moves | "A failed pinned attempt is not retried" |
| Unstamped content, Responses reasoning items | as described today | unchanged | "Web search content the chosen upstream cannot read is removed" |

## Effect per request

| What | Today | After, no web search content | After, with web search content | How measured |
| --- | --- | --- | --- | --- |
| Request body | parsed once, serialized after the chain | the same, plus one walk that reads each stamp once | the same walk, then the restore and removal walks; values restored and blocks removed in place | inspection of the diff |
| Streamed answer | each event parsed and serialized | the same, plus a type check per event | one more change per search result block and per citation event | inspection of the diff |
| JSON Messages answer | not parsed (one parse with a router decision) | one copy of the body into a string for a search for `"encrypted_content"` or `"encrypted_index"`, only with the field set | one parse and one serialization | inspection of the diff |
| JSON chat answer | parsed for usage and attachments | the same copy and search | one more parse and serialization | inspection of the diff |
| Answer size to the client | as the provider sent it | the same | about 60 to 100 more bytes per result and per citation (the stamp) | unit test of the stamp |
| Hashing | none | none, except one HMAC-SHA256 of the answering upstream per chat chunk or answer that carries a `custom_content.state` | one HMAC of the answering upstream per stamped streamed event, and one HMAC per upstream of the model when resolving a request that holds a stamp | inspection of the diff |
| Redis and blob round trips | the cache entry lookup and write | the same | the same | inspection of the diff |

## Risks / Trade-offs

- [Rollback] → a Core version without this change forwards stamped values, and the provider rejects them. See
  Migration Plan.
- [Encryption settings change] → old stamps then match no upstream, so their content is dropped once (D4) and the
  conversation goes on.
- [Upstream state per Core instance] → a cool-down is known only on the instance that saw the failure, so a turn can
  fail once on each instance (D5).
- [Lost context] → removed results are gone for the later turns too, as removed reasoning is. The answer text stays.
- [The newest upstream wins] → in a conversation with searches from two upstreams, the older searches are dropped
  (D3).
- [Upstreams without `id`, or with equal ids] → rejected for a model that sets the field (D6), so every stamp of such a
  model carries `h`, and `h` names one upstream.
- [Undocumented provider rules] → the docs say that both values must be sent back unchanged and that a
  `server_tool_use` without its result is rejected. Checked on Vertex AI with two projects (task 6.1): both values are
  bound to the project that made them, and a history without the result pair and without the citations of the other
  project is accepted. Bedrock accepts the same history after the drop (task 6.1a).
- [An assistant message of search blocks only] → a turn that paused right after a search can lose all its blocks; the
  provider may reject an empty assistant message in the middle of `messages`. Rare; not handled.
- [Content sent outside Core] → a client that sends a stamped answer straight to a provider gets the provider's `400`,
  as with reasoning stamps.
- [Dynamic filtering] → on platforms that offer it, nested search pairs run inside code execution. Core drops them by
  the same rule, but this is not verified. Vertex AI offers only the basic web search tool.

## Migration Plan

No data migration, and nothing is stamped until an operator sets the field. Give every upstream of the model an `id`
first: the config rules reject the field otherwise (D6). Set `webSearchAffinity: true` on a model
only after every Core instance runs this version, for two reasons: `Model` does not ignore unknown properties, so an
older Core fails to load a model that sets the field, and an older Core forwards stamped values unchanged. For the
same reason, remove the field before a rollback. Conversations that already hold stamped values fail with the
provider's `400` on an older version, so treat setting the field as a step that is not rolled back below this version.
Content made before the field was set has no stamp and is forwarded as today.

## Open Questions

- D3: with `X-UPSTREAM-ID`, this change drops foreign web search content, while Responses forwards foreign reasoning.
  Align Responses in a later change?
- D1: the Responses reasoning stamps carry the plain upstream `id`. Move them to the keyed hash with the same
  `EncryptedContentAffinityUtil.upstreamHasher`, still reading the old `u` stamps so earlier conversations keep routing?
  The parameter name `encryptedUpstreamId` of the reasoning code would then also change; it holds the raw
  `Upstream.getId()` today.
- D4: a removal is visible only in a log warning. Add a metric, a field of the analytics row (count of removed blocks
  and the reason: cool-down or drain, `X-UPSTREAM-ID`, another model), or a response header that a client could show?
  The analytics row and a header are changes of their own specs.
- D4: keep the sources of removed results, as a text note with their `url` and `title`, so a follow-up question about a
  source can still be answered?
- D4: an opt-in strict mode per model that answers with an error instead of removing, for evaluations and answers that
  must keep their citations. Build it when a consumer asks for it.

## Code map

- `EncryptedContentAffinityUtil.java:wrapContent`, `EncryptedContentAffinityUtil.java:unwrapContent` - the shared stamp
  format (D1) of the reasoning stamps, unchanged. Their encode and decode steps (`encodeContentStamp`,
  `readContentStamp`) are shared with the web search stamps, which work for any field name (`encrypted_content`,
  `encrypted_index`) and accept a payload with `h` in place of `u`, or with neither.
- `EncryptedContentAffinityUtil.java:resolveAndUnwrap` - the reasoning loop, unchanged; the model for the new web
  search walk: configured upstream ids, in-place removal, one warning (D3, D4); the reasoning loop keeps the first
  stamp, the web search walk the newest. New methods
  in the same class: the stamp walk over a JSON tree and the resolve walk over a list of block arrays, with the
  preferred upstream (the header) and an availability check as inputs.
- `EncryptedContentAffinityUtil.java:hasConfiguredUpstreams` - decides whether a stamp carries `h` (D1).
- `EncryptionService.java` (built in `AiDial.java` from the static `encryption` settings) - a generic keyed hash,
  `hmac(purpose, value)`, whose key is derived from the AES key per purpose, so it is not the AES key; the service
  knows nothing of upstreams or web search (D1).
- `EncryptedContentAffinityUtil.java:upstreamHasher` - the purpose label, the cut to 12 bytes and the base64url that
  make `h` out of `hmac` (D1).
- `ConfigPostProcessor.java:validateModelInvariants` - the rule that a model with `webSearchAffinity` gives every
  upstream an `id` (D6); the one hook that the file load, the Configuration API, apply and validate share.
- `ResolveEncryptedContentAffinityFn.java:apply` - today only for `ResponsesApiRequest`. Gains `MessagesApiRequest`
  and `ChatCompletionRequest`; reads `X-UPSTREAM-ID` (D3); returns `true` when it changed the body, because the chat
  path serializes the body only when a chain function reports a change
  (`BaseChatCompletionController.java:processChatCompletionsRequestBody`).
- `RequestObject.java:getEncryptedUpstreamId`, `RequestObject.java:setEncryptedUpstreamId`,
  `ResponsesApiRequest.java:resolveAndUnwrapEncryptedContentAffinity` - the pattern that `MessagesApiRequest` and
  `ChatCompletionRequest` follow.
- `MessagesController.java:buildEnhancementFunctions`, `MessagesBaseController.java:buildEnhancementFunctions`
  (count_tokens), `BaseChatCompletionController.java:buildEnhancementFunctions` - add
  `ResolveEncryptedContentAffinityFn` before `BuildUpstreamCacheFn`, as `ResponsesController` does, so the prefix
  hashes cover the restored body.
- `MessagesBaseController.java:prepareUpstreamRoute`, `BaseChatCompletionController.java:processChatCompletionsRequestBody`
  - the header, else `request.getEncryptedUpstreamId()`, as `ResponsesController.java:handleRequestBody` does (D3).
- `EncryptedContentWrapFn.java:apply` - the Responses events, unchanged. A new `StampWebSearchContentFn` stamps the
  Messages events (`content_block_start` with `web_search_tool_result`, `content_block_delta` with `citations_delta`),
  a JSON Messages answer and chat chunks or answers with `custom_content.state`, only for a model with
  `webSearchAffinity` (D6, D7).
- `RequestObject.java:webSearchRoots` - the parts of a request that the resolve walk reads: the content arrays of the
  Messages `messages`, or the `custom_content.state` of the chat `messages` (D2).
- `MessagesController.java:processResponse` (the `MessagesSseListener` functions) and
  `MessagesController.java:handleNonStreamingResponse`; `BaseChatCompletionController.java:handleProxyResponse` (the
  `ChatCompletionSseListener` functions) and `BaseChatCompletionController.java:handleNonStreamingChatCompletionResponse`
  - where the stamp runs; the JSON paths run it before the body is stored for the analytics log and sent (D7).
- `UpstreamRouteProvider.java:get(Deployment, CacheBreakpointContext, Function, String)` - the narrowing to one upstream
  and one attempt, with its own balancer key `<model key>:upstream:<id>` (D3). New method: whether an upstream id of a
  model is available, read from the model's balancer and from that narrowed balancer (D5).
- `TieredBalancer.java:next`, `RandomizedWeightedBalancer.java` (the weight filter), `UpstreamState.java:isUpstreamAvailable`
  - the availability rule that the new check repeats in a synchronized method of `TieredBalancer` (D5).
- `UpstreamRoute.java:next`, `TieredBalancer.java:createUpstreamUnavailableException` - the answer after a failed
  pinned attempt, unchanged (D5).
- `Model.java` - the new field `webSearchAffinity` with `@JsonAlias({"webSearchAffinity", "web_search_affinity"})`
  and `@JsonInclude(NON_DEFAULT)`, so a model without it is stored and returned as today, like `Deployment.analyticsSecured`
  (D6).
- Tests to reuse: `EncryptedContentAffinityUtilTest` (`reasoningItemFromAnotherUpstreamIsDropped` as the pattern),
  `ResponsesApiTest.testEncryptedContentAffinityPinsSecondTurnToSameUpstream`,
  `MessagesApiTest.testAutoCachingPinsSecondTurnToSameUpstream`, `ChatCompletionApiTest`, and the test models in
  `server/src/test/resources/aidial.config.json`.
