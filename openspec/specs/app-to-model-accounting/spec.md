# app-to-model-accounting Specification

## Purpose
What happens when a deployment (application, interceptor, route target) calls Core back with the per-request key
Core sent it as `API-KEY`: what the key carries, how long it lives, how the child request inherits the
initiator's identity, trace and limits, and how the usage of every Core pass in the call tree is recorded and rolled
up to its ancestors. The origin request itself is the deployment-origin capability; this one covers the key's
lifecycle, the limits charged, the accounting records and the `statistics.usage_per_model` Core writes into a chat
completion answer. The buckets a per-request key sees (`GET /v1/bucket`) and the access its grants carry are the
resource-access-control capability; the background job that holds a Responses key is the responses-api capability.

## Requirements

### Requirement: One per-request key per Core pass
Core SHALL mint a fresh 32-character random key for every pass that forwards a request to an origin, other than to
a route upstream with its own `key`, store its record as a Redis string under `api_key_data:` +
`[<storage prefix>/]api_key_data/api_key_data/<key>` with the TTL `perRequestApiKey.ttl` (seconds, default 1800),
and send it to the origin as `API-KEY`. A background Responses request stores its key with the
`backgroundJob.jobTtlMs` TTL instead.

#### Scenario: Key stored with the default TTL
- **WHEN** a client sends `POST /openai/deployments/app/chat/completions` and settings have no `perRequestApiKey`
- **THEN** the origin request carries `API-KEY: <k>` where `<k>` is 32 characters, and Redis holds
  `api_key_data:api_key_data/api_key_data/<k>` with a TTL of at most 1800 s

#### Scenario: Each pass gets its own key
- **WHEN** the application calls `POST /openai/deployments/gpt-4/chat/completions` with `API-KEY: <k>`
- **THEN** the model's origin request carries `API-KEY: <k2>` with `<k2>` different from `<k>`

#### Scenario: Route upstream with its own key
- **WHEN** a route's only upstream declares `key: k1` and a client calls the route
- **THEN** the upstream request carries `k1` and Redis holds no new `api_key_data` record

### Requirement: Key TTL reset on update
Core SHALL reset a key's TTL to `perRequestApiKey.ttl` whenever it updates the key's record (a per-request share
granted with the key, attachments auto-shared from an answer), a background Responses key's included.

#### Scenario: Grant shortens a background key
- **WHEN** an application called by a background Responses request sends
  `POST /v1/ops/resource/per-request-permissions/grant` with the key it received, and settings have no
  `perRequestApiKey`
- **THEN** the key's Redis record has a TTL of at most 1800 s

### Requirement: Key contents for a root request
For a request authenticated by a project API key or a JWT, Core SHALL write into the key it mints: the client's
project key as `originalKey` (none for a JWT), the JWT claims as `extractedClaims`, Core's trace id as `traceId`,
the server span of this pass as `spanId`, the deployment (or route) name as `sourceDeployment`, `executionPath`
`[<deployment>]` (`[<router>, <deployment>]` after a router's decision) and `httpHeaders` holding
`X-CONVERSATION-ID` and `X-JOB-TITLE` when the client sent them.

#### Scenario: Root key record
- **WHEN** a user with a JWT whose `sub` is `u1` sends `X-CONVERSATION-ID: c1` to
  `POST /openai/deployments/app/chat/completions`, Core's span is `s1` in trace `t1`
- **THEN** the key record has `traceId: "t1"`, `spanId: "s1"`, `sourceDeployment: "app"`, `executionPath: ["app"]`,
  the `u1` claims and `httpHeaders: {"X-CONVERSATION-ID": "c1"}`

#### Scenario: Root key record after a decision
- **WHEN** a user calls router `r1` and its decision chooses `gpt-4`
- **THEN** the key Core sends to `gpt-4` has `sourceDeployment: "gpt-4"` and `executionPath: ["r1", "gpt-4"]`

### Requirement: Key contents for a child request
For a request authenticated by a per-request key, Core SHALL copy `originalKey`, `extractedClaims` and `traceId`
from the incoming key into the key it mints, copy `httpHeaders` from the incoming key when it holds any (else collect
them from this request as for a root), set `spanId` to this pass's span, `sourceDeployment` to the called deployment
and `executionPath` to the incoming path plus that deployment.

#### Scenario: Execution path grows
- **WHEN** `app` calls `POST /openai/deployments/gpt-4/chat/completions` with the key whose `executionPath` is `["app"]`
- **THEN** the key Core sends to `gpt-4`'s origin has `executionPath: ["app", "gpt-4"]`,
  `sourceDeployment: "gpt-4"` and the same `traceId`, `originalKey` and claims as the incoming key

#### Scenario: Headers collected when the incoming key has none
- **WHEN** the root client sent no `X-CONVERSATION-ID`, and `app` calls `gpt-4` with its key and
  `X-CONVERSATION-ID: c2`
- **THEN** the key Core sends to `gpt-4`'s origin has `httpHeaders: {"X-CONVERSATION-ID": "c2"}`

### Requirement: Interceptor state in the key
When Core forwards to an interceptor, the key it mints SHALL carry the deployment's interceptor list as
`interceptors`, the position of the called interceptor as `interceptorIndex`, the deployment the client called as
`initialDeployment` and the interface Core calls the interceptor on as `initialDeploymentApi`, so the interceptor's
call to `POST /openai/deployments/interceptor/...` reaches the next interceptor and, after the last, the initial
deployment.

#### Scenario: Next interceptor
- **WHEN** deployment `m` has interceptors `["i1", "i2"]` and `i1` sends
  `POST /openai/deployments/interceptor/chat/completions` with the key it received (`interceptorIndex: 0`)
- **THEN** Core forwards to `i2` with a key carrying `interceptorIndex: 1`, `interceptors: ["i1", "i2"]` and
  `initialDeployment: "m"`

### Requirement: Interceptor call back on the Anthropic Messages route
On `POST /anthropic/v1/messages` and its `count_tokens`, a call made with an interceptor's key SHALL go on along the
key's chain, on the path the call names, when its `initialDeploymentApi` is `anthropicMessages` and the body `model`
names its `initialDeployment`: to the key's next interceptor, and after the last to that deployment. This SHALL hold
whichever of the two paths the key was made on. A call whose body `model` names another deployment SHALL be a call to
that deployment.

#### Scenario: Next interceptor on the Anthropic Messages route
- **WHEN** deployment `m` has interceptors `["i1", "i2"]`, both declare pass-through `interfaces.anthropicMessages`
  with a URL, and `i1` sends `POST /anthropic/v1/messages` with the key it received (`interceptorIndex: 0`) and body `model: m`
- **THEN** Core forwards to `i2` with a key carrying `interceptorIndex: 1`, `interceptors: ["i1", "i2"]` and
  `initialDeployment: "m"`

#### Scenario: Interceptor calling another deployment on the Anthropic Messages route
- **WHEN** deployment `m` has interceptors `["i1"]`, `i1` declares `interfaces.anthropicMessages`, and `i1` sends
  `POST /anthropic/v1/messages` with the key it received and body `model: guard`
- **THEN** Core forwards the request to `guard`'s origin, and `m`'s origin receives nothing from that call

#### Scenario: Router candidate after a global interceptor
- **WHEN** the config declares `globalInterceptors: ["g"]`, router `r` chooses `m`, `m` has `interceptors: ["i2"]`,
  `g` and `i2` declare pass-through `interfaces.anthropicMessages` with a URL, each interceptor calls Core back with
  the body it received, and a client sends `POST /anthropic/v1/messages` with body `model: r`
- **THEN** the request reaches `g`, then `i2`, then `m`'s origin, each once

#### Scenario: Token counting goes on along the chain
- **WHEN** deployment `m` has interceptors `["i1", "i2"]`, both declare pass-through `interfaces.anthropicMessages`
  with a URL, each calls Core back on the path it received with the key and the body it received, and a client sends
  `POST /anthropic/v1/messages/count_tokens` with body `model: m`
- **THEN** `i1`, then `i2`, then `m`'s origin receive `POST .../anthropic/v1/messages/count_tokens`, each once, and the
  client gets `m`'s count

#### Scenario: Router candidate on token counting
- **WHEN** the config declares `globalInterceptors: ["g"]`, router `r` chooses `m`, `m` has `interceptors: ["i2"]`,
  `g` and `i2` declare pass-through `interfaces.anthropicMessages` with a URL, each interceptor calls Core back on the
  path it received with the body it received, and a client sends `POST /anthropic/v1/messages/count_tokens` with body
  `model: r`
- **THEN** `g`, then `i2`, then `m`'s origin receive `POST .../anthropic/v1/messages/count_tokens`, each once

#### Scenario: Key made on messages goes on along the chain on token counting
- **WHEN** deployment `m` has interceptors `["i1", "i2"]`, both declare pass-through `interfaces.anthropicMessages`
  with a URL, a client sends `POST /anthropic/v1/messages` with body `model: m`, and `i1` sends
  `POST /anthropic/v1/messages/count_tokens` with the key it received and body `model: m`
- **THEN** `i2` receives `POST .../anthropic/v1/messages/count_tokens` with a key carrying `interceptorIndex: 1`

### Requirement: Attached resources and per-request shares in the key
Core SHALL record in the key the files, folders, deployments, prompts, skills and resource credentials the request
attaches (`attachedFiles`, `attachedFolders`, `attachedDeployments`, `attachedPrompts`, `attachedSkills`,
`attachedResourceCredentials`) and copy into `perRequestSharedResources` the incoming key's `perRequestReceivers`
entries for the called deployment and for `initialDeployment`.

#### Scenario: Attachment readable by the deployment
- **WHEN** a user's request to `app` attaches `files/<bucket>/a.txt` the user can read
- **THEN** `app` can `GET /v1/files/<bucket>/a.txt` with the key it received while the request runs

#### Scenario: Resource shared to the next deployment
- **WHEN** the incoming key's `perRequestReceivers` maps `gpt-4` to resource `r`, and the request calls `gpt-4`
- **THEN** the key sent to `gpt-4` has `r` in `perRequestSharedResources`

### Requirement: Dependency grants in the key
For a called application that declares `resource_dependencies`, Core SHALL add to `perRequestSharedResources` each
granted explicit entry with its covered rights (see resource-dependencies), adding them to an entry already there for
the same target. For any called application, declaring or not, a covered star SHALL be carried as `initiatorAccess`,
`{"access": [...], "coveredBy": "user"|"admin"}`, written only when set, and never in `perRequestSharedResources`.

#### Scenario: Granted dependency in the key
- **WHEN** a user calls an approved application declaring `prompts/{current-user}/dep-smoke/` with `write`
- **THEN** the key the application receives can write under `prompts/<user bucket>/dep-smoke/` and nowhere else in the
  user's bucket

#### Scenario: Star in the key
- **WHEN** a user calls an application that declares the star, which the user consented to with `read`
- **THEN** the stored key data has `initiatorAccess` `{"access": ["READ"], "coveredBy": "user"}` and no
  `perRequestSharedResources` entry for the star

#### Scenario: Star approved by an administrator
- **WHEN** a user who did not consent calls an application whose list with the star an administrator approved
- **THEN** the stored key data has `initiatorAccess` with `"coveredBy": "admin"`

#### Scenario: Star of an application without a list in the key
- **WHEN** a user who consented to the star of an application without `resource_dependencies` with `read` calls it
- **THEN** the stored key data has `initiatorAccess` `{"access": ["READ"], "coveredBy": "user"}`

#### Scenario: Key without a covered star
- **WHEN** a user who gave no consent calls an application without `resource_dependencies`
- **THEN** the stored key data has no `initiatorAccess`

### Requirement: Authentication by a per-request key
Core SHALL accept a per-request key in `API-KEY` alone or with any `Authorization` header, taking the identity from
the key rather than the JWT, and SHALL NOT apply the original key's `allowedIpAddressRanges`. A project key in
`API-KEY` with a different `Authorization` value SHALL be answered `400` `Provided API key is not per request key`.

#### Scenario: Key with an unrelated Authorization header
- **WHEN** an application sends `API-KEY: <k>` and `Authorization: Bearer <other>`
- **THEN** the request is authenticated as the initiator recorded in `<k>`

#### Scenario: Project key with a foreign Authorization header
- **WHEN** a client sends `API-KEY: proxyKey1` (a project key) and `Authorization: Bearer xyz`
- **THEN** Core answers `400` with body `Provided API key is not per request key`

### Requirement: Key invalidated when its pass ends
Core SHALL delete the key it minted when the pass that minted it ends, whether the answer completed or an error was
answered; for a background Responses request whose origin accepted the job, the key SHALL be deleted when the job
ends instead, except as Client gone from an application and responses-api's Client gone from a model's background
stream state. A request with a deleted or expired key in
`API-KEY` SHALL be answered `401` with body `Unknown api key`.

#### Scenario: Key rejected after the answer
- **WHEN** `app` has answered its request, the key's Redis record is gone (Core deletes it after the answer is
  sent), and `app` sends `POST /openai/deployments/gpt-4/chat/completions` with that key
- **THEN** Core answers `401` with body `Unknown api key` and nothing is sent to `gpt-4`

#### Scenario: Key deleted on an error answer
- **WHEN** the origin answers `400`
- **THEN** the Redis record of the key Core sent it no longer exists

### Requirement: Child request context
For a request authenticated by a per-request key, Core SHALL use the key's `traceId` as the trace id, the key's
`spanId` as the parent span, the key's `sourceDeployment` as the calling deployment, and the user id, roles and
project from the key's claims, or the roles and project of its `originalKey` when it has no claims.

#### Scenario: Parent span from the key
- **WHEN** `app`, called in Core span `s1` of trace `t1`, calls `gpt-4` with its key
- **THEN** the analytics row of the `gpt-4` pass has `trace.trace_id: "t1"` and `trace.core_parent_span_id: "s1"`

### Requirement: Limits charged to the initiator
Core SHALL check and charge the token, request and cost limits of a `Model`, called by a client or with a
per-request key, against the initiator's bucket (`Users/<sub>/` for a JWT, `Keys/<project>/` for a project key) and
the initiator's roles; the calling deployment's own bucket is never charged. Only a `Model`'s answer is charged
token and cost usage.

#### Scenario: Initiator over quota
- **WHEN** user `u1` has used the `gpt-4` per-minute token limit of its role, and `app`, called by `u1`, calls `gpt-4`
- **THEN** Core answers `app`'s call `429` and nothing is sent to `gpt-4`

#### Scenario: Usage charged to the user
- **WHEN** `app`, called by user `u1`, calls `gpt-4` and it answers `200` with `usage.total_tokens: 15`
- **THEN** the `gpt-4/tokens` limit record under `Users/u1/` grows by 15

#### Scenario: Root call charged
- **WHEN** user `u1` calls `gpt-4` directly and it answers `200` with `usage.total_tokens: 15`
- **THEN** the `gpt-4/tokens` limit record under `Users/u1/` grows by 15

### Requirement: Which requests are limit-checked
On deployments-POST Core SHALL limit-check only a `Model`; `POST /openai/v1/chat/completions`,
`/openai/v1/responses` and `/anthropic/v1/messages` SHALL check the limits of the deployment they call whatever its
kind, except a router, which is never checked or charged on any API (see router-deployment).

#### Scenario: Application not checked on deployments-POST
- **WHEN** user `u1`'s role declares `limits.app.requestHour: 1` and `u1` has already sent one request to `app` this hour, and `u1` sends
  `POST /openai/deployments/app/chat/completions`
- **THEN** Core forwards the request to `app`

#### Scenario: Router not checked on the Messages API
- **WHEN** user `u1`'s role declares `limits.r1.requestHour: 1` and `u1` sends two `POST /anthropic/v1/messages`
  requests with `{"model": "r1", ...}` within one hour
- **THEN** Core forwards both to `r1`

### Requirement: Translated interface not limit-checked
A request for an interface the deployment serves in `translator` mode SHALL be neither checked nor charged (bar a
background Responses job's finish, responses-api): the translator's call back to Core is. `/anthropic/v1/messages`
alone still refuses it `429` when the initiator's day, week or month cost limit is already reached.

#### Scenario: Translated interface not charged
- **WHEN** user `u1` has used the `m` per-minute token limit of its role, and `m` serves `anthropicMessages` in
  `translator` mode, and `u1` sends `POST /anthropic/v1/messages` for `m`
- **THEN** Core forwards the request to the translator rather than answering `429`, and answers the translator's
  call back to `POST /openai/deployments/m/chat/completions` `429`

#### Scenario: Translator plugin's call charged once
- **WHEN** model `m` serves `anthropicMessages` in `translator` mode through a translator with `out:
  openaiChatCompletions` and `baseUrl: dial-plugin://p1`, `p1` calls `POST /openai/deployments/m/chat/completions` through
  its host, the origin of `m` answers `200` with `usage.total_tokens: 15`, and `p1` answers the client's request with
  that usage
- **THEN** the `m/tokens` limit record under `Users/u1/` grows by 15, not by 30

#### Scenario: Translator plugin's call refused over the limit
- **WHEN** user `u1` has used the `m` per-minute token limit of its role and sends `POST /anthropic/v1/messages` for
  that model
- **THEN** `p1` receives the request, and its call to `POST /openai/deployments/m/chat/completions` is answered `429`

### Requirement: Deployment closed to per-request keys
Core SHALL answer `403` `Deployment <id> is not accessible by <sourceDeployment>` to a deployments-POST,
`/openai/v1/chat/completions`, `/openai/v1/responses`, a decision API, `/anthropic/v1/messages` or `count_tokens`
request with a per-request key for a deployment whose features resolved for the
interface have `accessibleByPerRequestKey: false`. The last interceptor's call and a translator's call back carry such
a key, so they are refused; an alias's target pass is not.

#### Scenario: Application call refused
- **WHEN** `gpt-4` declares `features.accessibleByPerRequestKey: false` and `app` calls it with its key
- **THEN** Core answers `403` with body `Deployment gpt-4 is not accessible by app`

#### Scenario: Alias call accepted
- **WHEN** `gpt-4` declares `features.accessibleByPerRequestKey: false` and a caller calls an alias that targets it
- **THEN** Core answers `200` with the model's answer

#### Scenario: Token counting behind an interceptor refused
- **WHEN** model `m` declares `features.accessibleByPerRequestKey: false` and `interceptors: ["i1"]`, `i1` serves
  `anthropicMessages` and calls Core back on the path it received with its key, and a client sends
  `POST /anthropic/v1/messages/count_tokens` with body `model: m`
- **THEN** Core answers `i1`'s call back `403` `Deployment m is not accessible by i1`, and `m`'s origin receives
  nothing

#### Scenario: Decisions call refused
- **WHEN** `m` declares `features.accessibleByPerRequestKey: false` and `interfaces.openaiDecisions`, and `app` calls
  `POST /openai/v1/decisions` with body `model: m` and its key
- **THEN** Core answers `403` with body `Deployment m is not accessible by app`, and `m`'s origin receives nothing

### Requirement: Consent along the call tree
For a deployment whose resolved features have `consentRequired: true`, Core SHALL read the consent stored under the
initiator's bucket for the root deployment (the first `executionPath` entry for a per-request key, else the
deployment itself) and answer `403` `User didn't accept consent to call the deployment: <id>`: `<id>` is the root
when no consent is stored, else the called deployment when the consent lacks an `executionPath` entry or lacks the
called deployment marked `consentRequired`.

#### Scenario: No consent yet
- **WHEN** user `u1` calls `secured-app` (`consentRequired: true`) without having posted `/v1/consent/secured-app`
- **THEN** Core answers `403` with body `User didn't accept consent to call the deployment: secured-app`

#### Scenario: Child outside the accepted tree
- **WHEN** user `u1`'s stored consent for `A` lists `A`, `B`, `C`, `X` and `Y`, and `D` calls `X`
  (`consentRequired: true`) with a key whose `executionPath` is `["A", "D"]`
- **THEN** Core answers `403` with body `User didn't accept consent to call the deployment: X`, because `D` is not
  in the consent

#### Scenario: Consent behind interceptors
- **WHEN** model `m` (`consentRequired: true`) has interceptors `["i1", "i2"]`, user `u1` has posted only
  `/v1/consent/m`, and `i2` sends `POST /openai/deployments/interceptor/chat/completions` with its key
- **THEN** Core answers `403` with body `User didn't accept consent to call the deployment: i1`, because the root
  of that key's `executionPath` is `i1`

### Requirement: Token-stats span per pass
Core SHALL add each forwarding pass but a deployment feature call or a Responses item operation's pass to the origin
(its interceptor hops are added) as a span `{tokenUsage, parentSpanId, deploymentName, usagePerModel: []}` keyed by
its span id to the Redis string `deployment_cost_stats_tmp:[<prefix>/]<traceId>`.

#### Scenario: Child span recorded under the root
- **WHEN** root `app` (span `s1`, trace `t1`) calls `gpt-4` (span `s2`)
- **THEN** `deployment_cost_stats_tmp:t1` holds spans `s1` and `s2`, `s2` with `parentSpanId: "s1"` and
  `deploymentName: "gpt-4"`

#### Scenario: Feature call gets no span
- **WHEN** a client sends `POST /v1/deployments/app/tokenize` and `app` calls `gpt-4` with the key it received
- **THEN** `deployment_cost_stats_tmp:<traceId>` holds the `gpt-4` span and no span for the `tokenize` pass

### Requirement: Token-stats record TTL
Core SHALL refresh the token-stats record's TTL to `deploymentStats.ttlMs` (default 3600000, must be positive) on every
write; a trace whose root is a background Responses job uses max(ttlMs, `backgroundJob.jobTtlMs` +
`backgroundJob.scanIntervalMs`).

#### Scenario: Invalid TTL refused
- **WHEN** settings set `deploymentStats.ttlMs: 0`
- **THEN** Core fails to start with `deploymentStats.ttlMs must be positive, but got: 0`

### Requirement: Trace record deleted when the root ends
Core SHALL delete the trace's token-stats record when the root pass ends (or, for a background root, when its job
ends) and SHALL leave it when a child pass ends, except as Client gone from an application states. A trace rooted
in a deployment feature call or in a Responses item operation on a deployment without interceptors, which add no span,
is never deleted and expires with `deploymentStats.ttlMs`.

#### Scenario: Root ends
- **WHEN** root `app` answers its client
- **THEN** `deployment_cost_stats_tmp:<traceId>` no longer exists

### Requirement: Usage roll-up to the ancestors
When a pass reports usage, Core SHALL store it as that span's own `tokenUsage` (adding the report's `aggCost` to the
span's accumulated `aggCost`), and for every ancestor span add the report's `aggCost` to its `aggCost` and append
`{model: <reporting deployment>, usage}` to its `usagePerModel`, without merging by name or adding raw token counts
to the ancestor. A pass re-entered with a router's next candidate (router-deployment) keeps its roll-up; later
reports credit the new candidate.

#### Scenario: Two reports from the same model
- **WHEN** `app` calls `gpt-4` twice and each answers `200` with `usage.total_tokens: 10` and cost `0.1`
- **THEN** `app`'s span has `aggCost` `0.2`, zero own tokens, and two `usagePerModel` entries for `gpt-4` of 10
  tokens each

#### Scenario: Fallback keeps the failed candidate's roll-up
- **WHEN** router `r1` chooses `app-a` then `app-b`, `app-a` calls `gpt-4`, which reports cost `0.3`, and `app-a`
  then answers `503`, so the pass is re-entered with `app-b`
- **THEN** the pass's span still has `aggCost` `0.3` and a `usagePerModel` entry for `gpt-4`, and a model `app-b`
  calls credits `app-b/aggregated-costs`, not `app-a`'s

### Requirement: Aggregated cost records
For every ancestor span with a deployment name that receives a positive `aggCost` increment, Core SHALL add the
increment to the `<deployment>/aggregated-costs` limit record in the initiator's bucket; it SHALL NOT add it to the
initiator's `costs` record or the ancestor's `<deployment>/costs` record.

#### Scenario: Chain credited per ancestor
- **WHEN** user `u1` calls `router-app`, which calls `inner-app`, which calls `gpt-4` costing `0.40`
- **THEN** `router-app/aggregated-costs` and `inner-app/aggregated-costs` under `Users/u1/` each grow by `0.40`

### Requirement: One analytics row per Core pass
Core SHALL write one analytics row per pass that relays an origin's answer, a `Model` pass whose client disconnected
during the relay included, with `deployment`, `execution_path` from the key it minted, `parent_deployment` the
nearest preceding `execution_path` entry that is not one of the deployment's interceptors (absent for a root), and
`trace.trace_id`, `trace.core_span_id` and, for a child, `core_parent_span_id`; a decided request adds a router row.

#### Scenario: Parent deployment of a model called by an app
- **WHEN** root `app` calls `gpt-4`
- **THEN** two rows are written: `app` with `execution_path: ["app"]` and no `parent_deployment`, and `gpt-4` with
  `execution_path: ["app", "gpt-4"]` and `parent_deployment: "app"`

#### Scenario: Conversation id carried to the child row
- **WHEN** the client sent `X-CONVERSATION-ID: c1` to `app` and `app` calls `gpt-4` without that header
- **THEN** the `gpt-4` row carries conversation id `c1`

#### Scenario: One row for a decided request
- **WHEN** a user calls router `r1` in decision mode and its decision chooses `gpt-4`, which answers
- **THEN** one row is written for the pass, `gpt-4` with `execution_path: ["r1", "gpt-4"]` and
  `parent_deployment: "r1"`, and the router row for `r1` is written beside it

### Requirement: Passes without an analytics row
Core SHALL NOT write an analytics row for a pass that forwards to an interceptor, so usage an interceptor's body
reports is not recorded.

#### Scenario: Model behind interceptors
- **WHEN** model `m` has interceptors `["i1", "i2"]` and a client calls `m`
- **THEN** one row is written, for `m`, and none for `i1` or `i2`

### Requirement: Client gone from an application
When writing to the client fails during the chunked relay of an application's answer (not a `Model` or an
interceptor), Core SHALL reset the origin request, write the pass's row only as "Error rows for a relay that breaks"
says, and SHALL NOT delete the key it minted (it expires with its TTL) or, for a root pass, delete the trace's
token-stats record (it expires with `deploymentStats.ttlMs`). A buffered non-streaming chat completion does not
notice a failed write and ends as answered.

#### Scenario: Client disconnects from an application
- **WHEN** a client streams from root `app` and closes its connection mid-stream
- **THEN** the key Core sent `app` and `deployment_cost_stats_tmp:<traceId>` still exist in Redis

### Requirement: Usage in the analytics row
Core SHALL write in the row of a `Model` that answered 200 its own `token_usage` (none for another status), with
`deployment_price` and `price` both the DIAL cost when it is positive, else the `cost` and `aggCost` the upstream's
`usage` object carries, if any; in another
deployment's row the usage its body reports (zeros when none) with `price` the span's accumulated `aggCost`; and
`usage_per_model` as the span's entries when there are any.

#### Scenario: Application row
- **WHEN** `app` reports no usage and its `gpt-4` call cost `0.40` with 15 tokens
- **THEN** the `app` row has `token_usage.total_tokens: 0`, `token_usage.price: 0.40` and one `usage_per_model`
  entry `{"index": 0, "model": "gpt-4", "total_tokens": 15, ...}`

### Requirement: usage_per_model in the streamed answer
For a streamed `/chat/completions` answer (deployments-POST or `/openai/v1/chat/completions`: a
`text/event-stream` answer to a request with `stream: true`) Core SHALL remove `statistics.usage_per_model` from
every event the origin sends and, when the span has entries, write before `data: [DONE]` one event
`{"object":"chat.completion.chunk","choices":[],"statistics":{"usage_per_model":[...]}}` whose entries carry
`index`, `model` and token counts but no cost.

#### Scenario: Usage chunk before the terminator
- **WHEN** a client streams from `app`, which called `gpt-4` once using 15 tokens
- **THEN** the event before `data: [DONE]` is
  `{"object":"chat.completion.chunk","choices":[],"statistics":{"usage_per_model":[{"index":0,"model":"gpt-4","prompt_tokens":10,"completion_tokens":5,"total_tokens":15}]}}`

#### Scenario: Nothing to report
- **WHEN** a client streams from a model that calls nothing
- **THEN** no `statistics.usage_per_model` appears in any event

### Requirement: usage_per_model in the non-streamed answer
For a non-streamed `/chat/completions` answer (one whose `Content-Type` is not `text/event-stream`) Core SHALL set
`statistics.usage_per_model` to the span's entries, shaped as in the streamed answer, or remove it (and a
`statistics` object it leaves empty) when there are none. `/completions` and `/embeddings` answers SHALL NOT be
rewritten.

#### Scenario: Non-streamed answer rewritten
- **WHEN** a client sends a non-streaming chat completion to `app`, which called `gpt-4` once using 15 tokens, and
  `app` answers with `statistics.usage_per_model: [{"model": "fake", "total_tokens": 1}]`
- **THEN** the client's body has `statistics.usage_per_model` equal to
  `[{"index":0,"model":"gpt-4","prompt_tokens":10,"completion_tokens":5,"total_tokens":15}]`

#### Scenario: Non-streamed answer stripped
- **WHEN** a model answers a non-streaming chat completion whose body carries `statistics.usage_per_model` and the
  model called nothing
- **THEN** the client's body has no `statistics.usage_per_model`

### Requirement: Answers relayed without the usage_per_model rewrite
Core SHALL relay as it arrives, with neither the removal nor the added event, the answer of a pass that forwards to
an interceptor and a `text/event-stream` answer to a request without `stream: true`.

#### Scenario: Interceptor answer untouched
- **WHEN** model `m` has interceptor `i1`, and `i1` streams an answer to the client whose events carry
  `statistics.usage_per_model`
- **THEN** the client receives those events unchanged and no added `statistics.usage_per_model` event

### Requirement: Child reporting after the root ended
When a child pass reports usage after its root has ended, Core SHALL still charge the initiator's limits and write
the child's analytics row with its own usage, and SHALL NOT recreate the trace record, roll the usage up or write
aggregated cost records.

#### Scenario: Root stopped behind an interceptor
- **WHEN** the client stops the root request and the model the interceptor called then answers `200` with usage
- **THEN** the initiator's limits grow by the usage, the model's row is written with `usage_per_model` absent, and
  `deployment_cost_stats_tmp:<traceId>` does not exist

### Requirement: In-process child pass
Core SHALL check, charge and record a call from an origin plugin as a pass authenticated by the per-request key of
the plugin's pass: the target's role, consent and per-request-key access checks; its limits against the initiator's
bucket; a token-stats span under the plugin's span, rolled up as any child's; and a per-request key for the
target's origin and an analytics row for the target, each kept and written as for any child pass.

#### Scenario: Target limits charged
- **WHEN** plugin `p1` serving application `app` calls model `m`, and `m` answers `200` with `usage.total_tokens: 15`
- **THEN** the caller's token usage of `m` grows by `15`, as `GET /v1/deployments/m/limits` reports in
  `minuteTokenStats.used`

#### Scenario: Usage rolled up to the plugin's pass
- **WHEN** the same call is not streamed and `p1` relays its answer as the answer of `app`
- **THEN** the client's answer carries `statistics.usage_per_model` with one entry for `m`

#### Scenario: Child row
- **WHEN** the call completes
- **THEN** two analytics rows are written: one for `app`, and one for `m` with `parent_deployment: app`,
  `execution_path` `["app", "m"]` and the trace id of `app`'s row

### Requirement: Accepting consent refuses per-request keys
Core SHALL answer `POST /v1/consent/{id}` from a per-request-key caller with `403` and body `User consent is not allowed
for per-request keys`, before reading the body, and SHALL store nothing. A caller with a user's JWT or a project API
key SHALL be served as before for a deployment consent; a resource decision from a project API key SHALL be answered
`403` (resource-dependencies "Who may give a resource consent").

#### Scenario: Application accepts consent with its key
- **WHEN** an application called by user `u1` sends `POST /v1/consent/secured-app` with a valid consent body and the
  per-request key it received
- **THEN** Core answers `403` with body `User consent is not allowed for per-request keys`, and `GET
  /v1/consent/secured-app` by `u1` still answers `accepted: false`

#### Scenario: User accepts consent
- **WHEN** user `u1` sends the same `POST /v1/consent/secured-app` with the user's JWT
- **THEN** Core answers `200` and the call by `u1` to `secured-app` passes the consent check

#### Scenario: Project key accepts a deployment consent
- **WHEN** `proxyKey1` sends `POST /v1/consent/secured-app` with a valid consent body
- **THEN** Core answers `200`

### Requirement: Error rows for answers Core gives itself
With `analytics.collectFailedRequests` on, Core SHALL write one analytics row for every error answer it gives itself on
`/openai/deployments/{id}/...`, `/openai/v1/chat/completions`, `/openai/v1/responses`, `/anthropic/v1/messages`, a deployment's
feature calls, its MCP proxy and routes: every answer with a status outside 200-299 that Core logs at WARN as
`Responding with error`. `response.status` SHALL be the status the client got.

#### Scenario: Every upstream busy
- **WHEN** a model's only upstream answers `429` with `maxRetryAttempts` 1
- **THEN** the client gets `503` and one row is written with `deployment` the model and `response.status: "503"`

#### Scenario: Origin answers 502
- **WHEN** a model's only upstream answers `502` with `maxRetryAttempts` 1
- **THEN** the client gets `502` and one row is written with `response.status: "502"`

#### Scenario: Origin answers 503
- **WHEN** a model's only upstream answers `503` with `maxRetryAttempts` 1
- **THEN** the client gets `502`, not `503`, and one row is written with `response.status: "502"`

#### Scenario: Origin answers 504
- **WHEN** a model's only upstream answers `504` with `maxRetryAttempts` 1
- **THEN** the client gets `502` and one row is written with `response.status: "502"`

#### Scenario: Two upstreams, both busy
- **WHEN** a model has two upstreams and `maxRetryAttempts: 2`, and both answer `429`
- **THEN** the origin receives two requests, the client gets `503`, and one row is written with `response.status: "503"`

#### Scenario: Last attempt busy, another upstream failed
- **WHEN** a model has two upstreams in tiers 0 and 1 and `maxRetryAttempts: 2`, the first
  answers `502` and the second answers `429`
- **THEN** the client gets `502`, because not every upstream is busy, and one row is written with `response.status: "502"`

#### Scenario: Last attempt failed after a busy one
- **WHEN** a model has two upstreams in tiers 0 and 1 and `maxRetryAttempts: 2`, the first
  answers `429` and the second answers `502`
- **THEN** the client gets `502` and one row is written with `response.status: "502"`

#### Scenario: Connection refused
- **WHEN** the model's endpoint refuses the connection
- **THEN** the client gets `502` and one row is written with `response.status: "502"`

#### Scenario: Host that does not resolve
- **WHEN** the model's endpoint names a host that does not resolve
- **THEN** the client gets `502` and one row is written with `response.status: "502"`

#### Scenario: No response headers
- **WHEN** the origin accepts the request but sends no response headers within
  `client.idleTimeout`
- **THEN** the client gets `502` and one row is written with `response.status: "502"`

#### Scenario: Rate limit
- **WHEN** a request exceeds the role's limit for the model
- **THEN** the client gets `429` and one row is written with `deployment` the model and `response.status: "429"`

#### Scenario: Rate limit of a child pass
- **WHEN** application `app` calls a model with the key Core sent it, and the request exceeds
  the role's limit for the model
- **THEN** `app` gets `429` and one row is written for the model, with `parent_deployment: "app"`

#### Scenario: Forbidden deployment
- **WHEN** the key's role is not in the model's `userRoles`
- **THEN** the client gets `403` and one row is written with `response.status: "403"`

#### Scenario: Unknown deployment
- **WHEN** a client calls an unknown deployment
- **THEN** the client gets `404` and one row is written with `response.status: "404"` and no `deployment`

#### Scenario: Wrong content type
- **WHEN** a client sends a body that is not `application/json`
- **THEN** the client gets `415` and one row is written with `response.status: "415"`

#### Scenario: Body that is not JSON
- **WHEN** a client sends a body that is not valid JSON to
  `/openai/deployments/{id}/chat/completions`
- **THEN** the client gets `400` and one row is written with `response.status: "400"`

#### Scenario: Other surfaces
- **WHEN** the only upstream of a model, or the endpoint of an application, answers `429`
  with one attempt, for a call to `/openai/deployments/{id}/...`, `/openai/v1/chat/completions`, `/openai/v1/responses` or
  `/anthropic/v1/messages`
- **THEN** the client gets `503` and one row is written for each call

#### Scenario: Decided request fails
- **WHEN** router `r1`'s decision chooses `m1`, and `m1`'s only upstream answers `502`
- **THEN** the client gets an error, the router row of `r1` is written as with the setting off, and one row is written for `m1`

#### Scenario: Decided application with an encoded name
- **WHEN** a router's decision chooses application `applications/<bucket>/My App` by its
  decoded url, and nothing listens at the application's endpoint
- **THEN** the client gets `502` and one row is written for the application, with `deployment` its encoded url
  `applications/<bucket>/My%20App`

#### Scenario: Feature call whose origin refuses the connection
- **WHEN** a client calls `/v1/deployments/{id}/tokenize` of a model whose tokenize endpoint
  refuses the connection
- **THEN** the client gets `502` and one row is written with `response.status: "502"`

#### Scenario: Feature call to an unknown deployment
- **WHEN** a client calls `/v1/deployments/{id}/tokenize` of an unknown deployment
- **THEN** the client gets `404` and one row is written with `response.status: "404"` and no `deployment`

#### Scenario: Feature call that needs no origin
- **WHEN** a client calls a feature that a model has no endpoint for and that needs none
- **THEN** the client gets `200` and one row is written, the row written with the setting off

#### Scenario: MCP call to an unknown toolset
- **WHEN** a client sends an MCP request to an unknown toolset
- **THEN** the client gets `404` and one row is written with `response.status: "404"`

#### Scenario: MCP server that cannot be reached
- **WHEN** the MCP server of a toolset refuses the connection
- **THEN** the client gets `502` or `503` and one row is written with the same `response.status`

#### Scenario: Route refused for a role
- **WHEN** a client whose role a route does not allow calls it
- **THEN** the client gets `403` and one row is written with `response.status: "403"`

#### Scenario: Route that is not found
- **WHEN** a client calls a path that no route serves
- **THEN** the client gets `404` and one row is written with `response.status: "404"`

#### Scenario: Route whose only upstream is busy
- **WHEN** a route's only upstream answers `429` with `maxRetryAttempts` 1
- **THEN** the client gets `503` and one row is written with `response.status: "503"`

#### Scenario: Origin's error relayed on these surfaces
- **WHEN** the origin of a feature call, an MCP request or a route answers `500`
- **THEN** the client gets `500` and one row is written for each, the row written with the setting off

#### Scenario: Setting off
- **WHEN** `analytics.collectFailedRequests` is `false` and any of the above happens
- **THEN** no row is written, as before

### Requirement: Error rows for a relay that breaks
With `analytics.collectFailedRequests` on, Core SHALL write one analytics row for a pass of a `Model` whose origin's answer breaks after its
headers, and for a pass of an application whose relay breaks. `response.status` SHALL be the status Core had set for the
answer, as for the row of a client that left a `Model`.

#### Scenario: Origin closes after the headers
- **WHEN** a model's origin sends `200` and the event-stream headers, then closes the
  connection with no body
- **THEN** one row is written with `response.status: "200"`, and the client gets no complete answer

#### Scenario: Origin breaks mid-stream
- **WHEN** a model's origin sends two events, then closes the connection
- **THEN** one row is written, and the client's stream ends without `[DONE]`

#### Scenario: Client leaves a model
- **WHEN** a client closes its connection while a model streams a `200` answer
- **THEN** the origin stream is read to its end and one row is written, the same row as with the setting off

#### Scenario: Application's origin breaks
- **WHEN** an application's origin breaks its stream after the headers
- **THEN** one row is written for the application

#### Scenario: Client leaves an application
- **WHEN** a client closes its connection mid-stream from an application
- **THEN** one row is written for the application, and the key Core sent the application still exists in Redis

#### Scenario: Background job
- **WHEN** the stream of a Responses request with `background: true` breaks after its job
  was recorded
- **THEN** this pass writes no row: the terminal row of a background job is written when the job ends

#### Scenario: Background request before its job is recorded
- **WHEN** the stream of a Responses request with `background: true` breaks before an event
  carried the response id, so no job was recorded
- **THEN** one row is written for the pass

#### Scenario: Setting off, the origin breaks
- **WHEN** `analytics.collectFailedRequests` is off and a model's origin breaks its stream after the headers
- **THEN** no row is written, as before

### Requirement: No error row for what Monitoring does not log
With `analytics.collectFailedRequests` on, Core SHALL NOT write an error row for a `401` or a `413`, which Core does not log at WARN,
nor for an origin's error answer that Core relays, which already has its row.

#### Scenario: Unknown key
- **WHEN** a client calls with an unknown API key
- **THEN** the client gets `401` and no row is written

#### Scenario: Body too large
- **WHEN** a client sends a body larger than `resources.maxSize`
- **THEN** the client gets `413` and no row is written

#### Scenario: Relayed origin error
- **WHEN** a model's only upstream answers `500`
- **THEN** the client gets `500` and one row is written, with `response.status: "500"`, the row written with the setting off

### Requirement: One row per pass, and the passes that keep none
Core SHALL write at most one analytics row for a pass. With `analytics.collectFailedRequests` on it SHALL NOT write an error row for the
call to an interceptor, nor for a request that asks a router in decision mode to decide, from when the router is resolved
until a candidate it chose is resolved (router-deployment "Decision failures").

#### Scenario: Relayed error of a pass served in process
- **WHEN** a client calls `/openai/v1/responses` with alias `a` of model `m`, and `m`'s origin
  answers `404` with a `text/plain` body
- **THEN** the client gets `404` and two rows are written, one for `a` and one for `m`, both with `response.status: "404"`

#### Scenario: Retry that succeeds
- **WHEN** a model has two upstreams and `maxRetryAttempts: 2`, the first answers `502` and
  the second `200`
- **THEN** one row is written, with `response.status: "200"`

#### Scenario: Interceptor fails
- **WHEN** a model has interceptor `i1`, and `i1` answers `502`
- **THEN** no row is written for the call to `i1`

#### Scenario: Router decision fails
- **WHEN** a router's decision cannot be fetched
- **THEN** the client gets `502` and no row is written

### Requirement: Root deployment in the key
Every key Core mints SHALL carry `rootDeployment`. On a root request it SHALL be the deployment or route the client
called: the router after a router's decision, and never an interceptor Core forwards to. On a child request it SHALL be
the incoming key's value. A key without a root SHALL leave the field out.

#### Scenario: Root key
- **WHEN** a client calls `POST /openai/deployments/app/chat/completions`
- **THEN** the key Core sends to `app`'s origin has `rootDeployment: "app"`

#### Scenario: Root key after a decision
- **WHEN** a user calls router `r1` and its decision chooses `gpt-4`
- **THEN** the key Core sends to `gpt-4` has `rootDeployment: "r1"`

#### Scenario: Child key
- **WHEN** `app` calls `POST /openai/deployments/gpt-4/chat/completions` with a key whose `rootDeployment` is `app`
- **THEN** the key Core sends to `gpt-4`'s origin has `rootDeployment: "app"`

#### Scenario: Interceptor key
- **WHEN** the config declares `globalInterceptors: ["i1"]` and a client calls model `m`
- **THEN** the key Core sends to `i1` has `rootDeployment: "m"`

### Requirement: Key of another chain on the Anthropic Messages route
On `POST /anthropic/v1/messages` and `POST /anthropic/v1/messages/count_tokens`, when an interceptor key's
`initialDeploymentApi` is not `anthropicMessages`, Core SHALL treat the call as a call to the deployment its body
`model` names: it SHALL start that deployment's Anthropic chain at the first interceptor, or call the deployment when
the list is empty. The key SHALL still supply the caller's permissions and accounting identity.

#### Scenario: Chat key with remaining interceptors and no Anthropic chain
- **WHEN** `m` selects `["chat-a", "chat-b"]` for chat and no Anthropic interceptors, and `chat-a` calls
  `POST /anthropic/v1/messages` with its key and body `model: m`
- **THEN** Core calls `m`'s Anthropic origin, and neither chat interceptor receives an Anthropic request

#### Scenario: Chat key with remaining interceptors and a different Anthropic chain
- **WHEN** `m` selects `["chat-a", "chat-b"]` for chat and `["messages-a", "messages-b"]` for Anthropic, and `chat-a`
  calls `POST /anthropic/v1/messages` with its key and body `model: m`
- **THEN** the call runs `messages-a`, then `messages-b`, then `m`'s Anthropic origin, each once

#### Scenario: Last chat interceptor key starts the Anthropic chain
- **WHEN** `m` selects `["chat-a", "chat-b"]` for chat and `["messages-a", "messages-b"]` for Anthropic, and `chat-b`
  calls `POST /anthropic/v1/messages` with its key and body `model: m`
- **THEN** the call starts at `messages-a`, then runs `messages-b`, then `m`'s Anthropic origin, each once

#### Scenario: Last chat interceptor key with no Anthropic chain
- **WHEN** `m` selects `["chat-a", "chat-b"]` for chat and no Anthropic interceptors, and `chat-b` calls
  `POST /anthropic/v1/messages` with its key and body `model: m`
- **THEN** Core calls `m`'s Anthropic origin once and starts no interceptor chain

#### Scenario: Chat key on token counting starts the Anthropic chain
- **WHEN** `m` selects `["chat-a", "chat-b"]` for chat and `["messages-a", "messages-b"]` for Anthropic, and `chat-a`
  calls `POST /anthropic/v1/messages/count_tokens` with its key and body `model: m`
- **THEN** the call runs `messages-a`, then `messages-b`, then `m`'s origin on `/anthropic/v1/messages/count_tokens`,
  each once

### Requirement: Decoded chain target on the Anthropic Messages route
Core SHALL store the target deployment of an Anthropic interceptor chain in decoded form, so the chain of an
application whose URL has escaped characters goes on along the chain like any other.

#### Scenario: Escaped application target continues the chain
- **WHEN** application `applications/public/guarded app`, stored under an escaped URL, has Anthropic interceptors
  `["i1", "i2"]`, and the client calls it directly or a router selects it
- **THEN** both interceptors receive `X-DIAL-DEPLOYMENT-ID: applications/public/guarded app`, their keys store that
  decoded `initialDeployment`, and forwarding callbacks reach `i1`, `i2` and the application once each

### Requirement: Cache writes per TTL in the analytics row
When the usage of a `Model` pass that answered 200 splits its cache writes by TTL, its analytics row SHALL carry `token_usage.prompt_tokens_details.cache_write_tokens_by_ttl`, an object of raw TTL label to tokens, after `cache_write_tokens`. It SHALL be the split pricing applies to `cacheWrite`: longest TTL first, each bucket cut to the remaining cache-write total, with empty buckets omitted. The row SHALL omit the split when no bucket survives.

#### Scenario: Two TTLs
- **WHEN** a Messages call to model `m` answers 200 with `usage` `{"input_tokens": 10, "output_tokens": 5,
  "cache_creation_input_tokens": 500, "cache_creation": {"ephemeral_5m_input_tokens": 200,
  "ephemeral_1h_input_tokens": 300}}`
- **THEN** the row has `token_usage.prompt_tokens_details` `{"cached_tokens": 0, "cache_write_tokens": 500,
  "cache_write_tokens_by_ttl": {"1h": 300, "5m": 200}}`
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testTwoTtlsOnModelWithoutPricing`

#### Scenario: Streamed call
- **WHEN** a streamed Messages call to model `m` reports `cache_creation_input_tokens: 200` and
  `cache_creation: {"ephemeral_5m_input_tokens": 200}` in `message_start`
- **THEN** the row has `cache_write_tokens_by_ttl` `{"5m": 200}`
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testStreamedCall`

#### Scenario: Buckets above the total
- **WHEN** a Messages call reports `cache_creation_input_tokens: 400` and `cache_creation` with
  `ephemeral_1h_input_tokens: 300` and `ephemeral_5m_input_tokens: 300`
- **THEN** the row has `cache_write_tokens_by_ttl` `{"1h": 300, "5m": 100}`
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testBucketsAboveTotal`

#### Scenario: Model without pricing
- **WHEN** model `m` has no `pricing` and a Messages call to it reports `cache_creation_input_tokens: 500` and
  `cache_creation` with `ephemeral_1h_input_tokens: 300` and `ephemeral_5m_input_tokens: 200`
- **THEN** the row has `cache_write_tokens_by_ttl` `{"1h": 300, "5m": 200}`
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testTwoTtlsOnModelWithoutPricing`

#### Scenario: No split reported
- **WHEN** a chat completion to model `m` answers 200 with `usage.prompt_tokens_details` `{"cached_tokens": 0,
  "cache_write_tokens": 100}` and no `custom_fields.upstream_usage`
- **THEN** the row has `cache_write_tokens: 100` and no `cache_write_tokens_by_ttl`
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testChatWithoutSplit`

### Requirement: Cache-write TTL discovery
Core SHALL discover `ephemeral_<ttl>_input_tokens` in Anthropic Messages `usage.cache_creation` and `ttl_<ttl>_tokens` in OpenAI Responses `usage.input_tokens_details.cache_write_tokens_details`. Native Chat Completions SHALL have no TTL split. If `custom_fields.upstream_usage` is present, its interface and usage SHALL be authoritative; Core SHALL NOT fall back to native buckets.

#### Scenario: Responses prices two lifetimes
- **WHEN** a Responses model has prompt rate `1`, cache-write rate `2.5` for `ttl == "12h"` and `1.25` otherwise,
  and answers 200 with `input_tokens: 7000`, `input_tokens_details.cache_write_tokens: 7000` and
  `cache_write_tokens_details: {"ttl_30m_tokens": 3000, "ttl_12h_tokens": 4000}`
- **THEN** its analytics row has split `{"12h": 4000, "30m": 3000}` and cost `13750`, and the same cost is charged
  to the applicable spending counters
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testResponsesTwoTtlsPriceAndAnalytics`

#### Scenario: Streamed Responses split
- **WHEN** a streamed Responses call's `response.completed` reports the same usage as Responses prices two lifetimes
- **THEN** the model row has the same split and cost as that scenario, and spending counters are charged `13750`
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testStreamedResponsesTwoTtls`

#### Scenario: New Anthropic lifetime
- **WHEN** a Messages call reports `cache_creation_input_tokens: 300` and `cache_creation` with
  `ephemeral_24h_input_tokens: 200` and `ephemeral_5m_input_tokens: 100`
- **THEN** the row has split `{"24h": 200, "5m": 100}` and each bucket is charged at the rate its own raw TTL selects
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testNewAnthropicTtl`

#### Scenario: Translated usage is authoritative
- **WHEN** a chat completion to a model answers with native `cache_write_tokens: 300` and
  `custom_fields.upstream_usage` naming `openaiResponses`, whose `usage.input_tokens_details` has
  `cache_write_tokens: 300` and `cache_write_tokens_details: {"ttl_12h_tokens": 200, "ttl_30m_tokens": 100}`
- **THEN** the row has split `{"12h": 200, "30m": 100}` and pricing uses that same split
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testTranslatedResponsesUsage`

#### Scenario: Streamed Messages translated upstream
- **WHEN** a streamed Messages call carries `custom_fields.upstream_usage` on `message_start.message`, naming
  `openaiResponses` and reporting `cache_write_tokens: 300` with `ttl_12h_tokens: 300`
- **THEN** the row and pricing use the `12h` bucket of `300`, even if native Messages usage has no cache-write split
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testStreamedMessagesTranslatedResponses`

### Requirement: Cache-write bucket counts
Core SHALL truncate numeric bucket counts toward zero, cap them at the signed 64-bit maximum and ignore nonpositive results, nonnumeric counts, unrelated fields and non-object split containers.

#### Scenario: Oversized bucket is trimmed to the total
- **WHEN** a Responses call has a cache-write total of `100` and `ttl_12h_tokens` is
  `9223372036854775808` or `18446744073709551617`
- **THEN** the row has split `{"12h": 100}` and all 100 writes are charged at the `12h` rate
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testOversizedBucketIsTrimmedBeforePricing`

#### Scenario: Uncovered writes and ignored fields
- **WHEN** a Responses call reports cache-write total `500`, a `ttl_30m_tokens` bucket of `200`, a zero bucket,
  a nonnumeric bucket and an unrelated field
- **THEN** the row has split `{"30m": 200}` and the other `300` writes are priced with unresolved `ttl`
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testUncoveredWritesAndIgnoredFields`

### Requirement: Cache-write TTL ordering and pricing
Buckets with ASCII digits followed by lowercase `s`, `m`, `h` or `d` SHALL be ordered by duration descending, then by raw label ascending for equal durations. Other labels SHALL follow in raw-label order. Core SHALL use raw labels for rate selection and analytics, without normalization. Writes not covered by the buckets SHALL be priced with unresolved `ttl`.

#### Scenario: Duration ordering determines trimming
- **WHEN** a Responses call has a cache-write total of `250` and buckets `ttl_30m_tokens: 100`,
  `ttl_12h_tokens: 100`, `ttl_2d_tokens: 100`, and `ttl_bad_tokens: 100`
- **THEN** the row has split `{"2d": 100, "12h": 100, "30m": 50}` and pricing uses those same counts
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testDurationOrderAndTrimming`

#### Scenario: Raw equal and malformed labels
- **WHEN** a Responses call has a cache-write total of `400` and buckets `ttl_1h_tokens: 100`,
  `ttl_60m_tokens: 100`, `ttl_bad_tokens: 100` and `ttl_z_tokens: 100`, and its pricing tests `ttl == "1h"`
- **THEN** the row orders its split `{"1h": 100, "60m": 100, "bad": 100, "z": 100}` and only `1h` selects
  the matching branch
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testRawLabelsAndMalformedDurations`

### Requirement: Cache-write total in analytics
The cache-write total used for pricing SHALL be the active usage's numeric counter, or the parsed answer's `cache_write_tokens` otherwise. If parsed prompt-token details exist or the total is positive, the analytics row SHALL carry that total even when parsed usage differs. If parsed details are absent and the total is positive, the row SHALL include them with `cached_tokens: 0`. This SHALL NOT change client statistics or prompt/completion total selection.

#### Scenario: Translated usage without a split
- **WHEN** a Responses answer has a native TTL split and `custom_fields.upstream_usage` naming an interface whose
  usage has no split
- **THEN** the row has no TTL split and all cache writes are priced with unresolved `ttl`
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testTranslatedUsageWithoutSplit`

#### Scenario: Translated writes absent from parsed usage
- **WHEN** a chat completion answers with `custom_fields.upstream_usage` naming `openaiResponses`, with upstream
  `cache_write_tokens: 300` and `ttl_12h_tokens: 300`, followed by top-level usage with no prompt-token details
- **THEN** pricing uses the 300-token `12h` bucket, and the row has `cached_tokens: 0`, `cache_write_tokens: 300` and
  `cache_write_tokens_by_ttl: {"12h": 300}`
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testTranslatedWritesMissingFromNativeUsage`

### Requirement: Background Responses cache-write accounting
For a background Responses `Model` job with nonempty parsed usage, Core SHALL report cache writes as for a foreground call and, when configured, apply pricing, whether completion is detected by polling or a client operation. If parsed usage is absent or empty, Core SHALL neither charge the job nor derive a TTL split solely from upstream usage.

#### Scenario: Background Responses terminal row
- **WHEN** a background Responses model job completes by polling or client operation and its terminal body reports
  the usage in Responses prices two lifetimes
- **THEN** its terminal model row has split `{"12h": 4000, "30m": 3000}` and cost `13750`, and the same cost is
  charged to the applicable spending counters
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testBackgroundResponsesTwoTtls` (polling),
  `CacheWriteTtlClientCompletionApiTest.testClientCompletion` (client operation)

#### Scenario: Background model without pricing
- **WHEN** a background Responses model without pricing completes with a cache-write total of `300` and a
  `ttl_30m_tokens` bucket of `300`
- **THEN** its terminal row has split `{"30m": 300}` and no cost
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testBackgroundWithoutPricing`

#### Scenario: Background model without parsed usage
- **WHEN** a background Responses model job completes with absent or empty native usage and an upstream usage that
  reports a cache-write split
- **THEN** its terminal row has no TTL split or cost, and Core does not charge the job
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testBackgroundWithoutParsedUsage`

### Requirement: Cache writes per TTL stay out of the client's statistics
A client's `statistics.usage_per_model` SHALL carry no `cache_write_tokens_by_ttl`.

#### Scenario: Not in the client's statistics
- **WHEN** application `app` calls model `m` with a Messages request that reports `cache_creation` with
  `ephemeral_5m_input_tokens: 200`, and `app` answers the client
- **THEN** the client's `statistics.usage_per_model` entry for `m` has no `cache_write_tokens_by_ttl`

### Requirement: Rates in the analytics row
When Core prices a `Model` pass's call per token (`pricing.unit` `token`) at a positive cost, the row SHALL carry
`token_usage.rates` right after `deployment_price`: the rate per token the price applied to each kind of token, as JSON
numbers in plain notation. Its members are `prompt` (prompt tokens with no cache read or write), `completion`,
`cache_read`, `cache_write` (cache writes no TTL bucket covers) and `cache_write_by_ttl` (TTL to rate).

#### Scenario: Above a prompt-tokens threshold
- **WHEN** model `m` has `pricing` `{"unit": "token", "prompt": {"test": {"field": "promptTokens", "operator": ">",
  "value": 200000}, "ifTrue": "0.000006", "ifFalse": "0.000003"}, "completion": {"test": {"field": "promptTokens",
  "operator": ">", "value": 200000}, "ifTrue": "0.0000225", "ifFalse": "0.000015"}, "cacheRead": "0.0000003"}` and a
  chat completion to `m` answers 200 with `usage` `{"prompt_tokens": 250000, "completion_tokens": 1000,
  "total_tokens": 251000}`
- **THEN** the row has `token_usage.deployment_price` `1.5225`, followed by `rates` `{"prompt": 0.000006,
  "completion": 0.0000225, "cache_read": 0.0000003}`

#### Scenario: Below the threshold
- **WHEN** a chat completion to model `m` above answers 200 with `usage` `{"prompt_tokens": 1000,
  "completion_tokens": 100, "total_tokens": 1100}`
- **THEN** the row has `token_usage.deployment_price` `0.0045` and `rates` `{"prompt": 0.000003, "completion":
  0.000015, "cache_read": 0.0000003}`

#### Scenario: Cache writes per TTL
- **WHEN** model `c` has `pricing` `{"unit": "token", "prompt": "0.000003", "completion": "0.000015", "cacheRead":
  "0.0000003", "cacheWrite": {"test": {"field": "ttl", "operator": "==", "value": "1h"}, "ifTrue": "0.000006",
  "ifFalse": "0.00000375"}}` and a Messages call to `c` answers 200 with `usage` `{"input_tokens": 10,
  "output_tokens": 5, "cache_creation_input_tokens": 500, "cache_creation": {"ephemeral_5m_input_tokens": 200,
  "ephemeral_1h_input_tokens": 300}}`
- **THEN** the row has `rates` `{"prompt": 0.000003, "completion": 0.000015, "cache_read": 0.0000003,
  "cache_write_by_ttl": {"1h": 0.000006, "5m": 0.00000375}}`

#### Scenario: Cache writes no bucket covers
- **WHEN** a Messages call to model `c` above answers 200 with `usage` reporting `cache_creation_input_tokens: 400`
  and `cache_creation` `{"ephemeral_1h_input_tokens": 300}`
- **THEN** the row has `rates.cache_write_by_ttl` `{"1h": 0.000006}` and `rates.cache_write` `0.00000375`

#### Scenario: Background job
- **WHEN** a background Responses job on model `m` above ends with `usage` `{"input_tokens": 1000,
  "output_tokens": 100, "total_tokens": 1100}`
- **THEN** the row Core writes when the job ends has `rates` `{"prompt": 0.000003, "completion": 0.000015,
  "cache_read": 0.0000003}`

### Requirement: Which rates the row carries
`rates.prompt`, `rates.completion` and `rates.cache_read` SHALL be present whenever the pricing has a rate for them,
even for zero tokens. `rates.cache_write` and `rates.cache_write_by_ttl` SHALL be present only for tokens they priced.
Each rate SHALL be the one in effect: a cache rate is the prompt rate when `cacheRead` or `cacheWrite` is unset, or when
its decision tree ends at a branch left out.

#### Scenario: Cache rates default to the prompt rate
- **WHEN** model `m2` has `pricing` `{"unit": "token", "prompt": "0.000001", "completion": "0.000002"}` and a chat
  completion to `m2` answers 200 with `usage` `{"prompt_tokens": 100, "completion_tokens": 10, "total_tokens": 110,
  "prompt_tokens_details": {"cached_tokens": 40, "cache_write_tokens": 20}}`
- **THEN** the row has `token_usage.deployment_price` `0.00012` and `rates` `{"prompt": 0.000001, "completion":
  0.000002, "cache_read": 0.000001, "cache_write": 0.000001}`

#### Scenario: Cache-read tree without the branch taken
- **WHEN** model `m4` has `pricing` `{"unit": "token", "prompt": "0.000003", "cacheRead": {"test": {"field":
  "promptTokens", "operator": ">", "value": 200000}, "ifTrue": "0.0000006"}}` and a chat completion to `m4` answers 200
  with `usage` `{"prompt_tokens": 1000, "completion_tokens": 100, "total_tokens": 1100}`
- **THEN** the row has `rates` `{"prompt": 0.000003, "cache_read": 0.000003}`

#### Scenario: Every cache write in a TTL bucket
- **WHEN** the Messages call of scenario "Cache writes per TTL" answers
- **THEN** its `rates` has no `cache_write`

### Requirement: No rates without Core's price per token
A row that Core did not price per token at a positive cost SHALL carry no `token_usage.rates`: the row of a model
without `pricing`, of a model priced per character, of a call whose cost is zero, and of an application, alias or
router. `rates` in an upstream's `usage` SHALL be ignored. A client's `statistics.usage_per_model` SHALL carry no
`rates`.

#### Scenario: Model without pricing
- **WHEN** model `m3` has no `pricing` and a chat completion to `m3` answers 200 with `usage` `{"prompt_tokens": 10,
  "completion_tokens": 5, "total_tokens": 15}`
- **THEN** the row has no `token_usage.rates`

#### Scenario: Upstream reports a cost and rates
- **WHEN** a chat completion to model `m3` above answers 200 with `usage` `{"prompt_tokens": 10, "completion_tokens": 5,
  "total_tokens": 15, "cost": 0.5, "rates": {"prompt": 9}}`
- **THEN** the row has `token_usage.deployment_price` `0.5` and no `token_usage.rates`

#### Scenario: Zero cost
- **WHEN** a chat completion to model `m2` above answers 200 with `usage` `{"prompt_tokens": 0, "completion_tokens": 0,
  "total_tokens": 0}`
- **THEN** the row has no `token_usage.deployment_price` and no `token_usage.rates`

#### Scenario: Model priced per character
- **WHEN** model `pc` has `pricing` `{"unit": "char_without_whitespace", "prompt": "0.0001", "completion": "0.0002"}`
  and a chat completion to `pc` answers 200
- **THEN** the row has `token_usage.deployment_price` and no `token_usage.rates`

#### Scenario: Application row and the client's statistics
- **WHEN** application `app` calls model `m` above with a chat completion whose `usage` is `{"prompt_tokens": 1000,
  "completion_tokens": 100, "total_tokens": 1100}`, and `app` answers the client
- **THEN** the `m` row has `rates`, the `app` row has `token_usage.price` `0.0045` and no `rates`, and the client's
  `statistics.usage_per_model` entry for `m` has no `rates`
