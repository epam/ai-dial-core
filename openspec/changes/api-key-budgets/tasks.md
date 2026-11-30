# Tasks

## 1. Canonical key id

- [ ] 1.1 Tests first, in `ConfigKeyTest` or a new `KeyIdApiTest`: config-store "Canonical key id" (file key with an
  id, malformed id, two file keys with one id, file key without an id, blob key body with another id) and "Key id
  taken by a file key" (PUT over a file key's id, file edited onto a blob key's id)
- [ ] 1.2 Add `Key.id` (write-only) and `KeyValidator.validateId`; check shape and uniqueness in
  `FileConfigStore.loadConfig`
- [ ] 1.3 Back-fill `id` on blob keys in the `MergedConfigStore` full rebuild; on a clash, clear the file key's `id`
  and warn
- [ ] 1.4 `ConfigResourceController.handlePut`: 400 on a body `id` other than the path; 409 when a file key holds the id
- [ ] 1.5 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests "*ConfigKeyTest" --tests "*KeyIdApiTest"`

## 2. Subjects and the single-writer rule

- [ ] 2.1 Tests first: `PolicyAssignmentValidatorTest` (a `key` rule refused in policies and assignments, the `key:`
  id prefix refused); `EffectiveBudgetsTest` (key caller matched by `key` and `roles` rules only; `sub TRUE` not
  matching a key; JWT with a `key` claim not matching a `key` rule)
- [ ] 2.2 `PolicyAssignmentValidator`: `KEY_SOURCE`, refusal of `key` rules and of the `key:` prefix; `PolicyService`
  and `ConfigApplyService` answer 422; the rebuild treats a stored one as an invalid entity
- [ ] 2.3 `BudgetCaller` (JWT or key) in `EffectiveBudgets.resolve`, `resolveInCostObject`, `findHeld`,
  `isSubjectMatched`
- [ ] 2.4 budget-subjects "Only a key's binding writes a key rule" scenarios in `PolicyApiTest` (assignment naming a
  key, manifest with a key rule, reserved assignment id, role rule still accepted)
- [ ] 2.5 `./gradlew checkstyleMain checkstyleTest`, `./gradlew :config:test --tests "*PolicyAssignmentValidatorTest"`
  and `./gradlew :server:test --tests "*EffectiveBudgetsTest" --tests "*PolicyApiTest"`

## 3. The binding

- [ ] 3.1 Tests first: `CostObjectIndexTest` for derived instances (bound key, rebind, withdrawn on a missing,
  subject-pinning or other-cost-object policy); new `KeyBudgetBindingApiTest` for key-budget-binding "Budget field on
  the key", "Binding names a bindable policy", "The binding is the key's assignment", "File key binding", "Budget
  required by mode", "Unbound keys at boot and reload" (incl. "Migrated file key" and "Switching to enforce"),
  "Withdrawn budget refuses and keeps the key"
- [ ] 3.2 `Key.budget` / `KeyBudget`, `KeyValidator.validateBudget`, `PolicyService.checkBinding`; wire into key
  `PUT`, the `Key` manifest and the file load
- [ ] 3.3 `CostObjectIndex.build` takes the keys and derives instances `<costObject>/key:<name>`, withdrawn ones
  marked; `MergedConfigStore` rebuilds the index on key writes as well as policy writes
- [ ] 3.4 Unbound-key computation in `MergedConfigStore`: the `shadow` warning, the `enforce` refusal at startup and on
  reload; `handleSettingsPut` answers 409 for a switch to `enforce`
- [ ] 3.5 `ConfigFileMigrateController.collectKeys`: name from `id`, copy `budget`; config-store "Migrated key keeps
  its id" in `ConfigFileMigrateApiTest`
- [ ] 3.6 `./gradlew checkstyleMain checkstyleTest`, `./gradlew :config:test --tests "*CostObjectIndexTest"` and
  `./gradlew :server:test --tests "*KeyBudgetBindingApiTest" --tests "*ConfigFileMigrateApiTest" --tests "*AdminApplyApiTest"`

## 4. Key callers on the budget path

- [ ] 4.1 Tests first: `BudgetCounterStoreTest` (`key:<id>` per-key, the escaped JWT id); `BudgetEnforcerTest`
  (bound key resolves only its binding; withdrawn → `no_budget`; unbound key walked in `shadow`, not checked in `off`;
  shadow log names the key)
- [ ] 4.2 `BudgetCounterStore.resolvePerKey` per-key and escape
- [ ] 4.3 `BudgetEnforcer`: key ladder (D5, D6), withdrawn refusal (D8), `isRoleCostLimitSkipped`, `isEnforced`,
  `isReadFromBudgets` and `readSpendCaps` for keys in `enforce` (D12); `CostObject.resolve` with the binding's cost
  object; `RateLimiter.checkLimits` key branch
- [ ] 4.4 `SpendingRefusal.BUDGET_MISMATCH` and the check in `BudgetHeaders.verifyRootCall`
- [ ] 4.5 `ApiKeyData.keyId` (NON_NULL, D9); `ProxyContext` resolves a per-request call's root key and binding
- [ ] 4.6 `BudgetCounterSweepService.isLive` for `key:<name>` instances; budget-counters "Rows of a key binding are
  kept" in `BudgetCounterSweepServiceTest`
- [ ] 4.7 New `ApiKeyBudgetApiTest` (full stack, embedded Redis, MockWebServer): budget-subjects "Bound key reached
  by its binding", "Application called by the key", "Token with a claim named key", "Role rule reaches users and
  keys", "Claim rule does not reach a key"; budget-resolution "Project API package without a header", "Not covered,
  another budget would", "Used up", "Rebound mid-session", "Mode off", "Unbound key with a role budget", "Unbound key
  without a budget", "Header naming another budget", "Header naming the bound budget", "Malformed header", "Malformed
  header from an API key", "Cost object header from a bound key"; budget-counters "Subject-shape row of a bound key",
  "User spelled like a key", "Would-be rejection of a key", "API key caller of an application", "API key caller in
  shadow"; spending-refusals "Key's budget withdrawn", "Key's bound budget not covering", "Budget mismatch message"
- [ ] 4.8 spend-limit-reporting "API key caller" and "API key caller in shadow" in `BudgetSpendCapsApiTest`;
  analytics-log "Key paid by its bound budget" and "API key caller" in `BudgetAnalyticsLogApiTest`
- [ ] 4.9 Counter copy (D11): key-budget-binding "This period's spend kept", "Copy repeated", "Budget kept per
  object", "Without the flag" in `KeyBudgetBindingApiTest`
- [ ] 4.10 Measurement for the Effect per request table: in `ApiKeyBudgetApiTest`, count blob reads and writes under
  the budget counter folder and the key's `limits` folder for a bound key in `shadow` and `enforce`
- [ ] 4.11 Re-run the JWT budget suites unchanged: `BudgetResolutionApiTest`, `BudgetPerShapesApiTest`,
  `BudgetChainCoverageApiTest`, `DefaultBudgetApiTest`
- [ ] 4.12 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests "*BudgetCounterStoreTest" --tests "*BudgetEnforcerTest" --tests "*BudgetCounterSweepServiceTest" --tests "*ApiKeyBudgetApiTest" --tests "*KeyBudgetBindingApiTest" --tests "*BudgetSpendCapsApiTest" --tests "*BudgetAnalyticsLogApiTest" --tests "*BudgetResolutionApiTest" --tests "*BudgetPerShapesApiTest" --tests "*BudgetChainCoverageApiTest" --tests "*DefaultBudgetApiTest"`

## 5. Docs

- [ ] 5.1 `docs/dynamic-settings/keys.md`: `id`, `budget`, `copyCounters`, mode rules, migration by `id`
- [ ] 5.2 `docs/dynamic-settings/policies.md`: keys as subjects, the binding as the key's only payer, the withdrawn
  403, `budget_mismatch`, `key:<id>` rows, `spending_limits` and `cost_object` `source` `key` for keys, the role cost
  limit for keys in `enforce`, and the Migration Plan's rollout; replace "API key callers are not paid by budgets yet"
- [ ] 5.3 `docs/error_codes.md`: `budget_mismatch`
- [ ] 5.4 `npx -y @fission-ai/openspec@1.14.3 validate api-key-budgets --strict`

## Workflow follow-up

- review.md, archive, `validate --specs --strict`, one commit staging explicit paths
