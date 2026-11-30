# Proposal

## Why

An analytics row names its own deployment, its parent and the execution path, but not the deployment the client
called. A consumer that wants spend grouped by what the user called (an alias, a router, an application) can only read
the first entry of `execution_path`. That entry is an interceptor when the called deployment has one, a global
interceptor included. Budget spend sits on model rows only, so today such a consumer can name only the model.

## What Changes

- Every analytics row gets `root_deployment`, right after `parent_deployment`: the deployment or route the client
  called in the request that started the chain. It is the first entry of the chain's execution path that is not an
  interceptor.
- Every row of one request carries the same value. That covers the root row, the rows of calls an application or a
  plugin makes, an alias's target pass, a decided pass and its router row, error rows, and the row of a background
  Responses job.
- A row of a root request that names no deployment or route, such as a call to an unknown deployment, has no
  `root_deployment`.
- `deployment`, `parent_deployment` and `execution_path` are unchanged.

Out of scope:
- Consumers. The spend breakdown of a budget in the user portal moves to the new field in its own change.
- Writing the root into the per-request key or the background job record.
- Passes that write no row (interceptor passes).

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `analytics-log`: adds the requirement "Root deployment in the analytics row".

## Impact

- Motivation: internal request EPMDIAL-8122. The spend of a spending budget should show under the deployment the user
  called, not under the model that served the call. This change covers the field Core writes; consumers are out of
  scope.
- Code: `server` module only (the analytics row and its JSON writer).
- Records: a new optional field in the analytics row. The per-request key and the background job record are unchanged.
- Release: budget fields first appear in the analytics row in 0.51. The field should reach `release-0.51` before
  0.51.0, so that every row a budget breakdown reads carries it; a backport PR follows the merge.
- Dependency: a consumer that maps the row's fields to its own columns shows `root_deployment` only after it maps the
  new field. That work is outside this PR.
