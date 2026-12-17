# Proposal

## Why

A client that wants a user's budgets with both their ids and their policies must call `GET /v1/user/budgets` and
`GET /v1/user/limits`, then join the entries by `costObject`, `displayName` and `packages`, which is ambiguous when two
assignments share them. Making `/v1/user/budgets` complete leaves one place to read budgets.

## What Changes

- `GET /v1/user/budgets` adds the top-level `costObject` and, in each entry, `policy` and `priority`.
- `budgets[]` of `GET /v1/user/limits` and `GET /v1/user/usage` is marked deprecated in the OpenAPI document. It is
  returned unchanged.

## Capabilities

### Modified Capabilities

- `budget-discovery`: entry fields and a new requirement for the caller's cost object.
- `user-limits`: a new requirement that `budgets[]` is deprecated and unchanged.

## Impact

- Issue [epam/ai-dial-core#2523](https://github.com/epam/ai-dial-core/issues/2523): points 1 and 2. Point 3, removing
  `budgets[]`, is a later release and a later change.
- Out of scope: `object` in the entries (`packages` carries the same terms), any change to `budgets[]` itself.
