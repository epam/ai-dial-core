# Proposal

## Why

An analytics row names its own deployment, its parent and the execution path, but not the deployment the client
called. A consumer that wants spend grouped by what the user called (an alias, a router, an application) can only read
the first entry of `execution_path`. That entry is an interceptor when the called deployment has one, a global
interceptor included, and a call an interceptor makes does not have the called deployment in its path at all. Budget
spend sits on model rows only, so today such a consumer can name only the model.

## What Changes

- Every analytics row gets `root_deployment`, after `parent_deployment` (or after `deployment` when the row has no
  parent): the deployment or route the client called in the request that started the chain.
- Every row of one request carries the same value: the root row, an alias's target pass, a decided pass and its router
  row, the rows of an application's calls, the rows of calls an interceptor makes and of the calls below them, error
  rows, and the row of a background Responses job.
- Core decides the value once, on the root request, and carries it down the chain on the per-request key and in the
  background job record.
- A row of a root request that names no deployment or route, such as a call to an unknown deployment, has no
  `root_deployment`.
- `deployment`, `parent_deployment` and `execution_path` are unchanged.

Out of scope:
- Consumers. The spend breakdown of a budget in the user portal moves to the new field in its own change.
- Telling a client, an origin or a router the root (a header, `/v1/user/info`, the decide request). The key carries it,
  so a later change can expose it.
- Passes that write no row (interceptor passes).

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `analytics-log`: adds the requirement "Root deployment in the analytics row".
- `app-to-model-accounting`: adds the requirement "Root deployment in the key".

## Impact

- No issue. A request to show the spend of a spending budget under the deployment the user called, not under the
  model that served the call, motivated this change. It covers the field Core writes; consumers are out of scope.
- Code: `server` module only (the per-request key, the background job record, the analytics row and its JSON writer).
- Records:
  - a new optional field in the analytics row;
  - a new field in the per-request key and in the background job record, both stored in Redis. Both ignore unknown
    fields on `development`, so pods of the old and the new version read each other's keys and records.
- Release: a backport to `release-0.51` follows the merge. There the per-request key does not ignore unknown fields
  yet, so the backport also adds that. A 0.50 or `0.51.0-rc.0` pod cannot read a key with the new field, so during
  the upgrade from those versions a call back into Core with a key minted by an upgraded pod fails when an old pod
  serves it. This is accepted, and the 0.51 release note says so.
- Rows written before the change have no `root_deployment`, including the 0.50.6+ rows that already carry budget fields.
- Dependency: a consumer that maps the row's fields to its own columns shows `root_deployment` only after it maps the
  new field. That work is outside this PR.
