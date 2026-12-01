# Design

## Context

Each Core pass that relays an origin's answer writes one analytics row, except a pass that forwards to an interceptor.
Every per-request key a pass mints is built from the pass: on a root request from the caller's own key, otherwise as
a copy of what the incoming per-request key carries (the original key, the claims, the trace id) plus the pass's own
entries. A decided pass serves the deployment the router chose, under the router's name in the path. A pass that
enters an interceptor chain switches its deployment to the interceptor before it mints the interceptor's key. Global
interceptors also wrap the calls an interceptor makes, so `i1` calling model `guard` gives `guard` the path
`["i1", "i1", "guard"]`: the deployment the client called is in no key or path of that call. A background Responses
job writes its row at job end from a record that stores the starting pass's fields. On `development` the key and the
record ignore unknown fields; on `release-0.51` the key does not.

## Decisions

### D1. Core carries the root on the per-request key: the root request names it, every later key copies it
Core decides the value once, where it is known for certain, and every pass of the chain gets it, however many
interceptors, applications or routers stand between. A row reads it without a lookup, and a later consumer (a span
attribute, a limit per alias, the decide request) reads it the same way.

**Rejected: derive the root from the path when the row is written** (the first entry that is not an interceptor in
the config, and an interceptor key's chain target when only interceptors stand before the call) - it misses the
nested chain in Context, where the nearest interceptor key leads to `guard`, and every call below an application that
an interceptor called. It also needs a config lookup per row, and the config at job end.
**Rejected: the first entry of `execution_path` as it is** - it is an interceptor when the called deployment has one.

### D2. A root request takes the first entry of its own call path
That is the path `execution_path` holds: on a root request it starts with what the client called, under the name the
rows use (URL-encoded for a stored application). A pass that enters an interceptor chain reads it before it switches
to the interceptor, whose name would then come first.

**Rejected: the interceptor key's chain target (`initialDeployment`)** - it is the id decoded from the request URL, so
for an application whose name has encoded characters it differs from the name in the application's rows.

### D3. The background job record stores the root when the job starts
The job's row is written at job end from the record alone, as its upstream id is.

**Rejected: take it at job end from the record's path** - the path leads to the wrong root in the cases D1 rejects.

### D4. A key or record without the field gives rows without `root_deployment`, with no fallback to the path
A key minted by an older pod during a rolling upgrade has no root. The row then has none, and consumers show it as
unattributed, so every install reads the field by one rule.

**Rejected: fall back to the path** - dev and prod would group the same kind of row by two rules, and a lost root
would look like a correct one.

### D5. The field is a top-level `root_deployment`, after `deployment` and `parent_deployment`, before `execution_path`
A consumer that reads the chain fields finds it next to them, in a root row and a route row too. The key and the record
name it `rootDeployment`. The consent check already calls the first `executionPath` entry the root deployment, and
that entry can be an interceptor; the two meanings differ on purpose and stay apart.

**Rejected: `initial_deployment`** - Core already uses "initial deployment" for the deployment an interceptor chain
leads to, which is not the root of a request that started at an application or a router.
**Rejected: `called_deployment`** - every row's own `deployment` was called too.

### D6. The field ships in 0.51, and the window of the upgrade to it is accepted
Prod moves to 0.51, and a budget breakdown reads only rows that carry the field. Shipping it in 0.51 means every prod
row of 0.51 has it. The price is the upgrade window in Risks (maintainer decision, 2026-12-01).

**Rejected: two steps, `ignoreUnknown` on the key in 0.51.0 and the field in a later 0.51 patch** - no window, but
prod must deploy twice in order, and the rows of 0.51.0 have no root.
**Rejected: the field from the next minor release only** - no window, but every prod row of 0.51 has no root.

## Differences from today

| What | Today | After | Requirement |
|------|-------|-------|-------------|
| Every analytics row of a request that names a deployment or route | no root | `root_deployment` | Root deployment in the analytics row |
| Per-request key, background job record (Redis) | no root | `rootDeployment` | Root deployment in the analytics row |

## Effect per request

None: one short string is copied into each key a pass mints and is written with the key in the Redis write Core
already makes; the row reads it without a lookup. No extra Redis or blob round trip and no body copy.

## Risks / Trade-offs

- [Rolling upgrade from 0.50 or `0.51.0-rc.0` to the 0.51 release with the backport] → in those versions the key does
  not ignore unknown fields, and 0.51 so far stores no new key field (`callerKey` and `madeByAliasPass` are never
  stored). With `rootDeployment` stored, such a pod cannot read a key that an upgraded pod minted. While both versions
  run, a call back into Core with such a key (an application's, an interceptor's, a translator's or a router's) fails
  when an old pod serves it. Accepted (D6); the 0.51 release note says so. The backport also makes the 0.51 key ignore
  unknown fields, so later upgrades are not affected.
- [Keys minted, or rewritten when a permission is granted, by an older pod during a rollout] → the key loses the root,
  and rows of those calls have no `root_deployment` (D4).
- [A route and a deployment with the same name] → routes are outside the deployment namespace, so `root_deployment`
  can name either. The row's `route_name` tells a route apart.
- [Rows written before the change] → rows of 0.50.x and `0.51.0-rc.0` have no `root_deployment`.

## Migration Plan

No data migration. Consumers map the new field. The change is backported to `release-0.51` together with the key's
unknown-field handling, and the 0.51 release note says: "During the upgrade from 0.50 or 0.51.0-rc.0, a call back
into Core with a per-request key minted by an upgraded pod fails when a pod of the old version serves it, until every
pod runs the new version." Rollback to 0.50 or `0.51.0-rc.0` has the same window in the other direction.

## Code map

- `server/.../data/ApiKeyData.java`: the `rootDeployment` field, left out of a stored key when null
  (`@JsonInclude(NON_NULL)`, as `budgetIndication` is), so a key without a root keeps the shape an older Core reads;
  `ApiKeyData.java:resolveRootDeployment` gives the root of a pass (the incoming per-request key's value, or on a root request the
  first entry of `pathOf(context)`); `initFromContext` sets the field from it.
- `server/.../controller/BaseInterceptorController.java:handle`: on a root request, reads the helper before
  `context.setDeployment(interceptor)` and sets the value on the interceptor's key after `initFromContext`.
- `server/.../data/BackgroundJobRecord.java:from`: stores `rootDeployment` beside `upstreamId`.
- `server/.../log/AnalyticsLogContext.java:from` (the pass row, and through it `fromError`), `AnalyticsLogContext.java:from`
  for a `BackgroundJobRecord` (the record's value), `AnalyticsLogContext.java:routerRow` (copies the serving row).
- `server/.../log/GfLogStore.java:doSave`: writes `root_deployment` after `parent_deployment`, or after `deployment`.
- Every key is minted through `ApiKeyData.initFromContext`: `ChatCompletionsController`, `ResponsesController`,
  `ResponseItemController`, `MessagesBaseController`, `DeploymentPostController`, `DeploymentFeatureController`,
  `BaseRouteController`, `RouterDecisionFlow` (the decide key), `ApplicationService` and `BaseInterceptorController`.
- Tests: `RootDeploymentAnalyticsLogApiTest` (on `BaseErrorRowsApiTest`: direct call, an application's calls, routes,
  unknown deployment), the classes that already build the other chains (`AliasApiTest`, `RouterDecisionApiTest` with
  `router-decision.json` and `router-decision-interceptors.json`, which gets a `guard` model; `ErrorRowsApiTest` for
  the refused call), `ApiKeyDataTest` and `GfLogStoreTest`.
