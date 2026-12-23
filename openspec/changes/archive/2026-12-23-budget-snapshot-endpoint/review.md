# Review

## What shipped

- `GET /v1/admin/spending-limits`: the budgets, caps and packages of the config the instance holds in memory, with counts, the reset schedule, the
  day and month windows and the age of the config. Built by `BudgetSnapshotBuilder` and serialized on the task executor.
- `access.budgetReader.rules`: who reads it besides admins. No default; closed when missing or empty, and to per-request keys.
- `ConfigState` keeps the edit time of each policy, assignment, package and key, and the start of the last successful rebuild. A single write, a
  replica event and an applied batch carry the edit time of the stored record; a rejected change keeps the old one.
- `README.md`, `docs/dynamic-settings/policies.md` and the generated `docs/open_api_core.yaml`.

## Measurement

50,000 assigned budgets of one policy in 500 cost objects, in memory, no HTTP (throwaway test, 10 rounds, JDK 25, a developer's Mac):

| | First round | Later rounds |
|---|---|---|
| Build | 49 ms | 29 to 49 ms |
| Serialize | 53 ms | 33 to 38 ms |

The body is 23 MB, about 460 bytes a budget, uncompressed.

## Verification

- `checkstyleMain checkstyleTest`: clean.
- `:config:test` (306), `:openapi-generator:test` (122): pass.
- `:server:test --tests` for `BudgetSnapshotApiTest`, `BudgetSnapshotBuilderTest`, `MergedConfigStore*Test`, `AccessServiceTest`, `PolicyApiTest`,
  `PackageApiTest`, `AdminApplyApiTest`, `BudgetDiscoveryApiTest`, `KeyBudgetBindingApiTest`, `BudgetCapsApiTest`, `AdminAccessHttpTest`: pass.
- `npx -y @fission-ai/openspec@1.14.3 validate --all --strict`: passes.
- The full suite was not run locally; it runs in CI.

## Drift from design.md

- The build is a static `BudgetSnapshotBuilder` in `limiter/budget`, where the design named a `BudgetSnapshotService`: it holds no state. The
  design and the tasks now use that name.
- Amounts are written without trailing zeros, and without an exponent up to 18 zeros (a larger one keeps it, or `1e999999999` would fail the answer), so that the instance that wrote a policy and one that read it back give the same text.
- A file key moved to the API gives up its `id` at once, not at the next rebuild: until then its budget was in the index, and so in the snapshot, twice.
- A new controller must be listed in `AnnotationEndpointCollector` of `openapi-generator`; the code map did not say so.
- The test of a rejected change (task 1.3) is in `MergedConfigStorePolicyTest`, which has the policies for it, not in
  `MergedConfigStorePartialUpdateTest`.
- With a reset time inside the hour that daylight saving skips, `CalendarWindowCalculator.currentPeriodStart` also moves the start of the day
  before for the minutes between the change of the clock and the reset. The snapshot's windows do not; the counters are left as they are.

## Not done

None.
