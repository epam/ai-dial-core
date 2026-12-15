# Design

## Context

Today every policy is a budget. A budget instance is an assignment of a budget policy, or a self-applying one, and
`BudgetEnforcer` resolves the payer (indication, default, walk) and `BudgetCounterStore.load` lists the rows of the
caller's slice under the budget. After the call `charge` adds the cost to one row. `attachedTo` is a policy field the
validator rejects, `PolicyKind` has only `BUDGET`, and `EffectiveBudgets` already skips any instance whose kind is not
a budget. Caps add a gate that is read, never paid from: a standalone cap is read before the payer is resolved, an
attached cap is read as part of the payer it hangs on, and a cap is charged only when a budget pays. A call touches
Redis once more per effective cap, and not at all when no cap is configured.

```mermaid
sequenceDiagram
    participant Client
    participant Core
    participant Redis
    participant Upstream
    Client->>Core: call to a model
    Core->>Redis: read the rows of each effective standalone cap
    Core-->>Client: 429 cap_exhausted when a cap has no room
    Core->>Redis: read the payer's rows and its attached caps' rows
    Core-->>Client: 429 budget_exhausted when the payer or a cap has no room
    Core->>Upstream: forward the call
    Upstream-->>Core: answer
    Core->>Redis: charge the payer and every effective cap
    Core-->>Client: answer
```

## Decisions

### D1. A cap is a policy of kind `cap`, and attaching it is a field of its assignment
`PolicyKind` gets `CAP`. A cap policy says what the cap covers and how much; an assignment of it says who and, with
`attachedTo`, which budget instance it hangs on. So one cap policy ("no more than $500 on opus") can be attached to
many budgets, as one budget policy is assigned to many users. The policy field `attachedTo` stays refused, now with
"belongs to the assignment", and moves to the assignment's own fields. The host is an instance id: the path of an
assignment or of a self-applying budget policy, in the assignment's cost object.
**Rejected: `attachedTo` on the policy** - a cap policy would name one host policy, and the policy could not be shared;
the issue also says a standalone cap is bound by "an assignment without `attachedTo`".
**Rejected: a separate cap resource type** - a new route, storage type, manifest kind and config entity for what a
policy kind already says.

### D2. A cap keeps one row per slice, read with one `GET`
`platform/limits/<costObject>/budgets/<host>/caps/<cap>/<per-key>[/<object>]/costs`, and the two standalone layouts of
the spec. There is no model folder: a cap has no per-model report, so its slice is one `BudgetCounter` that the check
reads with one `getResource` and the charge updates with one `computeResource`. The `<cap>` element is the instance
key, as for a budget.
**Rejected: rows split by model, as a budget's** - each check would list a folder per cap for a split nobody reads.
**Rejected: one listing of `budgets/<host>/` for the host and its caps** - the listing is recursive, so a per-user host
would read every user's rows on every call.

### D3. The effective caps are decided at the check and carried to the charge
`BudgetPayer` gains the list of effective caps (the attached caps of the payer and the standalone caps), each with its
matched object. `charge` adds the cost to the payer's row and to each cap's row. A call no budget pays has no payer, so
it charges no cap. This keeps the charge on the slices that were checked, as D2 of the per shapes change did for the
matched object.
**Rejected: recompute the effective caps at charge time** - a config reload between the check and the charge could
move a call's cost to caps that never checked it.

### D4. A cap's subject is matched as attested, and `TRUE` reaches keys
`EffectiveBudgets` matches a cap's subject with `isCostObjectAttested` true, so a `TRUE` rule reaches every call in the
cap's scope, also when the cost object came from a header, and it reaches an API key caller, which a budget's `TRUE`
rule does not. A cap only refuses; the attestation rule exists so that a header cannot make a call someone's payer, and
the key rule so that a key is paid by its binding alone. Without this, a call that names the cost object by header, or
one made by a key, would escape a ceiling over the cost object. Other rules follow the caller: a key is reached by
`roles` rules only (a `key` rule cannot be written).
**Rejected: apply the budget's rules to caps** - a caller could step round a ceiling by sending `X-DIAL-COST-OBJECT`, and
a ceiling "over every IMF call" would not count keys.

### D5. A cap with no room makes its host's candidate dry
In `pickPayer`, `next` computes a candidate's dry windows from the host's usage and from each effective attached cap's
usage. A dry cap is a dry window: the candidate does not pay and the walk goes on; the reset instant is the latest
reset of every dry window of the host and its caps, as `next` computes it for the host's two windows today. The
indicated and default payers are one-candidate lists, so they fall out as `budget_exhausted`. Standalone caps get their
own step in `checkBudgets`, before `resolveIndicated` and `resolveUnindicated`, with the refusal `CAP_EXHAUSTED`.
**Rejected: attached caps as candidates of their own in the walk** - a cap never pays, so it would need a rule to say
it cannot be picked.
**Rejected: check standalone caps after the payer** - the issue says before, so that a call with no budget, or an
indicated one, cannot pass a ceiling.

### D6. A cap with no cost object applies by itself, and `caps` is reserved
A cap policy that pins its subject applies by itself, in its cost object's folder or, with no `costObject`, in none; an
assignment of it is a 422, since the same cap would have two instances. A cap that pins no subject is assigned like a
budget, and the assignment gives it a cost object. So a cap with no cost object always pins its subject.
`Policy.isSelfApplying` becomes kind-aware: a budget needs subject and cost object, a cap needs a subject. The counter
layouts put `caps` beside cost object folders and beside per-keys, so `caps` is refused as a cost object or folder, and
a subject whose id is `caps` is stored as `%63aps` as `_` is stored as `%5F`.
**Rejected: let a cap with no cost object be assigned into an arbitrary folder** - the folder would mean nothing, and
`<cap>` would need two path elements.
**Rejected: tell the counter layouts apart by depth only** - a per-object budget row with six folders already looks like
an attached cap's row.

### D7. The kind of a stored policy is fixed, and a host cannot vanish under a cap
`checkPolicy` refuses a write that changes `kind` of a stored policy. A cap's assignment is checked against its host in
`checkAssignment`, and the rebuild drops a cap whose host is missing. `deleteAssignment` and `deletePolicy` refuse
with 409 while an assignment names the instance in its `attachedTo`, as `requirePackageUnreferenced` does for
packages; the caller holds the admin bucket locks.
**Rejected: delete the attached caps with their host** - the issue says a deletion is rejected, and a silent cascade
removes limits an admin did not name.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| `kind` of a policy | `budget` only | `budget` or `cap`, fixed once stored | Cap policy |
| `attachedTo` | policy field, rejected | assignment field; refused on a policy | Attached cap |
| cost object or folder named `caps` | accepted | refused | Standalone cap |
| subject id `caps` | stored as is | stored as `%63aps` in budget rows | Cap counter rows |
| `cap_exhausted` | defined, never raised | 429 for a standalone cap | Used-up cap refused with 429 |
| Order of checks | payer ladder | caps, ladder, attached caps in the payer step | Order of the checks |

## Effect per request

| | Today | After |
|---|---|---|
| No cap configured | one listing per candidate, one row write per charge | the same: caps come from the in-memory index |
| Effective standalone cap | none | one `getResource` before the payer, one `computeResource` on a paid call |
| Effective attached cap | none | one `getResource` per candidate loaded, one `computeResource` on a paid call |

Measured in `BudgetCounterStoreTest` by counting the resource-service calls of a cap read (one `getResource`, no
listing) and of a cap charge, and in `BudgetEnforcerTest` by checking that a cap outside the call's chain is never
loaded. The cost grows with the number of caps that are effective for a call, so operators
should keep that number small.

## Risks / Trade-offs

- **Rolling upgrade.** An older pod cannot parse `kind: "cap"`, so it drops a cap as an invalid entity or fails the
  rebuild, by `config.onInvalidEntity`. Write caps only after every pod runs this version.
- **A cost object named `caps` that exists today** becomes an invalid entity on the next rebuild. A task checks for it
  and the release notes say so.
- **Overshoot.** A cap, like a budget, can go over by one call, since the charge comes after the call.
- **Keys.** The budget a key is bound to is derived from the key, not stored, so no cap can be attached to it; a
  standalone cap reaches a key by `TRUE` or by `roles`.
- **Reporting.** A cap is not listed in `budgets[]`, and a successful answer's spend headers show the budget only. A
  client sees a cap only as a refusal.
- **A subject `%63aps`** shares the row of a subject `caps`, as `%5F` does for `_`; no identity provider is expected to
  issue it.

## Migration Plan

None for stored data: no record changes shape, and budget rows keep their paths. Run the new kind after every pod is
upgraded. A cost object named `caps` is renamed before the upgrade.

## Code map

- `Policy.java:isSelfApplying`, `attachedTo` - kind-aware self-application; the field stays reserved.
- `PolicyKind.java` - add `CAP`.
- `PolicyAssignment.java` - add `attachedTo`.
- `PolicyAssignmentValidator.java:validatePolicy`, `POLICY_ONLY_FIELDS`, `rejectPolicyFieldsOn`, `validateAssignment` -
  the cap rules, `attachedTo` moved to the assignment, the reserved `caps`.
- `BudgetInstance.java` - the host id of an attached cap; `CostObjectIndex.java:build`, `getInstances` - split caps from
  budgets, attached caps by host, caps with no cost object.
- `PolicyService.java:checkPolicy`, `checkAssignment`, `pinProblem`, `deletePolicy`, `deleteAssignment`,
  `requirePackageUnreferenced` (the pattern for the host check).
- `ConfigPostProcessor.java:validateSinglePolicy`, `validateSingleAssignment` - the same rules on rebuild.
- `EffectiveBudgets.java:resolve`, `resolveMatchedObject`, `isCovered`, `isSubjectMatched`, `isExpired` - add the caps'
  effective lists.
- `BudgetEnforcer.java:checkBudgets`, `pickAndReport`, `pickPayer`, `next`, `reject`, `charge` - the cap step, the dry
  host, the retry-after; `BudgetPayer.java`, `BudgetCheck.java` - carry the caps.
- `BudgetCounterStore.java:describeSlice`, `resolvePerKey`, `charge`, `read` - cap rows and the `%63aps` key; add a one-row
  read for a cap.
- `BudgetCounterSweepService.java:sweepRow`, `isLive` - cap rows and their liveness.
- `SpendingRefusal.java:CAP_EXHAUSTED` - already defined; `RateLimitResult.java` and the Messages and Responses
  controllers need no change: a 429 with spend caps is already answered in the route's exhausted format.
- `EffectiveCap.java` (new) - a cap and its matched object, carried on `BudgetPayer`.
- `docs/dynamic-settings/policies.md`, `docs/error_codes.md`, `docs/open_api_core.yaml`.
