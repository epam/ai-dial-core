# Review

## What shipped
- A budget policy's `per` accepts `["subject"]`, `[]`, `["object"]` and `["subject", "object"]`; any other value is a 422.
- Counter rows follow `per`; `["subject"]` rows keep their path, `_` is the pool key, a subject `_` is stored as `%5F`.
- The check and the charge use the matched object, read from the coverage chain; rows of another depth are not counted.
- `budgets[]` reports the pool's pot, and one entry per object slice with `per` and `slice`; the sweep accepts six-folder rows.
- Docs: `docs/dynamic-settings/policies.md` (the `per` section), `docs/open_api_core.yaml` (generated, two fields).

## Verification
- `./gradlew checkstyleMain checkstyleTest`: clean.
- `PolicyAssignmentValidatorTest`, `PolicyApiTest`, `BudgetCounterStoreTest`, `BudgetCounterSweepServiceTest`, `EffectiveBudgetsTest`, `BudgetEnforcerTest`, `BudgetPerShapesApiTest` and the other budget API tests: pass.
- `npx -y @fission-ai/openspec@1.14.3 validate --all --strict`: pass.

## Drift from design.md
D2 changed in place: the matched object comes from `EffectiveBudgets.resolveMatchedObject`, not from `resolve`. The API test reuses `budget-chain-coverage.json`, so the "Object slices ignore the model" scenario is tested in `BudgetCounterStoreTest`.

## Not done
Caps (#2368) will reuse these shapes once a cap policy exists. A policy's `per` is not migrated when edited.
