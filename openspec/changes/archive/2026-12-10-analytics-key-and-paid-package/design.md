# Design

## Context

The budget check keeps what it found on the context, and the row writer reads it for `spending_limits`: the outcome, and
the budget that paid. The previous change added to that check the package of an exhausted budget, and the id of the
bound key that was refused. The writer put both inside `spending_limits`. A row also has caller attributes at its top
level: `project`, and `user` with the user's hash. The review wants the key there, and the package also on paid rows.

## Decisions

### D1. `keyId` goes right after `user`

The review asks for a place near the user hash and `project`. `user` and `keyId` are two ways to name a caller, so they
sit together. The rows have fixed positions for `spending_limits` (after `project`) and `cost_object` (after
`spending_limits`); putting `keyId` after `user` leaves those requirements as they are.

**Rejected: right after `project`** - it would move `spending_limits` and `cost_object` in every row.

### D2. The package is resolved when the check is made

The check already holds the paying budget, the matched object and the config it ran on. Resolving there gives the
package of the config the decision used; the row writer has no config, and a hot reload between the check and the write
could name another package.

**Rejected: resolve in `GfLogStore` when the row is written** - it needs the config in the writer and can disagree with the check.

### D3. `BudgetCheck` names its components `packageName` and `keyId`

`packageName` now holds the package of a `paid` row as well, so `limitPackage` is a misnomer; `limitKey` is renamed to
match. The two stay on the check, and the writer places `keyId` at the top level.

**Rejected: keep `limitPackage` and `limitKey`** - they read as the package and key of a limit that was reached.

## Differences from today

| What | Today (this PR before the change) | After | Requirement |
|---|---|---|---|
| `package` of a `paid` row | none | the paying budget's package | Package of the budget in the analytics row |
| Place of the key | `spending_limits.key` | top-level `keyId` after `user`, same string value | Key of an exhausted bound budget in the analytics row |

## Effect per request

| | Today | After |
|---|---|---|
| Paid model call | no package work | one in-memory lookup of the paying budget's package: it returns at once for `"*"`, and otherwise reads the few terms of the policy's `object` |
| Refused call of a bound key | the key inside `spending_limits` | the same value, written at the top level |
| Redis, blob | unchanged | unchanged |

Measured by a throwaway loop over the lookup itself: about 2 ns for `"*"`, 40 to 60 ns for a list of names, about 1
microsecond for a budget that names a package. The coverage chain the check already built is passed in, so the lookup
builds no chain of its own.

## Risks / Trade-offs

- A consumer that already reads `spending_limits.key` must read `keyId`. The field was never released.
- The lookup of a package budget costs about a microsecond on every call it pays; a model call takes milliseconds.

## Migration Plan

None.

## Code map

- `BudgetCheck` - rename `limitPackage` to `packageName` and `limitKey` to `keyId`; `paidBy(payer, packageName)` and `exhausted(packageName, keyId)` next to `exhausted()`.
- `BudgetEnforcer.pickAndReport` - the paid branch calls `resolveLimitPackage` on `outcome.payer.instance()`; the exhausted branch keeps passing the bound key's id.
- `EffectiveBudgets.resolveLimitPackage` - unchanged.
- `GfLogStore.append(AnalyticsLogContext, LogEntry)` - stop writing `key` in `spending_limits`; write `"keyId":"<id>"` after the `user` object, escaped, when the check has a `keyId`.
- Tests: `GfLogStoreTest`, `LogStoreTest`, `BudgetPackageAnalyticsLogApiTest`.
