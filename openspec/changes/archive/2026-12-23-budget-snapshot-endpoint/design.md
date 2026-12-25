# Design

## Context

Each instance keeps the whole config in memory: a full rebuild reads the files and every stored record, about once a
minute (`config.reload`), and an API edit changes one record in place, on the writing instance at once and on the others
through a Redis event. From the policies, assignments, packages and keys Core derives an index of budget instances, which
the budget check reads. Storage returns an edit time with each record, but Core uses it for none of these types and drops
it. A failed rebuild leaves the last good config in place and only logs, so an instance can stay stale with no sign of it
in any answer. Everything under `/v1/admin/*` needs the admin role, which also allows every config write.

## Decisions

### D1. The snapshot comes from the budget index in memory, not from storage
The index is what the budget check uses, so the answer is what Core applies: a withdrawn or skipped budget is absent, and
a key's derived budget is present. The config state is one immutable object read once, so the parts agree.
**Rejected: read the stored records on each call** - it reads every record every few minutes, repeats the derivation, and
can report a budget that Core skipped.

### D2. Edit times are kept beside the config, not inside the records
The published config state gains a map of edit times for policies, assignments, packages and keys, filled by the rebuild,
the replica event and every write path, and replaced together with the config.
**Rejected: an ignored `updatedAt` field on each class, as `Key.uid`** - a policy, assignment or package body with an
unknown field is refused with 400; an ignored field would make a body with `updatedAt` pass silently.
**Rejected: a stored field** - an older Core refuses a record with an unknown field.

### D3. A budget's `updatedAt` is the latest of its records, and `null` when one is unknown
A limit changes with the policy, the expiry with the assignment, so the latest edit is when the budget last became what it
is. A file key's binding has no edit time, and the policy's time alone would claim a start that may be wrong.
**Rejected: the known times only** - a rebind in the file would be dated to an old policy edit.
**Rejected: count package edits too** - packages carry their own `updatedAt` and are copied as their own table.

### D4. `configBuiltAt` is the start of the rebuild
Records are read during the rebuild, so an edit just after the start may be missed; the start is the time up to which the
answer is surely complete.
**Rejected: the end of the rebuild** - it makes the config look newer than what it read.

### D5. A separate read rule, off by default
`access.budgetReader.rules` opens this one route. The reader is a background job, and its key must not be able to write
config. Budgets hold names and subjects, so nobody gets access by upgrading.
**Rejected: reuse `access.globalReader`** - it also reads every user's private files and conversations.
**Rejected: a default role `budget-reader`** - an installation that already has such a role would open the route unasked.

### D6. Windows reach back 12 months and are named by local date
ADAS keeps the usage log for one year, so 12 months before the current one cover every stored call. The name stays the
same when the schedule changes, so a copy keyed by period and name is corrected instead of duplicated.
**Rejected: a query parameter for the range** - a `pull` pipeline's path allows no query string.
**Rejected: the start time as the key** - a changed reset time would leave the old windows beside the new ones.

### D7. Field names are camelCase
The policy records, `GET /v1/user/budgets` and the system export manifest (`formatVersion`, `createdAt`) use it.
**Rejected: `format_version` and `config_built_at` as in the ADAS plan's example** - the plan itself has `updatedAt` for
the records, so one answer would mix two styles. The `pull` declaration names its fields, so it only has to match.

### D8. The answer is built off the event loop
An answer can hold tens of thousands of budgets. It is built and turned into JSON on the task executor, and only the write
runs on the event loop.
**Rejected: answer from the event loop as the other in-memory admin reads do** - those are small; this one could delay
every other request of the instance.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| `GET /v1/admin/spending-limits` | 404 | the snapshot | budget-snapshot: Snapshot of the running config |
| Access under `/v1/admin/*` | admins only | this route also for `access.budgetReader.rules` | budget-snapshot: Who may read the snapshot; config-store: Admin role for config |
| Edit time of policies, assignments, packages, keys in memory | dropped | kept | budget-snapshot: Time of the last edit |

## Effect per request

None on model calls: no budget check, header or cost step changes. One snapshot reads no Redis and no blob. A rebuild and
a config edit make no extra storage call, because the edit times come with metadata they already receive; they keep one
number per policy, assignment, package and key. Time and size of a 50,000-budget answer are measured in task 3.6.

## Risks / Trade-offs

- [A system import restores the stored edit times of the archive, so a restored budget can have an older `updatedAt` than
  the version ADAS already holds, and the plan's rule "ignore an older `changed_at`" would then ignore it for good] →
  Core reports what is stored; ADAS needs a rule for this in phase 2, for example to accept the older record when the
  second fetch still shows it, dated by when ADAS saw it.
- [A key's `updatedAt` also moves when only its secret or roles change] → ADAS compares the fields it copies, and must
  not count `updatedAt` alone as a change.
- [Past windows follow today's schedule, not the one in force then] → Core keeps no history of the schedule.
- [With a reset time inside the hour that daylight saving skips (02:30 in `Europe/Warsaw`), the calculator ends that
  day's counter window at 03:30 the next day, while the next window starts at 02:30] → the snapshot uses 02:30, so its
  windows stay gapless; the counters are left as they are.
- [Core refuses an assignment named `key:<name>` but not a self-applying policy named so, which then shares its `id` with
  the budget of that key] → the entries differ in `origin`; refusing such a policy is a separate change.
- [Two instances can differ for a moment after an edit] → known to the plan, which reads twice.

## Migration Plan

Optional and additive: nothing changes until someone calls the route. To let a job read it, set
`access.budgetReader.rules` and give its API key the matching role. In `shadow` and `enforce` a new key must be bound to a
budget like any other, also when it never calls a model. Enable the ADAS pipeline only after every instance runs this
version; an older one answers 404. Rollback: none needed, nothing new is stored.

## Code map

- Route: `RouteTemplate.java` (beside `ADMIN_PLUGIN_PROVIDERS`), `ControllerSelector.java`; new
  `BudgetSnapshotController`, following `AdminPluginProvidersController.java:handle` for `@ApiOperation` and the 403.
- Build: new `BudgetSnapshotBuilder` and `data/BudgetSnapshot` records with no `NON_NULL` rule. Respond with
  `ProxyContext.java:respond(int, Buffer)` after setting the content type, so neither the JSON nor its bytes are made on the
  event loop.
- Index: `CostObjectIndex.java:getCostObjects`, `getInstances` (caps included), `getUnscopedCaps`; new
  `CostObjectIndex.listInstances` joining them. `BudgetInstance.java:displayName`, `packages` (the `objects` list),
  `attachedTo`. A key's instance has an assignment whose subject source is `PolicyAssignmentValidator.KEY_SOURCE`, its
  target being the key id; the name prefix `key:` alone does not tell it.
- Ids: a policy and an assignment cannot share a path (`PolicyService.java:checkPolicy`, `checkAssignment`); the
  `key:` prefix is refused for assignments only (`PolicyAssignmentValidator.java:validateAssignmentPath`).
- State: `ConfigState.java` gains the edit times by type and map key, and the rebuild time. Published in
  `MergedConfigStore.java:rebuildMergedConfig`, `applyBatch`, `applyEntityWriteLocked`, `applyEntityDeleteLocked`,
  `applySettingsWrite`, `applySettingsDelete`; the last two and every single edit pass the rebuild time on.
- Edit times in: `ResourceItemMetadata.getUpdatedAt` from `ResourceService.java:listResources` (rebuild) and
  `getResourceWithMetadata` (`MergedConfigStore.java:applyReplicaEvent`), and from the write result in
  `PolicyController.java:handlePut`, `ConfigResourceController.java` (the PUT that calls `applyEntityWrite`, for packages
  and keys) and `ConfigApplyService.java` (policy, assignment, `applyManagedEntity` for packages, `applyKey`).
  `EntityChange.java` carries the time; it is `null` for the types that keep none. Kept only when the change is applied.
- Restored times: `AdminSystemImportService.java` writes the archive's user metadata, `updated_at` included.
- Access: `AccessService.java:globalReaderRules`, `hasGlobalReaderAccess` (the pattern to follow, off when empty),
  `hasExplicitAdminAccess`; `RuleMatcher.java:match` lets everyone in on an empty list, so the empty check comes first.
- Windows: `CalendarWindowCalculator.java:currentPeriodStart`; an end is the start of the next window, not
  `nextPeriodStart`.
- Counts: `ConfigState.invalidEntities`; `KeyValidator.java:findUnboundKeys` has the rule for a migrated file key.
- Migrated file key: `MergedConfigStore.java:applyChangeInPlace` takes the id from the file key with
  `releaseFileKeyIdsHeldByBlobKeys`, as a rebuild does; otherwise the index holds the key's budget twice until the next one.
- Tests to extend: `MergedConfigStorePartialUpdateTest`, `MergedConfigStoreReplicaUpdateTest`,
  `MergedConfigStorePolicyTest`, `AccessServiceTest`; `BudgetDiscoveryApiTest` for the set-up of an API test.
