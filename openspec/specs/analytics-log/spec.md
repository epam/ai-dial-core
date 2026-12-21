# analytics-log Specification

## Purpose
What Core writes to the analytics log for a pass: which parts of the request and response a row carries, and when
Core leaves the bodies out. Which passes write a row, and the usage and trace fields in it, belong to
`app-to-model-accounting` and the capabilities that own those passes.

## Requirements

### Requirement: Bodies in the analytics row
Core SHALL write the request body as `request.body`, the response body as `response.body` (a body over 4 MiB cut
there, ending in `>>`) and a streamed response it assembled as `assembled_response`, except for a secured caller (see
"Secured callers"), while the log writer is behind, in an alias pass's row, and in the rows "Secured deployments"
names, which have none of the three.

#### Scenario: Key not secured
- **WHEN** a pass with a key that is not `secured`, whose caller matches no `analytics.securedSubject` rule, writes its
  row, and no deployment of its trace has `analyticsSecured: true`
- **THEN** the row has `request.body` and `response.body` with the bodies of that pass

#### Scenario: Secured key
- **WHEN** a pass with a `secured` key writes its row
- **THEN** the row has no `request.body`, `response.body` or `assembled_response`, and has every other field

#### Scenario: Call from an origin plugin
- **WHEN** plugin `p1` serving application `app` calls model `m` with a key that is not `secured`, whose caller matches
  no `analytics.securedSubject` rule, neither `app` nor `m` has `analyticsSecured: true`, and both passes write their
  rows
- **THEN** `app`'s row and `m`'s row each have their `request.body` and `response.body`

### Requirement: A limit on bodies waiting to be logged by default
When `analytics.maxPendingBodyHeapPercent` (env `aidial.analytics.maxPendingBodyHeapPercent`) is absent, Core SHALL
take it as `10`. When it is 0 or below, Core SHALL keep the bodies of every row that "Bodies in the analytics row" says
carries them, whatever the backlog.

#### Scenario: Setting absent
- **WHEN** the JVM's maximum heap is 10,000 bytes, Core runs without `analytics.maxPendingBodyHeapPercent` (a limit of
  1,000 bytes), a row with a 2,000-byte request body is waiting to be written, and another pass writes its row
- **THEN** that row has no `request.body`, `response.body` or `assembled_response`

#### Scenario: Value 0 or below
- **WHEN** Core runs with `analytics.maxPendingBodyHeapPercent` `0` or `-1`, a row with a 2,000-byte request body is
  waiting to be written, and another pass writes its row
- **THEN** that row has its `request.body` and `response.body`

### Requirement: Rows without bodies while the log writer is behind
When `analytics.maxPendingBodyHeapPercent` is positive, Core SHALL take that percent of the JVM's maximum heap as the
limit on the bodies held by rows waiting to be written. While the held bodies reach the limit, Core SHALL write each
new row without `request.body`, `response.body` and `assembled_response`, with every other field, and SHALL NOT drop
the row. Once the held bodies fall below the limit, new rows SHALL carry their bodies again.

#### Scenario: Writer behind
- **WHEN** the JVM's maximum heap is 10,000 bytes, `analytics.maxPendingBodyHeapPercent` is 10 (a limit of 1,000
  bytes), a row with a 2,000-byte request body is waiting to be written, and another pass writes its row
- **THEN** that row has no `request.body`, `response.body` or `assembled_response`, and has its `deployment`,
  `token_usage`, `trace` and `response.status`

#### Scenario: Nothing waiting
- **WHEN** the JVM's maximum heap is 10,000 bytes, `analytics.maxPendingBodyHeapPercent` is 10 (a limit of 1,000
  bytes), no row is waiting, and a pass with a 2,000-byte request body writes its row
- **THEN** the row has `request.body` with that body

#### Scenario: Writer caught up
- **WHEN** the JVM's maximum heap is 10,000 bytes, `analytics.maxPendingBodyHeapPercent` is 10 (a limit of 1,000
  bytes), rows were written without bodies, and the rows waiting since then have been written
- **THEN** the next row has its `request.body` and `response.body` again

#### Scenario: Larger heap
- **WHEN** the JVM's maximum heap is 40,000 bytes, `analytics.maxPendingBodyHeapPercent` is 10 (a limit of 4,000
  bytes), a row with a 2,000-byte request body is waiting to be written, and another pass writes its row
- **THEN** that row has its `request.body` and `response.body`

### Requirement: Rows without bodies for an alias pass
Core SHALL write the row of an alias pass without `request.body`, `response.body` and `assembled_response`, and with
every other field, whatever the key, the interface and whether the target pass runs in process. The row of the
alias's target pass SHALL carry its bodies as "Bodies in the analytics row" says; a target pass that refuses the call
before its origin is logged as on a direct call.

#### Scenario: Messages through an alias
- **WHEN** a caller with a key that is not `secured` sends `/anthropic/v1/messages` with `model: multi-alias`, and
  both passes write their rows
- **THEN** the alias's row has no `request.body`, `response.body` or `assembled_response` and has its `deployment`
  and `trace`, and the target's row has `request.body` with `model` set to the target name and `response.body`

#### Scenario: Streamed chat completion through an alias
- **WHEN** a caller with a key that is not `secured` sends a streamed chat completion to `assistant`
- **THEN** the alias's row has no `assembled_response`, and the row of `gpt-4-internal` has its `assembled_response`

### Requirement: Spending limits in the analytics row
When Core checks the limits of a call to a model by a JWT caller, or by an API key that budgets check, it SHALL
write, in that model's row, right after
`project`, a `spending_limits` object with `mode` (`off`, `shadow` or `enforce`). In `shadow` and `enforce` it SHALL
also carry `cost_object` (the cost object the call is charged to) and `outcome`: `paid` when a budget pays,
`no_budget` when the check refuses with a 403 code, or `exhausted` when the budget that would pay, or a cap, is used up.

#### Scenario: Enforce mode
- **WHEN** `spendingLimits.mode` is `enforce`, a caller whose token carries project `projA` has one budget, policy
  `projA-a1` assigned at `projA/a1`, and sends a Messages request to model `claude-spend`
- **THEN** the model's row has `spending_limits` with `mode` `enforce`, `cost_object` `projA` and `outcome` `paid`

#### Scenario: Shadow mode
- **WHEN** `spendingLimits.mode` is `shadow` and the same caller sends the same request
- **THEN** the model's row has `spending_limits` with `mode` `shadow`, `cost_object` `projA` and `outcome` `paid`

#### Scenario: Spending limits off
- **WHEN** `spendingLimits.mode` is `off` and a caller with a budget assignment calls the model
- **THEN** the row has `spending_limits` with `mode` `off` and no other key

#### Scenario: No budget in shadow mode
- **WHEN** `spendingLimits.mode` is `shadow` and a caller whose token has no project claim has no budget
- **THEN** the call succeeds and its row has `spending_limits` with `cost_object` `ORG` and `outcome` `no_budget`,
  while `project.id` is empty

#### Scenario: Indicated budget not covering in shadow mode
- **WHEN** `spendingLimits.mode` is `shadow` and a caller indicates a budget that does not cover the model they call
- **THEN** the call succeeds and its row has `spending_limits` with `outcome` `no_budget`

#### Scenario: Every budget used up in shadow mode
- **WHEN** `spendingLimits.mode` is `shadow` and the caller's only budget is used up
- **THEN** the call succeeds and its row has `spending_limits` with `outcome` `exhausted`

#### Scenario: Every budget used up in enforce mode
- **WHEN** `spendingLimits.mode` is `enforce` and the caller's only budget is used up
- **THEN** Core refuses the call with 429, and the model's row has `spending_limits` with `outcome` `exhausted`

#### Scenario: Key paid by its bound budget
- **WHEN** `spendingLimits.mode` is `enforce` and key `keys/platform/imf-app`, bound to policy `IMF/apps` in `IMF`,
  calls the model
- **THEN** the model's row has `spending_limits` with `cost_object` `IMF`, `outcome` `paid`, `policy` `IMF/apps` and
  `assignment` `IMF/key:imf-app`, and `cost_object` with `source` `key`

### Requirement: Budget in the analytics row
When a budget pays for the call, its `spending_limits` object SHALL also name that budget, the one charged with
the call's cost: `policy` (the policy path, as `budgets[].policy` of `GET /v1/user/limits` has it) and
`assignment` (the assignment path, absent for a policy that applies by itself).

#### Scenario: Assigned budget
- **WHEN** a caller whose token carries project `projA` has one budget, policy `projA-a1` assigned at `projA/a1`,
  and calls the model
- **THEN** the row's `spending_limits` has `policy` `projA-a1` and `assignment` `projA/a1`

#### Scenario: Fall-through to the next budget
- **WHEN** the caller's first budget `projA/a1` is used up and the second `projA/a2` has room
- **THEN** the row's `spending_limits` has `outcome` `paid`, `assignment` `projA/a2` and `policy` `projA-a2`

#### Scenario: Token without a project claim
- **WHEN** a caller whose token has no project claim has a budget assigned at `ORG/o1`
- **THEN** the row's `spending_limits` has `cost_object` `ORG` and `assignment` `ORG/o1`, while `project.id` is empty

#### Scenario: Policy that applies by itself
- **WHEN** a caller is charged to the policy `ORG/personal`, which names the caller's subject and cost object `ORG`
  and has no assignment
- **THEN** the row's `spending_limits` has `cost_object` `ORG` and `policy` `ORG/personal`, and no `assignment`

### Requirement: Rows without spending limits
Core SHALL NOT write `spending_limits` in the row of an API key caller whose call budgets do not check, of a pass
whose limits Core does not check, of a deployment that is not a model (including the router row of a decided
request), or that Core writes from a background Responses job's record when the job ends.

#### Scenario: API key caller
- **WHEN** `spendingLimits.mode` is `off` and an API key calls the model
- **THEN** the row has no `spending_limits`

#### Scenario: Application calling a model
- **WHEN** a caller with budget `projA/a1` calls application `app-chain`, which calls model `gpt-spend` with its
  per-request key
- **THEN** the model's row has `spending_limits` with `outcome` `paid` and `assignment` `projA/a1`, and the
  application's row has no `spending_limits`

#### Scenario: Router row
- **WHEN** the serving row of a decided request has `spending_limits` and Core builds the router's row from it
- **THEN** the router's row has no `spending_limits`

#### Scenario: Candidate after a failed model
- **WHEN** a token caller's decided request goes to model `m1`, whose limits Core checks, `m1` fails, and the
  router's next candidate, application `app`, serves the request
- **THEN** `app`'s row has no `spending_limits`

#### Scenario: Background job row
- **WHEN** a background Responses job ends and Core writes its row from the job record
- **THEN** the row has no `spending_limits`

### Requirement: Cost object in the analytics row
Every analytics row SHALL carry a `cost_object` object with `id`, the cost object of the caller that started the
chain, and `source`: `claim`, `key`, `header` (named by the root request's budget headers where the provider sets no
`costObjectPath`) or `default`. It SHALL follow `spending_limits`, or `project` when the row has none; both stay as
they are. A background Responses job's row SHALL carry the cost object of the request that started the job.

#### Scenario: API-key caller
- **WHEN** a client with API key `proxyKey1` (project `EPM-RTC-GPT`) sends a chat completion
- **THEN** the row has `project.id` `EPM-RTC-GPT` and `cost_object` with `id` `EPM-RTC-GPT` and `source` `key`

#### Scenario: Token with a project
- **WHEN** `spendingLimits.mode` is `enforce` and a caller whose token carries project `projA` has one budget and sends
  a Messages request to a model
- **THEN** the model's row has `spending_limits` right after `project`, then `cost_object` with `id` `projA` and
  `source` `claim`

#### Scenario: Token without a project
- **WHEN** a caller whose token has no project claim sends a request
- **THEN** the row has `cost_object` with `id` `ORG` and `source` `default`, while `project.id` is empty

#### Scenario: Cost object from the header
- **WHEN** the provider sets no `costObjectPath` and a caller sends `X-DIAL-COST-OBJECT: IMF` with a chat completion
  to a model
- **THEN** the row has `cost_object` with `id` `IMF` and `source` `header`, and `spending_limits.cost_object` `IMF`

### Requirement: Error rows are on by default
Core SHALL write the rows of "Error rows for answers Core gives itself" and "Error rows for a relay that breaks" unless
`analytics.collectFailedRequests` (env `aidial.analytics.collectFailedRequests`) is `false`. Absent, it SHALL be `true`. With it off, every row SHALL be
what Core writes without this setting.

#### Scenario: Setting absent
- **WHEN** Core runs without `analytics.collectFailedRequests` and a model's only upstream answers `429` with `maxRetryAttempts: 1`
- **THEN** the client gets `503` and one row is written, with `response.status: "503"`

#### Scenario: Setting off
- **WHEN** `analytics.collectFailedRequests` is `false` and a model's only upstream answers `429` with `maxRetryAttempts: 1`
- **THEN** the client gets `503` and no row is written

#### Scenario: Setting off, a successful pass
- **WHEN** `analytics.collectFailedRequests` is `false` and a model answers `200`
- **THEN** the row is the row Core writes without the setting

### Requirement: Error rows use the fields of any row
A row of "Error rows for answers Core gives itself" or "Error rows for a relay that breaks" SHALL have the fields every row has and
no field that other rows lack. A row of an answer Core gave itself SHALL have no `token_usage`, and no `request.body` or
`response.body`, as for a `secured` key, unless its status is `400`, `422` or `500` and spending limits did not refuse the call;
then `response.body` SHALL be empty. A broken relay's row SHALL keep its `request.body`.

#### Scenario: Refusal
- **WHEN** a key that is not `secured` is refused with `403` on
  `/openai/deployments/{id}/chat/completions`
- **THEN** the row has `response.status: "403"` and `trace`, and has no `request.body`, `response.body`,
  `token_usage` or `error` member

#### Scenario: Upstreams used up
- **WHEN** a model's only upstream answers `503` with `maxRetryAttempts` 1
- **THEN** the client gets `502` and its row has no `request.body` or `response.body`

#### Scenario: Body that is not JSON
- **WHEN** a client sends a body that is not valid JSON to
  `/openai/deployments/{id}/chat/completions`
- **THEN** the client gets `400` and its row has the `request.body` field and an empty `response.body`

#### Scenario: Body that is not JSON on a surface that parses while it reads
- **WHEN** a client sends a body that is not valid JSON to `/openai/v1/chat/completions`
- **THEN** the client gets `422` and its row has the `request.body` field and an empty `response.body`

#### Scenario: Spending-limit refusal on Responses
- **WHEN** `spendingLimits.mode` is `enforce`, a caller has no budget, and it calls
  `/openai/v1/responses`
- **THEN** the client gets `400` and its row has no `request.body` or `response.body`

#### Scenario: Successful pass with the setting on
- **WHEN** a model answers `200`
- **THEN** the row is the row written with the setting off

### Requirement: Upstream in the analytics row
When Core chose an entry of a model's `upstreams` for the last attempt of a pass and that entry has a non-blank `id`,
the row SHALL carry `response.upstream_id` with that `id`, after `response.upstream_uri`, or after `response.status`
when there is no `upstream_uri`. The row SHALL carry no `upstream_id` when the `id` is missing or blank, or the
deployment has no `upstreams`. `response.upstream_uri` SHALL stay the upstream's `endpoint`.

#### Scenario: Upstreams told apart only by id
- **WHEN** model `m` has `maxRetryAttempts: 2` and two upstreams without `endpoint`, `{id: a, tier: 0, extraData:
  {"region": "r1"}}` and `{id: b, tier: 1, extraData: {"region": "r2"}}`, and a chat completion to `m` gets 503 from
  the attempt with region `r1` and 200 from the attempt with region `r2`
- **THEN** the row has `response.upstream_id` `b` and no `response.upstream_uri`

#### Scenario: Upstream with an endpoint and an id
- **WHEN** a row is written for a pass to which Core chose the entry `{endpoint: http://up-a/v1, id: a}` of a model's
  `upstreams`
- **THEN** the row has `"response":{"status":"200","upstream_uri":"http://up-a/v1","upstream_id":"a",...}`

#### Scenario: Upstream with an endpoint and no id
- **WHEN** model `m` has one upstream `{endpoint: http://up-a/v1}` and a chat completion to `m` answers 200
- **THEN** the row has `response.upstream_uri` `http://up-a/v1` and no `response.upstream_id`

#### Scenario: Upstream without an id
- **WHEN** model `m` has one upstream `{extraData: {"region": "r1"}}` with no `endpoint` and no `id`, or one with
  `id: ""`, and a chat completion to `m` answers 200
- **THEN** the row has no `response.upstream_id`

#### Scenario: Model without upstreams
- **WHEN** model `m` has `endpoint` `http://m/chat` and no `upstreams`, and a chat completion to `m` answers 200
- **THEN** the row has `response.upstream_uri` `http://m/chat` and no `response.upstream_id`

#### Scenario: Router row
- **WHEN** the serving row of a decided request has `response.upstream_id` `a` and Core builds the router's row from it
- **THEN** the router's row has no `response.upstream_id`

### Requirement: Upstream of translator and feature passes
A pass Core sends to a translator SHALL carry the `upstream_id` of the upstream Core chose for it, by the rule above,
although that upstream does not answer it: the translator calls Core back, and the row of that call back names the
upstream that answered. A `rate`, `tokenize`, `truncate_prompt` or `configuration` call to a model SHALL carry
neither `upstream_id` nor `upstream_uri`; a Messages `count_tokens` call names its upstream as a generation pass does.

#### Scenario: Pass sent to a translator
- **WHEN** model `m` has one upstream `{id: a, ...}` and serves `anthropicMessages` in `translator` mode, and the
  translator answers a Messages request to `m` with 200
- **THEN** the row of the Messages pass has `response.upstream_id` `a`

#### Scenario: Feature call
- **WHEN** model `m` has one upstream `{endpoint: http://up-a/v1, id: a}` and a `tokenizeEndpoint`, and a tokenize
  call to `m` answers 200
- **THEN** the row has neither `response.upstream_id` nor `response.upstream_uri`

### Requirement: Upstream in a background job row
A background Responses job's row SHALL carry the `upstream_id` of the request that started the job, by the rule of
"Upstream in the analytics row" applied when the job started.

#### Scenario: Job on a model upstream
- **WHEN** a background Responses job on model `m` starts on upstream `{id: a, ...}` and ends
- **THEN** the row Core writes from the job record has `response.upstream_id` `a`

#### Scenario: Job on a deployment without upstreams
- **WHEN** a background Responses job on a deployment without `upstreams` ends
- **THEN** the row Core writes from the job record has no `response.upstream_id`

### Requirement: Root deployment in the analytics row
An analytics row SHALL carry `root_deployment`, after `deployment` and `parent_deployment`, before `execution_path`: the
deployment or route the client called in the request that started the chain. All rows of one request SHALL carry the
same value, the calls an interceptor makes, the calls below them and a background Responses job's row included. A row
SHALL have none when Core answers a client's own call before it resolves the deployment or route, or when its call's
key has no root.

#### Scenario: Direct call
- **WHEN** a client calls model `m`
- **THEN** the row has `deployment` `m`, no `parent_deployment`, and `root_deployment` `m`

#### Scenario: Application calling a model
- **WHEN** a client calls application `app` and `app` calls model `gpt-4` with the key Core sent it
- **THEN** both rows have `root_deployment` `app`

#### Scenario: Alias
- **WHEN** a client calls alias `assistant`, which targets `gpt-4-internal`
- **THEN** the row of `assistant` and the row of `gpt-4-internal` both have `root_deployment` `assistant`

#### Scenario: Router in decision mode behind an alias
- **WHEN** a client calls alias `tier`, which targets router `r1` in decision mode, and the router chooses alias
  `channel`, whose target is model `m`
- **THEN** the rows of `tier`, `channel` and `m` and the router row of `r1` all have `root_deployment` `tier`

#### Scenario: Global interceptor
- **WHEN** the config declares `globalInterceptors: ["i1"]` and a client calls model `m`
- **THEN** `m`'s row has `execution_path` `["i1", "m"]` and `root_deployment` `m`

#### Scenario: Deployment with its own interceptor
- **WHEN** model `m` has `interceptors: ["i2"]` and a client calls `m`
- **THEN** `m`'s row has `execution_path` `["i2", "m"]` and `root_deployment` `m`

#### Scenario: Decided request behind an interceptor
- **WHEN** a client calls router `r1` in decision mode and the router chooses model `m-int`, which has
  `interceptors: ["i2"]`
- **THEN** `m-int`'s row has `execution_path` `["r1", "i2", "m-int"]`, and it and the router row both have
  `root_deployment` `r1`

#### Scenario: Interceptor calling another model
- **WHEN** the config declares `globalInterceptors: ["i1"]`, a client calls model `m`, and `i1` calls model `guard`
  with the key Core sent it, so that `guard`'s call goes through `i1` too
- **THEN** `guard`'s row has `execution_path` `["i1", "i1", "guard"]`, `parent_deployment` `i1` and
  `root_deployment` `m`

#### Scenario: Decided background job
- **WHEN** a client sends `POST /openai/v1/responses` with `{"model": "r3", "background": true, "input": "hi"}`, the
  router `r3` answers `{"candidates": ["gpt-4"]}` and the job later ends
- **THEN** the `gpt-4` row and the router row that Core writes when the job ends both have `root_deployment` `r3`

#### Scenario: Route
- **WHEN** a client calls a config route `r`
- **THEN** the row has `route_name` `r` and `root_deployment` `r`

#### Scenario: Refused call
- **WHEN** a client's call to model `m` is refused with `429` by `m`'s rate limit
- **THEN** the row has `deployment` `m` and `root_deployment` `m`

#### Scenario: Unknown deployment
- **WHEN** a client calls a deployment that does not exist
- **THEN** the client gets `404` and the row has neither `deployment` nor `root_deployment`

#### Scenario: Forbidden deployment
- **WHEN** a client calls model `m`, whose `userRoles` do not include the client's role
- **THEN** the client gets `403` and the row has neither `deployment` nor `root_deployment`

#### Scenario: Application calling an unknown deployment
- **WHEN** application `app` calls a deployment that does not exist with the key Core sent it
- **THEN** that call's row has no `deployment` and has `root_deployment` `app`

### Requirement: Secured callers
Core SHALL treat a pass's caller as secured when its API key is `secured`, or when it matches
`analytics.securedSubject`: rules OR'd together on `roles`, `email` or a claim path. An empty list SHALL match nobody,
and a claim that is not text or an array of text SHALL never match. A pass reached with a per-request key SHALL have
the caller that started the chain. Core SHALL match when it saves the row, against the config then in force, a
background job's row included.

#### Scenario: Role rule
- **WHEN** `analytics.securedSubject` is `[{"source": "roles", "function": "EQUAL", "targets": ["legal"]}]` and a
  user whose token carries role `legal` calls model `m`
- **THEN** `m`'s row has no `request.body`, `response.body` or `assembled_response`, and has every other field

#### Scenario: No rule matches
- **WHEN** `analytics.securedSubject` is `[{"source": "roles", "function": "EQUAL", "targets": ["legal"]}]` and a
  user whose token carries only role `dev` calls model `m`
- **THEN** `m`'s row has its `request.body` and `response.body`

#### Scenario: Claim rule ignores case
- **WHEN** `analytics.securedSubject` is `[{"source": "user_name", "function": "EQUAL", "targets": ["test-user"]}]` and a
  user whose token carries `"user_name": "TEST-USER"` calls model `m`
- **THEN** `m`'s row has no `request.body` or `response.body`

#### Scenario: Contain rule on an array claim
- **WHEN** `analytics.securedSubject` is `[{"source": "groups", "function": "CONTAIN", "targets": ["secure"]}]` and
  a user whose token carries `"groups": ["dev", "Team-Secure-Ops"]` calls model `m`
- **THEN** `m`'s row has no `request.body` or `response.body`

#### Scenario: Contain rule with no matching entry
- **WHEN** `analytics.securedSubject` is `[{"source": "groups", "function": "CONTAIN", "targets": ["secure"]}]` and
  a user whose token carries `"groups": ["dev", "ops"]` calls model `m`
- **THEN** `m`'s row has its `request.body` and `response.body`

#### Scenario: One rule of several
- **WHEN** `analytics.securedSubject` has a rule on role `legal` and a rule on `user_name` `test-user`, and a user whose
  token carries roles `dev` and `legal` and no `user_name` calls model `m`
- **THEN** `m`'s row has no `request.body` or `response.body`

#### Scenario: Text claim "true"
- **WHEN** `analytics.securedSubject` is
  `[{"source": "c-level-management", "function": "EQUAL", "targets": ["true"]}]` and a user whose token carries
  `"c-level-management": "true"` calls model `m`
- **THEN** `m`'s row has no `request.body` or `response.body`

#### Scenario: Boolean claim
- **WHEN** `analytics.securedSubject` is
  `[{"source": "c-level-management", "function": "EQUAL", "targets": ["true"]}]` and a user whose token carries
  `"c-level-management": true`, a JSON boolean, calls model `m`
- **THEN** `m`'s row has its `request.body` and `response.body`

#### Scenario: API key with a matching role
- **WHEN** `analytics.securedSubject` has a rule on role `legal` and key `k1`, which is not `secured` and has
  `role: legal`, calls model `m`
- **THEN** `m`'s row has no `request.body` or `response.body`

#### Scenario: Application called by a secured user
- **WHEN** a user matching `analytics.securedSubject` calls application `app`, and `app` calls model `m` with its
  per-request key
- **THEN** neither `app`'s row nor `m`'s row has a `request.body` or `response.body`

#### Scenario: Background job of a secured user
- **WHEN** a user matching `analytics.securedSubject` sends a Responses API request with `background: true`, and the
  job completes
- **THEN** the job's row has no `request.body` or `response.body`

#### Scenario: Subject changed while a background job runs
- **WHEN** a user with role `legal` submits a background Responses API job while `analytics.securedSubject` has a rule
  on role `legal`, and an admin empties the subject before the job completes
- **THEN** the job's row has its `request.body`

#### Scenario: Settings blob without a subject
- **WHEN** the file's `analytics.securedSubject` has a rule on role `legal`, an admin sends
  `PUT /v1/settings/platform/global` with `{}`, and a user with role `legal` calls model `m`
- **THEN** `m`'s row has its `request.body`; after `DELETE /v1/settings/platform/global`, the user's next row has no
  `request.body`

### Requirement: Secured deployments
A pass that serves a deployment with `analyticsSecured: true` in the config in force when it runs, or one of its
interceptors, that is reached with a per-request key minted at or below such a pass, or that starts under a caller
already above one, SHALL be a secured pass. Core SHALL write the rows of a secured pass and of every pass above one in
the same trace written after it started, error and MCP rows included, without `request.body`, `response.body` and
`assembled_response`.

#### Scenario: Secured model
- **WHEN** model `m` has `analyticsSecured: true` and a caller that is not secured calls `m`
- **THEN** `m`'s row has no `request.body`, `response.body` or `assembled_response`, and has its `deployment`, user
  and token usage

#### Scenario: Streamed call to a secured model
- **WHEN** model `m` has `analyticsSecured: true` and a caller that is not secured sends `m` a streamed chat completion
- **THEN** `m`'s row has no `assembled_response`

#### Scenario: Secured application calls a model
- **WHEN** application `app` has `analyticsSecured: true`, model `m` does not, a caller that is not secured calls
  `app`, and `app` calls `m` with its per-request key
- **THEN** neither `app`'s row nor `m`'s row has a `request.body` or `response.body`

#### Scenario: Application calls a secured model
- **WHEN** model `m` has `analyticsSecured: true`, application `app` does not, and `app`, called by a caller that is not
  secured, calls `m` with its per-request key and then answers its caller
- **THEN** neither `app`'s row nor `m`'s row has a `request.body` or `response.body`

#### Scenario: Two levels above
- **WHEN** application `a` calls application `b` with its per-request key, `b` calls model `m`, only `m` has
  `analyticsSecured: true`, and each answers after its call returns
- **THEN** none of the rows of `a`, `b` and `m` has a `request.body` or `response.body`

#### Scenario: Sibling call after the secured one
- **WHEN** application `app`, not `analyticsSecured`, calls model `m`, which has `analyticsSecured: true`, and then
  calls model `m2`, which does not
- **THEN** `m2`'s row has no `request.body` or `response.body`

#### Scenario: Sibling call before the secured one
- **WHEN** application `app`, not `analyticsSecured`, calls model `m2`, which does not have `analyticsSecured`, and
  then calls model `m`, which has `analyticsSecured: true`
- **THEN** `m2`'s row has its `request.body` and `response.body`

#### Scenario: Call of a caller further up after the secured one
- **WHEN** application `a` calls application `b` with its per-request key, `b` calls model `m`, which has
  `analyticsSecured: true`, and after `b` answers, `a` calls model `m2`, which does not
- **THEN** `m2`'s row has no `request.body` or `response.body`

#### Scenario: Broken stream above a secured call
- **WHEN** application `app`, not `analyticsSecured`, calls model `m`, which has `analyticsSecured: true`, and then
  its streamed answer breaks before it ends
- **THEN** `app`'s error row has no `request.body` or `response.body`

#### Scenario: MCP call above a secured call
- **WHEN** toolset `t`, not `analyticsSecured`, gets the per-request key, and its MCP server calls model `m`, which has
  `analyticsSecured: true`, with that key before it answers an MCP request
- **THEN** `t`'s row has no `request.body` or `response.body`

#### Scenario: Interceptor of a secured model
- **WHEN** model `m` has `analyticsSecured: true` and interceptor `i` in its `interceptors`, `i` does not, a caller
  that is not secured calls `m`, and `i` calls model `guard` with its per-request key before passing the request on
- **THEN** neither `m`'s row nor `guard`'s row has a `request.body` or `response.body`

#### Scenario: Secured interceptor
- **WHEN** interceptor `i` has `analyticsSecured: true`, models `m1` and `m2` list it in their `interceptors` and do
  not have the flag, a caller that is not secured calls `m1` and then `m2`, and `i` calls model `guard` with its
  per-request key each time
- **THEN** none of the rows of `m1`, `m2` and `guard` has a `request.body` or `response.body`

#### Scenario: Secured router
- **WHEN** router `r` has `analyticsSecured: true`, decides for model `m`, which does not, and a caller that is not
  secured calls `r`
- **THEN** `m`'s row has no `request.body` or `response.body`

#### Scenario: Fallback after a secured candidate
- **WHEN** router `r`, which does not have `analyticsSecured`, decides for models `m1`, which has `analyticsSecured:
  true`, and `m2`, which does not, and `m1` fails so the pass falls back to `m2`
- **THEN** `m2`'s row has no `request.body` or `response.body`: the pass already served a secured deployment

#### Scenario: Secured alias
- **WHEN** alias `a` has `analyticsSecured: true` and targets model `m`, which does not, and a caller that is not
  secured calls `a`, then calls `m` directly
- **THEN** `m`'s row of the call through `a` has no `request.body` or `response.body`, and `m`'s row of the direct
  call has both

#### Scenario: Secured application served by an origin plugin
- **WHEN** plugin `p1` serves application `app`, which has `analyticsSecured: true`, and calls model `m` in process
- **THEN** neither `app`'s row nor `m`'s row has a `request.body` or `response.body`

#### Scenario: Public application secured by an admin
- **WHEN** an admin sends `PUT /v1/applications/public/conf-app` with `analyticsSecured: true`, and a caller that is not
  secured calls it
- **THEN** its row has no `request.body` or `response.body`

#### Scenario: Background job of a secured model
- **WHEN** model `m` has `analyticsSecured: true` and a caller that is not secured sends `m` a Responses API request
  with `background: true`, and the job completes
- **THEN** the job's row has no `request.body` or `response.body`

#### Scenario: Flag turned off
- **WHEN** model `m` had `analyticsSecured: true`, the config is reloaded with `m` not `analyticsSecured`, and a caller
  that is not secured calls `m`
- **THEN** `m`'s row has its `request.body` and `response.body`

### Requirement: MCP call in a row
Core SHALL write every MCP row with `mcp`, secured or not, with or without bodies. `mcp` SHALL hold the JSON-RPC
`method`, the `tool` name of a `tools/call`, and, for a 2xx answer of at most 4 MiB that a secured row had or that the
row keeps, the `outcome` and an error's `error_code`. A secured row SHALL have its outcome read when it is queued, so
it does not depend on the log writer. It SHALL NOT hold arguments, results or error messages.

#### Scenario: Secured tool call that succeeds
- **WHEN** a secured caller sends toolset `t` `{"method": "tools/call", "params": {"name": "search", "arguments":
  {"q": "board minutes"}}}` and `t` answers `200` with a `result` that has no `isError: true`
- **THEN** `t`'s row has `mcp` `{"method": "tools/call", "tool": "search", "outcome": "success"}`, no `request.body`
  and no `response.body`

#### Scenario: Secured tool call with a tool error
- **WHEN** a secured caller sends toolset `t` a `tools/call` of tool `search`, and `t` answers `200` with a `result`
  that has `isError: true`
- **THEN** `t`'s row has `mcp` `{"method": "tools/call", "tool": "search", "outcome": "tool_error"}`

#### Scenario: Secured tool call with a JSON-RPC error
- **WHEN** a secured caller sends toolset `t` a `tools/call` of tool `search`, and `t` answers `200` with
  `{"error": {"code": -32602, "message": "Unknown tool: search"}}`
- **THEN** `t`'s row has `mcp` `{"method": "tools/call", "tool": "search", "outcome": "error", "error_code": -32602}`,
  and the row holds no error message

#### Scenario: Secured tool call answered as an event stream
- **WHEN** a secured caller sends toolset `t` a `tools/call` of tool `search`, and `t` answers `200` with
  `text/event-stream`, a progress notification and then a message with a `result`
- **THEN** `t`'s row has `mcp` `{"method": "tools/call", "tool": "search", "outcome": "success"}`

#### Scenario: Secured MCP call that is not a tool call
- **WHEN** a secured caller sends toolset `t` `{"method": "tools/list"}` and `t` answers `200` with a `result`
- **THEN** `t`'s row has `mcp` `{"method": "tools/list", "outcome": "success"}`

#### Scenario: Secured tool call refused by the toolset's origin
- **WHEN** a secured caller sends toolset `t` a `tools/call` of tool `search`, and `t` answers `500`
- **THEN** `t`'s row has `mcp` `{"method": "tools/call", "tool": "search"}` and `response.status` `500`

#### Scenario: Tool call row that keeps its bodies
- **WHEN** a caller that is not secured sends toolset `t` a `tools/call` of tool `search`, no deployment of the trace
  has `analyticsSecured: true`, and `t` answers `200` with a `result`
- **THEN** `t`'s row has its `request.body` and `response.body`, and `mcp`
  `{"method": "tools/call", "tool": "search", "outcome": "success"}`

#### Scenario: MCP row while the log writer is behind
- **WHEN** the bodies waiting to be written reach the limit, and a caller that is not secured sends a `tools/call` of
  tool `search`
- **THEN** the row has `mcp` `{"method": "tools/call", "tool": "search"}`, no `request.body` and no `response.body`

#### Scenario: Secured MCP row while the log writer is behind
- **WHEN** the bodies waiting to be written reach the limit, and a secured caller sends a `tools/call` of tool
  `search` that `t` answers `200` with a `result`
- **THEN** the row has `mcp` `{"method": "tools/call", "tool": "search", "outcome": "success"}`, and the row is not
  counted in `dial_analytics_log_bodies_skipped_total`

### Requirement: Package of the budget in the analytics row
When `spending_limits.outcome` is `paid` or `exhausted`, `spending_limits` SHALL also carry `package`, right after
`outcome`: the name, without `@`, of the package through which the budget that decided covers the call. For `paid` that
is the budget that pays; for `exhausted`, the budget or cap whose window sets the refusal's `retry-after`. It SHALL be
written in `shadow` mode too, and in the error row of an `enforce` refusal, which Core writes while
`analytics.collectFailedRequests` is on.

#### Scenario: Budget used up, covered through a package
- **WHEN** `spendingLimits.mode` is `enforce`, a caller's only budget has `object` `"@engineering"` =
  `["weak", "strong"]` and is used up, and the caller sends a chat completion to `weak`
- **THEN** Core answers 429 with `error.code` `budget_exhausted`, and the error row has `spending_limits` with
  `outcome` `exhausted` and `package` `engineering`, in that order

#### Scenario: Budget pays through a package
- **WHEN** `spendingLimits.mode` is `enforce`, a caller's budget has `object` `"@engineering"` = `["m"]` and room, and
  the caller sends a chat completion to `m`
- **THEN** the row has `spending_limits` with `outcome` `paid`, `package` `engineering`, `policy` and `assignment`, in
  that order

#### Scenario: Shadow mode
- **WHEN** `spendingLimits.mode` is `shadow` and the same budget is used up
- **THEN** the call succeeds and the model's row has `spending_limits` with `outcome` `exhausted` and `package`
  `engineering`

#### Scenario: Covered through an alias
- **WHEN** a used-up budget has `object` `"@tiers"` = `["strong"]` and the caller calls `strong`, an alias that
  reaches model `m`
- **THEN** the row has `package` `tiers`

#### Scenario: Attached cap used up
- **WHEN** a budget with `object` `"*"` has an attached cap with `object` `"@opus"` = `["strong"]` that is used up,
  and no other budget pays a call to `strong`
- **THEN** the row has `package` `opus`

#### Scenario: Standalone cap used up
- **WHEN** a standalone cap with `object` `"@opus"` = `["strong"]` is used up and a call to `strong` is refused with
  `cap_exhausted`
- **THEN** the row has `outcome` `exhausted` and `package` `opus`

#### Scenario: Two used-up budgets
- **WHEN** a caller's budget `projA/a` with `object` `"@pa"` is used up for the day and `projA/b` with `object`
  `"@pb"` is used up for the month, and both cover the call
- **THEN** the row has `package` `pa`, the budget that can pay again first

#### Scenario: Refusal through a router's last candidate
- **WHEN** a router has one candidate left and a used-up budget with `object` `"@engineering"` refuses it
- **THEN** the row of the refusal answer has `package` `engineering`

### Requirement: No package in the row of a budget
`spending_limits` SHALL carry no `package` when the budget that decided has `object` `"*"`, lists the call's matched
object (see budget-coverage) by name, or has no package that contains it, and SHALL carry none when `outcome` is
`no_budget`. When several packages of its `object` contain the matched object, `package` SHALL be the first by name. A
standalone cap used up in `shadow` mode sets no outcome, so its row has no `package`.

#### Scenario: Every deployment
- **WHEN** the used-up budget has `object` `"*"`
- **THEN** the row has `outcome` `exhausted` and no `package`

#### Scenario: Deployment listed by name
- **WHEN** the used-up budget has `object` `["@engineering", "weak"]`, `engineering` contains `weak`, and the caller
  calls `weak`
- **THEN** the row has no `package`

#### Scenario: Two packages contain the matched object
- **WHEN** the used-up budget has `object` `["@zeta", "@alpha"]` and both contain the called deployment
- **THEN** the row has `package` `alpha`

#### Scenario: No budget
- **WHEN** `spendingLimits.mode` is `enforce` and no budget covers the call, so Core refuses it with `no_budget`
- **THEN** the error row has `outcome` `no_budget` and no `package`

#### Scenario: Budget pays
- **WHEN** a budget with `object` `"*"` pays the call
- **THEN** the row has `outcome` `paid`, `policy` and `assignment`, and no `package`

#### Scenario: Standalone cap in shadow mode
- **WHEN** `spendingLimits.mode` is `shadow`, a standalone cap with `object` `"@opus"` = `["m"]` is used up, and a
  budget pays a call to `m`
- **THEN** the call succeeds and the row has `outcome` `paid` and no `package`

### Requirement: API key in the analytics row
Every row of a chain started with an API key that has an id, and no token, SHALL carry `api_key` with `id`, the key's
id (`keys/platform/<name>`), after `cost_object`, whatever `spendingLimits.mode` is: the root's row, the rows of the calls
below it, the router's row and a background Responses job's row, which carries the key that started the job. A row of
a chain started with a token, or with a file key that declares no `id`, SHALL carry no `api_key`.

#### Scenario: Direct call with a key
- **WHEN** `spendingLimits.mode` is `off` and a client with the file key `imf-file-secret`, declared with `"id": "keys/platform/imf-app"`, calls model `m`
- **THEN** the row has `"api_key":{"id":"keys/platform/imf-app"}` right after `cost_object`

#### Scenario: Model called by an application
- **WHEN** `spendingLimits.mode` is `off`, a client with key `imf-file-secret` calls application `app`, and `app` calls model `m`
  with the key Core sent it
- **THEN** both rows have `api_key.id` `keys/platform/imf-app`

#### Scenario: File key without an id
- **WHEN** a config file declares key `edu-file-secret` without an `id` and a client with it calls model `m`
- **THEN** the row has no `api_key`

#### Scenario: Token caller
- **WHEN** a caller with a token calls model `m`
- **THEN** the row has no `api_key`

#### Scenario: Background job
- **WHEN** a client with key `imf-file-secret` starts a background Responses job on model `m` and the job ends
- **THEN** the row Core writes from the job record has `api_key.id` `keys/platform/imf-app`

### Requirement: Uid of an API-managed key in the analytics row
A row that carries `api_key.id` for a key managed through the API (a blob under `keys/platform/`) SHALL also carry
`api_key.uid` right after `id`: a UUID string that names this key for its whole life. An update of the key SHALL keep the
uid, a delete and a new create under the same name SHALL give another one, and a system import SHALL keep it. Clients
cannot set it, and key reads SHALL NOT return it. A key from a config file SHALL have no uid until it is migrated to a
blob.

#### Scenario: Key managed through the API
- **WHEN** an admin creates key `k1` with `PUT /v1/keys/platform/k1` and a client with its secret calls model `m`
- **THEN** the row has `api_key` with `id` `keys/platform/k1` and `uid`, a UUID string, right after `id`

#### Scenario: Model called by an application with an API-managed key
- **WHEN** a client with the secret of API-managed key `k1` calls application `app`, and `app` calls model `m` with the
  key Core sent it
- **THEN** both rows have the same `api_key.uid`

#### Scenario: Update keeps the uid
- **WHEN** key `k1` is created, a client calls model `m` with it, an admin then sends `PUT /v1/keys/platform/k1` with a new
  secret and other roles, and a client calls `m` with the new secret
- **THEN** both rows have the same `api_key.uid`

#### Scenario: Delete and create again gives a new uid
- **WHEN** key `k1` is created, a client calls model `m` with it, an admin deletes `k1` and creates `k1` again with the
  same body, and a client calls `m` with it
- **THEN** both rows have `api_key.id` `keys/platform/k1` and the two rows have different `api_key.uid`

#### Scenario: Supplied uid is ignored and not returned
- **WHEN** an admin creates key `k1` with a body that has `"uid": "11111111-1111-1111-1111-111111111111"`, reads it back
  with `GET /v1/keys/platform/k1`, and a client calls model `m` with it
- **THEN** the read has no `uid`, and the row's `api_key.uid` is not `11111111-1111-1111-1111-111111111111`

#### Scenario: Key from a config file
- **WHEN** a client with the file key `imf-file-secret`, declared with `"id": "keys/platform/imf-app"`, calls model `m`
- **THEN** the row's `api_key` has `id` and no `uid`

#### Scenario: Migrated file key
- **WHEN** an admin migrates the file key declared with `"id": "keys/platform/imf-app"` with
  `POST /v1/admin/config/file/migrate` and a client with its secret calls model `m`
- **THEN** the row has `api_key.id` `keys/platform/imf-app` and an `api_key.uid`

#### Scenario: System import keeps the uid
- **WHEN** API-managed key `k1` is in blob storage, an admin exports, and imports the archive with `mode=replace`, which
  deletes every blob of the bucket and writes the archive's back
- **THEN** `k1` has the same uid as before, and so has the `api_key.uid` of a row of a call made with it

#### Scenario: Background job with an API-managed key
- **WHEN** a client with API-managed key `k1` starts a background Responses job on model `m` and the job ends
- **THEN** the row Core writes from the job record has the `api_key.uid` of `k1`
