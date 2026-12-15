# Design

## Context

A budget instance is one assignment of a budget policy, or a self-applying policy. Its spend sits in rows at
`<costObject>/budgets/<instance>/<user>/<model>/costs`. Before a call, `BudgetEnforcer` resolves the payer (the
indication, the default budget, or the priority walk), and `BudgetCounterStore.load` adds up every row under the
user's folder, whatever the model, and compares the sum with the policy's `cost`. After the call, `charge` adds the
cost to the row of the called model. `PolicyAssignmentValidator` accepts only `per: ["subject"]`, so the user is the
only thing a counter is shared by. `EffectiveBudgets.resolve` already finds the position of the chain that covers
the call (`PolicyObjectSet.indexOfFirstCovered`) to narrow the walk, but the position is dropped once the candidates
are picked. The sweep reads a row's budget instance from its path, and accepts only rows with five folders above.

## Decisions

### D1. `per` only changes the folders between the instance and the model
A shape adds or drops two optional folders: the per-key (`<subject>` or `_`) and, for the object shapes, the object.
`["subject"]` keeps its path, so M1 rows stay valid and nothing migrates. Pool and subject rows have five folders
above the row, object rows six, with the instance at the same place in both, which is all the sweep reads.
**Rejected: put the shape in the path** (`.../pool/...`) - it moves M1 rows or needs two layouts for one shape.
**Rejected: one row per slice with the model in its body** - a charge would rewrite a hot row for every model.

### D2. The matched object is read from the chain by one helper, for every way a payer is picked
`EffectiveBudgets.resolveMatchedObject(instance, chain)` returns the chain name at the budget's covering position (the
model for `"*"`). The walk, the indication and the default budget all pick a covering budget, so the enforcer calls the
helper with the call's chain wherever it loads or charges a payer, and `BudgetPayer` carries the result to `charge`, so
the check and the charge use one object. The candidate lists keep their type.
**Rejected: return the object with each candidate from `resolve`** - it changes the signature that the walk, the
indication and the default budget share, and every caller of it, for a value the chain already gives.
**Rejected: recompute it at charge time** - a config reload between the check and the charge could change what the
budget covers and split one call's check and charge across slices.

### D3. The pool key is `_`, a subject called `_` is stored as `%5F`
The per-key is encoded once into the path and decoded once into the stored key, so encoding `_` in the path cannot
keep it apart. A subject id that is exactly `_` is therefore written as the text `%5F` before the path is built, which
is stored as `%5F`. No other subject changes. A subject id that is literally `%5F` shares that row, which Risks
covers.
**Rejected: escape `%` in every subject** - it changes the path of M1 rows that hold a `%`.
**Rejected: a different pool key such as `__pool`** - the issue fixes `_`, and the key must not be a legal subject
more often than `_` is.

### D4. The object shapes read only the matched object's folder
For `["object"]` and `["subject", "object"]`, `load` lists `<per-key>/<object>/` and sums its rows, so a call is
checked against the slice it will be charged to. For `["subject"]` and `[]` it lists the per-key folder, as today. The
`cost` amount is the amount per slice for the object shapes, with no separate field: the policy's reading of `cost`
follows its `per`.
**Rejected: a `perObject` amount field** - a config field for something the shape already says, and the policy
record would hold two amounts that can disagree.

### D5. Stats report slices as entries, one per object
The pool needs no new shape: its entry shows the pot's `used`. An object-shape budget has no single `used`, so
`budgets[]` gets one entry per object, with `per` and `slice`. The objects are the names the policy lists (a package
replaced by its members), plus, for `"*"`, the objects that have rows in the current windows, because a wildcard has
no list to show.
**Rejected: one entry with a map of objects** - changes the entry shape that clients read for every budget.
**Rejected: only objects with rows** - a client could not show the slice a caller has not yet used.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| `per` accepted | `["subject"]` only | four shapes, in order | Policy per shapes |
| `["subject"]` row path and check | per user | unchanged | Counter rows follow the per shape |
| `budgets[]` of an object-shape budget | not possible | one entry per slice, with `per` and `slice` | Budgets in the user stats |

## Effect per request

None for `["subject"]`: the same one folder listing per candidate and one row write per charge. The other shapes
cost the same: a pool lists its single folder, an object shape lists one object folder. The stats endpoint lists one
folder per slice entry instead of one per budget; it is not on the call path.

## Risks / Trade-offs

- **Editing `per` of a policy that has counters** is not migrated: rows written under the old shape stay where they
  are and are not read as the new shape's slice, so the slice starts from zero, and the sweep deletes the old rows
  once their windows close. A pool and a `["subject"]` budget have rows at the same depth, so the new shape's listing
  must not read the old shape's folders (a task checks it). Operators should create a new policy instead; the docs say so.
- **A subject id that is literally `%5F`** shares the row of a subject `_`. Subject ids come from the identity
  provider's claim and none is expected to be that text.
- **A model or object name that cannot form a path** (a slash, a control character, a brace, a double quote) fails the
  same way a model name does today; the check refuses before any storage call.

## Migration Plan

None: `["subject"]` rows keep their path and no stored record changes shape. Rolling upgrade: an older pod refuses
a policy with a new `per` on write, and reads it as an M1 shape if it was written by a newer pod, so run the new
`per` shapes only after every pod is upgraded.

## Code map

- `PolicyAssignmentValidator.java:validatePolicy` - the `per` check; replace the single accepted value with the four
  shapes (a constant per shape) and one message.
- `Policy.java:getPer` - the field; no change.
- `BudgetCounterStore.java:describe`, `load`, `loadBlocking`, `charge` - the path builders; add the per-key and
  object folders, and the `_` / `%5F` rule.
- `BudgetCounterStore.java:read` - sum the rows of the listed folder.
- `BudgetPayer.java` - add the matched object; `BudgetEnforcer.java:charge` passes it.
- `EffectiveBudgets.java:resolveMatchedObject` - the matched object, next to `resolve` and `isCovered`.
- `BudgetEnforcer.java:resolveIndicated`, `resolveUnindicated`, `pickPayer`, `next`, `collectStats`, `readSpendCaps`.
- `PolicyObjectSet.java:indexOfFirstCovered`, `names` - the matched object and the objects a budget names.
- `BudgetInstance.java:isPerObject` - whether `per` has `object`.
- `BudgetCounterSweepService.java:sweepRow`, `ROW_FOLDERS` - accept five or six folders.
- `data/BudgetStats.java` - add `per` and `slice`, omitted when null.
- `RateLimiter.java`, `BaseDeploymentPostController.java` - where the payer is charged; check the object reaches it.
