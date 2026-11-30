# Design

## Context

Each Core pass that relays an answer writes one analytics row with its `deployment`, its `parent_deployment` and the
`execution_path` of the key it minted. A child pass gets the caller's path from the caller's per-request key and adds
its own name; a decided pass adds the router before the deployment it chose. A deployment's interceptors, global ones
included, come right before it in the path, because each interceptor pass mints a key under the interceptor's name.
So a root model `m` with interceptors `i1, i2` has `["i1", "i2", "m"]`, and `parent_deployment` already walks back
past them. The router row of a decided request is copied from the serving row, with the path up to the router. A
background Responses job stores the starting pass's path in its job record and writes its row from that record when
the job ends.

## Decisions

### D1. Core reads the root from the call path, not from a value carried on the per-request key
The path is already available on every pass, and its head is the root. Reading it needs no new stored field, and it
works for the router row and the job row, which are built from a path.

**Rejected: carry `rootDeployment` on the per-request key** - a new field in a stored record, copied at every hop;
the job record would need it too; and a key minted by an older pod during a rolling upgrade would not have it.
**Rejected: the first entry of `execution_path` as it is** - it is an interceptor when the called deployment has one,
a global interceptor included.

### D2. An entry is an interceptor when the config has an interceptor of that name
That name is the entry the path holds for an interceptor pass. Budget coverage already looks it up the same way, to
end a coverage chain at an interceptor.

**Rejected: the pass's own interceptor list** - it lists only the interceptors of the current deployment, not those
of the deployment the request started at.

### D3. The background job row reads the root at job end, from the path in the job record
The record already stores the path, so the job record gets no new field.

**Rejected: store the root in the job record at start, as the upstream id is stored** - a new stored field that
helps in one case only: an interceptor removed from the config while the job runs, which reading at job end would take
for the root.

### D4. The field is a top-level `root_deployment`, right after `parent_deployment`
A consumer that reads the chain fields finds it next to them.

**Rejected: `initial_deployment`** - Core already uses "initial deployment" for the deployment an interceptor chain
leads to, which is not the root of the request.
**Rejected: `called_deployment`** - every row's own `deployment` was called too.

## Differences from today

| What | Today | After | Requirement |
|------|-------|-------|-------------|
| Every analytics row of a request that names a deployment or route | no root | `root_deployment` | Root deployment in the analytics row |

## Effect per request

None: Core reads the root from the path the pass already holds, with one config map lookup per leading interceptor.
There is no Redis or blob round trip and no body copy.

## Risks / Trade-offs

- [An interceptor and a deployment share a name] → a root deployment with an interceptor's name is skipped, and the
  next entry is written. The config does not forbid such names; the docs say so.
- [Rows written before the change] → they have no `root_deployment`. Consumers read the field only, and treat a row
  without it as unattributed.

## Migration Plan

None in Core. Consumers map the new field. The change is backported to `release-0.51`.

## Code map

- `server/.../log/AnalyticsLogContext.java:from` (the pass row; reads the root from `ApiKeyData.java:pathOf` and
  `context.getConfig()`), `AnalyticsLogContext.java:from` for a `BackgroundJobRecord` (the record's
  `executionPath`), `AnalyticsLogContext.java:routerRow` (copies the serving row, so it keeps the root),
  `AnalyticsLogContext.java:getParentDeployment` (the walk past interceptors).
- `server/.../data/ApiKeyData.java:pathOf`: the caller's path, the router of a decided pass, then the pass's
  deployment or route.
- `server/.../limiter/budget/BudgetEnforcer.java:isChainBreak`: the interceptor lookup by config name to reuse.
- `server/.../log/GfLogStore.java:doSave`: writes `root_deployment` after `parent_deployment`.
- `server/.../service/BackgroundJobService.java:processResult`: builds the job row; holds the `ConfigStore`.
- `server/.../controller/RouterDecisionFlow.java`: saves the router row.
- Tests to reuse: `GfLogStoreTest`, `AliasApiTest`, `RouterDecisionApiTest`, `EmbeddedCallApiTest`,
  `ErrorRowsApiTest`, and the configs `aliases.json`, `router-decision.json`, `router-decision-interceptors.json` and
  `global-interceptor-config.json`.
