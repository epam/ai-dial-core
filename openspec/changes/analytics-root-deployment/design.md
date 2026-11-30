# Design

## Context

Each Core pass that relays an origin's answer writes one analytics row, except a pass that forwards to an interceptor,
with its `deployment`, its `parent_deployment` and the `execution_path` of the key it minted. A child pass gets the
caller's path from the caller's per-request key and adds its own name; a decided pass adds the router before the
deployment it chose. A deployment's interceptors, global ones included, come right before it in the path, because
each interceptor pass mints a key under the interceptor's name, so a root model `m` with interceptors `i1, i2` has
`["i1", "i2", "m"]`; an alias runs none, its target pass runs them. That interceptor key also holds the deployment the chain leads to (`m`), but its path does not:
when `i1` calls another model `guard` instead of the next interceptor, `guard`'s path is `["i1", "guard"]`. The router
row of a decided request is copied from the serving row, and a background Responses job writes its row at job end
from a record that stores the starting pass's path.

## Decisions

### D1. Core reads the root from the call path, not from a value carried on every per-request key
The pass already has its call path: the caller's path, the router of a decided pass, then its own deployment or
route. Its first entry that is not an interceptor is the root, except in the case D2 covers. Reading it needs no new
stored field, and it works for the router row and the job row, which are built from a path.

**Rejected: carry `rootDeployment` on every per-request key** - it would also cover the calls D2 leaves out, but it
adds a field to a stored record that is copied at every hop. The key on `release-0.51` does not ignore unknown fields,
so during a rolling upgrade an older pod would refuse keys that a newer pod minted.
**Rejected: the first entry of `execution_path` as it is** - it is an interceptor when the called deployment has one,
a global interceptor included.

### D2. A call an interceptor makes, with only interceptors before it, takes the root from the interceptor's key
The client called `m`. A model that a global interceptor calls on every request (a moderation check, for example)
should count under `m`, not as a deployment the user never named. The interceptor's key already holds `m` as the
deployment its chain leads to, so no stored record changes.

**Rejected: name what the interceptor called, as budget coverage does when it ends a chain at an interceptor** - the
moderation model would show as a separate root on every request.
The limit: a call below an application or toolset that the interceptor called keeps that application or toolset as
its root, because the application's own key has a path without `m` and no chain target (Risks).

### D3. An entry is an interceptor when the config has an interceptor of that name
That name is the entry the path holds for an interceptor pass. Models, applications, interceptors, toolsets, routers
and aliases share one namespace, and the config refuses a duplicate both on reload and on write, so the name is
unambiguous among deployments. Only `config.getInterceptors().containsKey(name)` is reused from budget coverage; its
chain break at applications and toolsets does not apply here.

**Rejected: the pass's own interceptor list** - it lists only the interceptors of the current deployment, not those
of the deployment the request started at.

### D4. The background job row reads the root at job end, from the path in the job record
The record already stores the path, so the job record gets no new field.

**Rejected: store the root in the job record at start, as the upstream id is stored** - a new stored field that
helps in one case only: an interceptor removed from the config while the job runs, which reading at job end would take
for the root.

### D5. The field is a top-level `root_deployment`, after `parent_deployment` or `deployment`
A consumer that reads the chain fields finds it next to them. A root row has no `parent_deployment`, so the field then
follows `deployment`.

**Rejected: `initial_deployment`** - Core already uses "initial deployment" for the deployment an interceptor chain
leads to, which is not the root of a request that started at an application or a router.
**Rejected: `called_deployment`** - every row's own `deployment` was called too.

## Differences from today

| What | Today | After | Requirement |
|------|-------|-------|-------------|
| Every analytics row of a request that names a deployment or route | no root | `root_deployment` | Root deployment in the analytics row |

## Effect per request

None: Core reads the root from the path the pass already holds, with one config map lookup per leading interceptor.
There is no Redis or blob round trip and no body copy.

## Risks / Trade-offs

- [A call below an application or toolset that an interceptor called] → it names that application or toolset as its
  root (D2). The docs say so.
- [A route and a deployment with the same name] → routes are outside the deployment namespace, so `root_deployment`
  can name either. The row's `route_name` tells a route apart.
- [The config changes during a request] → the row reads the config when it is written. An interceptor removed during a
  long stream makes the next entry the root, as D4 says for jobs.
- [Rows written before the change] → rows of 0.50.x and `0.51.0-rc.0` have no `root_deployment`. Consumers read the
  field only, and show such a row as unattributed.

## Migration Plan

None in Core. Consumers map the new field. The change is backported to `release-0.51`.

## Code map

- `server/.../log/AnalyticsLogContext.java:from` (the pass row: the root from `ApiKeyData.java:pathOf`, the incoming
  key's `getInitialDeployment` when its path holds only interceptors, and `context.getConfig()`);
  `AnalyticsLogContext.java:from` for a `BackgroundJobRecord` (the record's `executionPath`; it needs the config, so its
  signature changes, and its calls in `GfLogStoreTest` change with it);
  `AnalyticsLogContext.java:routerRow` (copies the serving row, so it keeps the root);
  `AnalyticsLogContext.java:getParentDeployment` (the walk past interceptors).
- `server/.../data/ApiKeyData.java:pathOf`, `ApiKeyData.java:isInterceptor`, `ApiKeyData.java:getInitialDeployment`.
- `server/.../controller/BaseInterceptorController.java:handle`: mints the interceptor's key with the interceptor's name
  in the path and the chain's `initialDeployment`.
- `server/.../controller/DeploymentPostController.java:handle`: an interceptor's call to any id but `interceptor` is a
  call to that deployment.
- `server/.../limiter/budget/BudgetEnforcer.java:isChainBreak`: its `config.getInterceptors().containsKey(name)`
  clause is the lookup to reuse.
- `server/.../config/ConfigPostProcessor.java:isDeploymentIdTakenByAnotherDeploymentType`: the shared namespace.
- `server/.../log/GfLogStore.java:doSave`: writes `root_deployment` after `parent_deployment`, or after `deployment`.
- `server/.../service/BackgroundJobService.java:processResult`: builds the job row; holds the `ConfigStore`.
- `server/.../controller/RouterDecisionFlow.java:writeRouterRow`: saves the router row.
- Tests to reuse: `GfLogStoreTest`, `AliasApiTest`, `RouterDecisionApiTest`, `ErrorRowsApiTest`, `ConfigRouteTest`,
  `BudgetChainCoverageApiTest`, and the configs `aliases.json`, `router-decision.json`,
  `router-decision-interceptors.json`, `budget-chain-coverage.json` and the routes of the base `aidial.config.json`.
