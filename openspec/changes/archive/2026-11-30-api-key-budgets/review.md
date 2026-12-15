# Review

## What shipped

- API keys are budget subjects. Every key has a canonical id `keys/platform/<name>`: a blob key's path, or a file
  key's optional `id`, checked for shape and uniqueness. A key write that takes a file key's id gets 409, and file
  migration names the blob after the id.
- A key is bound to one budget by `budget` (`policy`, `costObject`) on the key record. Core derives the instance
  `<costObject>/key:<name>` with the subject `key` `EQUAL` the id. Key `PUT`, `Key` manifests and file config write the
  key and its binding as one record. A binding naming a missing or unbindable policy gets 422 on write, and is
  withdrawn (403 `no_budget`, key kept) when the policy later goes or changes.
- Single writer: a stored policy or assignment with a `key` rule, or an assignment id starting with `key:`, gets 422,
  and is an invalid entity on rebuild.
- The bound budget is a key's only payer, for its calls and its chain's (resolved against the current config on each
  call): 403 `budget_not_applicable`, 429 `budget_exhausted`, 400 `budget_mismatch` for an `X-DIAL-BUDGET` naming
  another budget. `X-DIAL-COST-OBJECT` is ignored. The cost object is the binding's, with source `key`.
- A `key` rule never matches a JWT caller. For a key caller only `key` and `roles` rules match. An unbound key with an
  id is walked over its project in `shadow`.
- Mode rules: `budget` is required on key writes in `shadow` and `enforce` (400) and optional in `off`. Migration is
  exempt. `shadow` logs unbound keys on each rebuild. `enforce` refuses to start, keeps the last good config on reload,
  and refuses a settings write or `Settings` manifest (409 or a failed entry) while a key is unbound.
- Counters: a key's per-key folder is `key:<name>`; a JWT id starting with `key:` is stored escaped. The sweep keeps
  a binding's rows while the key is bound. `PUT ...?copyCounters=true` raises the key's rows to this period's spend
  from its role cost records.
- In `enforce` the role `costLimit` is not read for keys, and the spend caps of the Messages and Responses routes and
  the usage endpoint come from the bound budget. A key row's analytics `spending_limits` names the bound budget.
- In a manifest batch `Key` now comes after `Policy`.
- Docs: `docs/dynamic-settings/keys.md` (id, budget, mode rules, counter copy, migration),
  `docs/dynamic-settings/policies.md` (API keys section, rollout, analytics), `docs/error_codes.md`
  (`budget_mismatch`, the key 400/409/422 cases).

## Verification

- `./gradlew checkstyleMain checkstyleTest`: clean.
- `./gradlew :config:test :server:test`: the full suites pass.
- New test classes: `KeyIdApiTest`, `KeyBudgetBindingApiTest`, `ApiKeyBudgetApiTest`, `UnboundKeysGuardTest`.
- New cases in `CostObjectIndexTest`, `PolicyAssignmentValidatorTest`, `EffectiveBudgetsTest`, `BudgetEnforcerTest`,
  `BudgetCounterStoreTest`, `BudgetCounterSweepServiceTest`, `FileConfigStoreTest`, `PolicyApiTest`,
  `ConfigFileMigrateApiTest`, and `RateLimiterTest.testRoundTripsOfKeyCalls` (the Effect per request table).
- Updated to the new behaviour: `BudgetSpendCapsApiTest`, `BudgetResolutionApiTest`, `BudgetAnalyticsLogApiTest`,
  `CostObjectAnalyticsLogApiTest`, `AdminApplyApiTest`, `ConfigFileMigrateApiTest`, and the `enforce` test configs,
  which now bind `proxyKey1`.
- `npx -y @fission-ai/openspec@1.14.3 validate api-key-budgets --strict`: valid.

## Drift from design.md

- A key's per-key folder is `key:<name>`, not `key:<key id>`: a counter path element cannot hold `/`, even
  percent-encoded (D13).
- A JWT id starting with `key:` is escaped as `%6Bey%3A...`: an escaped element with a bare colon after a `%` does not
  parse (D13).
- A withdrawn binding has no instance in the index, rather than an instance marked withdrawn (D8).
- A key without an id is never checked by budgets, including in `shadow` (D6).
- A migrated file key is recognized by the secret it shares with a blob key, not by its id (D10).
- The settings overlay runs before the semantic pass, so `enforce` refuses a config before keys reach `ApiKeyStore`;
  the guard also covers the `Settings` manifest (D10).
- New decisions: `Key` after `Policy` in a manifest batch (D14), and file migration needs no budget (D15).
- `SpendingRefusal.BUDGET_MISMATCH` already existed, unused.
- The cost object of a key's analytics row is the binding's in every mode, `off` included.

## Not done

- A token with a claim named `key`, and `enforce` refusing to start, are covered by unit tests only
  (`EffectiveBudgetsTest`, `UnboundKeysGuardTest`): the test claims cannot carry a `key` claim, and a failed startup
  breaks the test base.
- The text of the `shadow` log line for a key is not asserted; the tests check the row's `no_budget` outcome.
- A settings `DELETE` that falls back to an `enforce` file mode is not checked up front; the next rebuild refuses the
  config and keeps the last good one.
- The bulk script that proposes a budget per key from its role `costLimit` lives outside Core (#2361).
