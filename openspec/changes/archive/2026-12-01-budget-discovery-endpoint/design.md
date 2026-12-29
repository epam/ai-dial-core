# Design

## Context

`GET /v1/user/limits` and `/v1/user/usage` already list `budgets[]`: one entry per slice of every budget a JWT caller
holds, read from the budget counters. They report nothing for an API key, give no value to put in `X-DIAL-BUDGET`, and
leave out caps and the caller's default. A call indicates its payer with that header, falls back to the caller's
default budget, and then to the priority walk when `autoBudgetSelection` is on. The default is a private record in the
caller's bucket. A key is bound to one budget instance, `<costObject>/key:<name>`. Policies already have a
`displayName`; assignments refuse one. The new endpoint reads the same index and counters and writes nothing.

## Decisions

### D1. One entry per instance, with `windows` or `slices`
A client picks a budget, so the entry is the budget. A budget that counts per object gets `slices`, each with its own
`windows`, in place of `windows`; caps use the same two shapes. The slice lookups of `/v1/user/limits` are reused.
**Rejected: one entry per slice, as `/v1/user/limits`** - the client would group them again to show one choice.

### D2. The endpoint sits in `LimitController` and a `BudgetEnforcer` method beside `collectStats`
Both read the same counters for the same caller, and `collectStats` also gets `packages`. The caller is resolved as the
budget check resolves it, so a key and a per-request key need no second path.
**Rejected: `UserInfoController`** - the issue lists it, but `/v1/user/info` is identity only and nothing there
changes. **Rejected: a new controller** - one more class for a single read.

### D3. `packages` is the policy's `object` terms as written
Sorted, `@name` for a package, a deployment name, or `*`. No package record is read, so a missing package needs no
error path and a package's members cannot leak. **Rejected: package names without `@`** - a package could not be told
from a deployment. **Rejected: resolving through the package records** - one more read per entry, and the members are
what must stay hidden.

### D4. One display name rule for both endpoints
Assignment name, else policy name, else the budget value. A shared helper keeps `/v1/user/limits` and the new endpoint
from giving one budget two names. **Rejected: keep the policy path as the fallback on `/v1/user/limits`** - the two
endpoints would disagree.

### D5. A key or per-request key never has a default marker
`default` is `false` and `defaultBudget` is `null`, as `PUT /v1/user/budgets/default` is closed to them (403): an
application must not act on the user's default. **Rejected: the root user's default for a per-request key** - it would
show a choice the application cannot make.

### D6. Caps are listed for the entry's cost object, whatever the model
Standalone caps of the cost object and of none that reach the caller, plus the caps attached to the entry, so an entry
is complete alone and a standalone cap repeats on each entry of its cost object. **Rejected: a top-level `caps`** -
the client would join them to entries.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| `displayName` fallback on `/v1/user/limits` and `/usage` | the policy path | the budget value, after the assignment's and the policy's names | user-limits: Budget display name |
| Assignment `displayName` | refused: "belongs to the policy" | accepted, optional | config-store: Assignment display name |
| `budgets[]` of `/v1/user/limits` and `/usage` | no `packages` | has `packages` | user-limits: Budgets in the user stats |
| `GET /v1/user/budgets` | 404 | the caller's held budgets | budget-discovery |
| Budgets of an API key | none anywhere | its bound budget on the new endpoint only | budget-discovery: Key callers |

## Effect per request

None on the call path: nothing in the budget check, the header handling or the cost pass changes, and the endpoint is
not called by them. The endpoint itself reads one counter row per window slice of each listed budget and cap, and the
default record once; a per-object budget reads the rows of its folder, as `/v1/user/limits` does. Measured by counting
Redis reads in the integration test for a caller with two budgets and one cap.

## Risks / Trade-offs

- The `displayName` fallback changes a value clients may show or key on. Clients must not use it as an identifier
  (documented already); the release note lists it.
- A caller with many budgets and per-object slices makes many reads. No pagination by design; the number of budgets a
  person holds is small.
- Standalone caps repeat across entries, so the answer grows with budgets times caps.

## Migration Plan

None. `displayName` on an assignment is optional and an older instance rejects it, so write one only after every
instance runs this version.

## Code map

- Route and handler: `data/RouteTemplate.java` (`USER_DEFAULT_BUDGET` is the neighbour), `controller/ControllerSelector.java`
  (the `get(RouteTemplate.USER_LIMITS ...)` registration), `controller/LimitController.java:getUserLimits` and
  `respondWithUserStats` for the executor and error handling; `limiter/RateLimiter.java:getUserStats` for the pattern the new
  `listUserBudgets` follows, as `budgetEnforcer` is private to it.
- Listing: `limiter/budget/BudgetEnforcer.java:collectStats`, `toBudgetStats`, `toStats`, `resolveCaller`;
  `limiter/budget/EffectiveBudgets.java:resolveInCostObjectForCaller`, `findHeldByCaller`, `resolveAll`,
  `isExpired`, `isSubjectMatched`; `limiter/budget/CostObject.java`.
- Caps: `EffectiveBudgets.java:resolveStandaloneCaps` and `resolveAttachedCaps` (both filter on the call's chain, so a
  chain-free variant is needed), `isEveryone`; `config/policy/CostObjectIndex.java:getStandaloneCaps`,
  `getUnscopedCaps`, `getAttachedCaps`.
- Counters: `limiter/budget/BudgetCounterStore.java:loadBlocking`, `loadSlicesBlocking`, `loadCap` (a blocking and a
  per-object variant for caps are new).
- Default: `limiter/budget/DefaultBudgetService.java:findDefault`; `controller/DefaultBudgetController.java:isForbidden`.
- Keys: `config/policy/CostObjectIndex.java:resolveKeyInstanceId`, `limiter/budget/BudgetCaller.java:resolveSubjectId`.
- Display name and packages: `data/BudgetStats.java`, `config/policy/Policy.java`, `config/policy/PolicyAssignment.java`,
  `config/policy/PolicyAssignmentValidator.java:POLICY_ONLY_FIELDS`, `config/policy/PolicyObjectSet.java:packageNames`.
- Not touched: `controller/UserInfoController.java`.
