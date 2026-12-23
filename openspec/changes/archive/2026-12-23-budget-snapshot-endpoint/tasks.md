# Tasks

## 1. Keep edit times and the rebuild time

- [x] 1.1 Add the edit times and the rebuild time to `ConfigState`, and the edit time to `EntityChange`; fill them in the rebuild and pass them through every other publication; verify in `MergedConfigStorePolicyTest`: times after a rebuild, rebuild time moved by a good rebuild, not by a failed one, an edit or a settings change
- [x] 1.2 Take the edit time in the replica event; verify in `MergedConfigStoreReplicaUpdateTest` that the writer and the replica hold the same time ("Edit made on another instance"), and that a delete removes it
- [x] 1.3 Pass the edit time from `PolicyController`, `ConfigResourceController` and `ConfigApplyService`; verify in `MergedConfigStorePolicyTest` that a rejected change keeps the old time
- [x] 1.4 Verify that a policy, assignment and package body with `updatedAt` is still answered 400, in `PolicyApiTest` and the package API test
- [x] 1.5 Run `./gradlew checkstyleMain checkstyleTest` and the three `MergedConfigStore*Test` classes and `PolicyApiTest` with `--tests`

## 2. Read access

- [x] 2.1 Add `access.budgetReader.rules` to `AccessService`, closed when missing or empty and to per-request keys, with no default in `aidial.settings.json`; verify in `AccessServiceTest`: match, no match, missing, empty, per-request key
- [x] 2.2 Document the setting in the `README.md` table beside `access.globalReader.rules`, with an example for an API key's role
- [x] 2.3 Run checkstyle and `AccessServiceTest` with `--tests`

## 3. The endpoint

- [x] 3.1 Write `BudgetSnapshotApiTest`, one test per scenario of `budget-snapshot` not covered in groups 1 and 2, with bodies checked as JSON trees so that a missing field differs from `null`
- [x] 3.2 Add `CostObjectIndex.listInstances`; verify in the config module's index test: budgets, attached and standalone caps, caps without a cost object, key budgets
- [x] 3.3 Add the window list; verify in a unit test with a fixed time: range, 23 and 25 hour days in `Europe/Warsaw`, reset time 06:00, a reset time inside the skipped hour, no gaps
- [x] 3.4 Add `BudgetSnapshot`, `BudgetSnapshotBuilder`, `BudgetSnapshotController` and the route, building and serializing on the task executor; verify with `BudgetSnapshotApiTest`
- [x] 3.5 Regenerate `docs/open_api_core.yaml` and add a section to `docs/dynamic-settings/policies.md` (fields, times, windows, access); verify the generated diff holds only this route and the example matches a real answer
- [x] 3.6 Measure build time and body size for 50,000 budgets with a throwaway test that is not committed; record both in `review.md`
- [x] 3.7 Confirm nothing else changed: `BudgetDiscoveryApiTest`, `KeyBudgetBindingApiTest`, `BudgetCapsApiTest` and `AdminAccessHttpTest` pass
- [x] 3.8 Run checkstyle, the touched test classes with `--tests`, and `npx -y @fission-ai/openspec@1.14.3 validate --all --strict`
