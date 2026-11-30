# Proposal

## Why

An analytics row names its own deployment, its parent and the execution path, but not the deployment the client
called. A consumer that wants spend grouped by what the user called (an alias, a router, an application) can only read
the first entry of `execution_path`. That entry is an interceptor when the called deployment has one, a global
interceptor included, and a call an interceptor makes does not have the called deployment in its path at all. Budget
spend sits on model rows only, so today such a consumer can name only the model.

## What Changes

- Every analytics row gets `root_deployment`, after `parent_deployment` (or after `deployment` when the row has no
  parent): the deployment or route the client called in the request that started the chain. Core takes the first
  entry of the call chain that is not an interceptor.
- A call an interceptor makes, when only interceptors stand before it, gets the deployment those interceptors stand in
  front of. A model a global interceptor calls on every request is therefore named under the deployment the client
  called.
- The root row, the rows of an application's calls, an alias's target pass, a decided pass and its router row, error
  rows and the row of a background Responses job all follow this rule.
- A row of a root request that names no deployment or route, such as a call to an unknown deployment, has no
  `root_deployment`.
- `deployment`, `parent_deployment` and `execution_path` are unchanged.

Out of scope:
- Consumers. The spend breakdown of a budget in the user portal moves to the new field in its own change.
- Writing the root into the per-request key or the background job record.
- Calls below an application or toolset that an interceptor called: they keep that application or toolset as their
  root (see design.md, Risks).
- Passes that write no row (interceptor passes).

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `analytics-log`: adds the requirement "Root deployment in the analytics row".

## Impact

- No issue. A request to show the spend of a spending budget under the deployment the user called, not under the
  model that served the call, motivated this change. It covers the field Core writes; consumers are out of scope.
- Code: `server` module only (the analytics row and its JSON writer).
- Records: a new optional field in the analytics row. The per-request key and the background job record are unchanged.
- Release: a backport to `release-0.51` follows the merge. Budget fields are in the analytics row since 0.50.6; rows
  that 0.50.x and `0.51.0-rc.0` write have no `root_deployment`.
- Dependency: a consumer that maps the row's fields to its own columns shows `root_deployment` only after it maps the
  new field. That work is outside this PR.
