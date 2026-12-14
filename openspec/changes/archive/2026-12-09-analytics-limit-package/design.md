# Design

## Context

The budget check keeps its result on the context as a `BudgetCheck`, which the row writer reads, and an error row built
after a refusal reads the same one. A `paid` check carries the paying budget; an `exhausted` one carries nothing about
the budget that decided, although the check knows it: it picks the budget or cap whose window sets the `retry-after`.
The package a budget covers by is lost when `CostObjectIndex.build` expands `@name` into the package's members. The
context already holds the id of the API key of a call, also for a per-request key: `ProxyContext.getKeyId` is `Key.getId`,
or null for a JWT caller and for a key with no id. A row has caller attributes at its top level: `project`, and `user`
with the user's hash. A background Responses job writes its row later, from a record in Redis that holds the request's
attributes but not the key.

## Decisions

### D1. `keyId` goes right after `user`, as a string, for every call of an API key

A place near the user hash and `project`: `user` and `keyId` are two ways to name a caller. The rows have fixed positions
for `spending_limits` (after `project`) and `cost_object` (after `spending_limits`); putting `keyId` after `user` leaves
those requirements as they are. The value is the key's id as a string, and the name says it is an id. It is written on
every row of a call by a key, because it names the caller, not a budget outcome.

**Rejected: inside `spending_limits`, only for a refusal by the key's bound budget** - the key names a caller, and the rows
of every other outcome of the key would stay anonymous.
**Rejected: right after `project`** - it would move `spending_limits` and `cost_object` in every row.
**Rejected: an object `{"id": ...}`** - the field holds one value, so the name `keyId` carries what the object would.

### D2. The key comes from the context, and the job record carries it

The key is read from `ProxyContext.getKeyId`, not from the budget check, so a call that no budget checks still names its
key. The background job record gets a nullable `keyId` like the other attributes of the request, as `upstreamId` was
added by an earlier change; a record written by an older Core has none, and its row names no key.

**Rejected: leave the row of a job without a key** - the job's own row is the one an analyst joins on.

### D3. The package is resolved when the check is made

The check already holds the paying budget, the matched object and the config it ran on. Resolving there gives the
package of the config the decision used; the row writer has no config, and a hot reload between the check and the write
could name another package. The check passes the coverage chain it already built to the lookup.

**Rejected: resolve in `GfLogStore` when the row is written** - it needs the config in the writer and can disagree with the check.

### D4. `BudgetCheck` names its component `packageName`

It holds the package of a `paid` row as well as of an exhausted one, so a name with `limit` in it would mislead.

**Rejected: `limitPackage`** - it reads as the package of a limit that was reached.

## Differences from today

None: the change only adds members to rows and one field to a stored record; no existing member, status, header or
counter changes.

## Effect per request

| | Today | After |
|---|---|---|
| Paid model call | no package work | one in-memory lookup of the paying budget's package: it returns at once for `"*"`, and otherwise reads the few terms of the policy's `object` |
| Refusal | no package work | the same lookup for the budget or cap that decided |
| Row of an API-key call | no key | one short member written |
| Redis, blob | unchanged | unchanged; the job record is one string longer |

Measured by a throwaway loop over the lookup itself: about 2 ns for `"*"`, 40 to 60 ns for a list of names, about 1
microsecond for a budget that names a package. The coverage chain the check already built is passed in, so the lookup
builds no chain of its own.

## Risks / Trade-offs

- The lookup of a package budget costs about a microsecond on every call it pays; a model call takes milliseconds.
- A key's id is written in clear, as `project` is. It is an identifier, never the secret.
- A job started before the upgrade has no key in its record, so its row has none.

## Migration Plan

None: the job record's new field is nullable, and a pod of the older version ignores it.

## Code map

- `BudgetCheck` - component `packageName`; `paidBy(payer, packageName)` and `exhausted(packageName)`; the four-argument constructor kept for `OFF`, `started` and `noBudget`.
- `BudgetEnforcer.next`, `BudgetEnforcer.Outcome` - keep the `BudgetInstance` that set `reported` (budget or attached cap); `checkStandaloneCaps` keeps the cap that sets `resetAt`.
- `BudgetEnforcer.checkBudgets`, `pickAndReport` - build the coverage chain once and pass the resolved package to `started.exhausted(...)` and `paidBy(...)`.
- `EffectiveBudgets.resolveLimitPackage(instance, chain, packages)` - next to `resolveMatchedObject`, which it reuses: `null` for `"*"`, or when the matched object is in the policy's `object` by name; else the first, by name, of `PolicyObjectSet.packageNames` whose `PolicyPackage.getDeployments` has it. Package-private. Packages from `Config.getPackages`.
- `AnalyticsLogContext.from(ProxyContext, String)`, `from(BackgroundJobRecord, ...)` - a `keyId`, from `ProxyContext.getKeyId` and from the record.
- `BackgroundJobRecord` - a nullable `keyId`, set from `ProxyContext.getKeyId`, absent from a record an older Core wrote.
- `GfLogStore.append(AnalyticsLogContext, LogEntry)` - `PACKAGE_KEY` after `OUTCOME_KEY` in `spending_limits`; `KEY_ID_KEY` after the `user` object, escaped, when `keyId` is not null, via `appendField`.
- `RouterDecisionFlow` - unchanged: it restores the refused candidate's `BudgetCheck` whole.
- Tests: `GfLogStoreTest`, `LogStoreTest`, `EffectiveBudgetsTest`, `BackgroundJobServiceTest`, `BudgetPackageAnalyticsLogApiTest` (`budget-chain-coverage.json`, `api-key-budgets.json`).
