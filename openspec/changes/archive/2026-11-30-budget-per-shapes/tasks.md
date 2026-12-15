# Tasks

## 1. Per shapes

- [x] 1.1 Tests first in `PolicyAssignmentValidatorTest` (or the nearest policy API test): the four shapes pass, a
  wrong order, a repeat and an unknown element fail with one message naming the four shapes ("Policy per shapes").
- [x] 1.2 Replace the single accepted value in `PolicyAssignmentValidator.validatePolicy` with the four shapes.
- [x] 1.3 Run `./gradlew checkstyleMain checkstyleTest` and the touched test classes with `--tests`.

## 2. Counter paths and the check

- [x] 2.1 `BudgetCounterStoreTest` first: the four row paths, subject `_`, and the sums per shape ("Counter rows
  follow the per shape", "The check counts the slice the caller draws on").
- [x] 2.2 Add the per-key, the object folder and the `_` / `%5F` rule to `BudgetCounterStore` (D1, D3), and the
  matched-object folder to `load`, `loadBlocking` and `charge` (D4).
- [x] 2.3 `EffectiveBudgetsTest` first: the matched object for a package, a list, `"*"` and an alias plus model
  ("Matched object"). Add `EffectiveBudgets.resolveMatchedObject` and carry the object in
  `BudgetPayer` (D2).
- [x] 2.4 `BudgetPoolsApiTest` (new, server module, config `dial-config/budget-per-shapes.json`: models `m`, `m2`,
  aliases `strong`, `medium`, a package `tiers`, one budget per shape): "Pool shared by two callers", "Pool drawn by
  everyone who indicates it", "Amount per object" (the model-independence of a slice is in `BudgetCounterStoreTest`), "Per user and per object",
  "Overshoot", "Subject shape", "Subject shape unchanged", and the row paths read back through the resource service.
- [x] 2.5 Run `./gradlew checkstyleMain checkstyleTest` and
  `./gradlew :server:test --tests "*BudgetCounterStoreTest" --tests "*EffectiveBudgetsTest" --tests "*BudgetPerShapesApiTest" --tests "*BudgetEnforcerTest" --tests "*BudgetResolutionApiTest" --tests "*BudgetChainCoverageApiTest"`.

## 3. Stats, sweep, docs

- [x] 3.1 Tests first: `budgets[]` for a pool, object slices and subject plus object slices ("Pool", "Object
  slices", "Subject and object slices"); the Messages and Responses answers report the payer's slice; the sweep of a
  six-folder row ("Sweep of object-shape rows"), in `BudgetCounterSweepServiceTest`.
- [x] 3.2 Add `per` and `slice` to `BudgetStats` and fill them in `BudgetEnforcer.collectStats` (D5); accept five or
  six folders in `BudgetCounterSweepService.sweepRow`.
- [x] 3.3 Regenerate `docs/open_api_core.yaml` with the repo's generator task and check the diff holds only the two
  new fields.
- [x] 3.4 Update `docs/dynamic-settings/policies.md` (the four shapes, the amount per object, the row paths, "create a
  new policy rather than edit `per`") and `docs/dynamic-settings/packages.md` where it shows `per`.
- [x] 3.5 Run `./gradlew checkstyleMain checkstyleTest`, `./gradlew :server:test --tests "*BudgetCounterSweepServiceTest"
  --tests "*BudgetPerShapesApiTest" --tests "*BudgetSpendCapsApiTest" --tests "*BudgetDisplayNameApiTest"` and
  `npx -y @fission-ai/openspec@1.14.3 validate --all --strict`.
