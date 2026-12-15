## What shipped
- A policy of `kind: "cap"` (`quantity: cost`, no `priority`, the four `per` shapes). `attachedTo` moved from a reserved policy field to a field of the assignment; on a policy it stays refused.
- Attached caps hang on a stored budget of the same cost object. A cap with no room makes its host used up: the walk falls through, an indicated or default host answers 429 `budget_exhausted`. A host with attached caps cannot be deleted (409).
- Standalone caps, with or without a cost object, are checked before the payer: 429 `cap_exhausted` with `Retry-After`; shadow logs and meters it. Messages and Responses answer it in their exhausted format.
- Caps are charged with the payer, only when a budget pays, one row per slice and one Redis read per cap. The sweep removes closed rows of caps or hosts that no longer exist. `caps` is a reserved name.
- A cap's `TRUE` rule reaches API key callers, so a ceiling counts users and keys alike.
- Docs: `policies.md`, `error_codes.md`, the Anthropic and Codex spend-limit docs, and the generated `open_api_core.yaml`.

## Verification
- `./gradlew checkstyleMain checkstyleTest`: clean.
- `PolicyApiTest`, `PolicyAssignmentValidatorTest`, `CostObjectIndexTest`, `MergedConfigStorePolicyTest`, `EffectiveBudgetsTest`, `BudgetCounterStoreTest`, `BudgetCounterSweepServiceTest`, `BudgetEnforcerTest`, `BudgetCapsApiTest` and `BudgetSpendCapsApiTest`: pass; the budget, policy and key test families also pass after merging #2369.
- `npx -y @fission-ai/openspec@1.14.3 validate --all --strict`: pass.

## Drift from design.md
D4 now says `TRUE` reaches key callers, after #2369 made a budget's `TRUE` rule skip keys. The tests of the Messages and Responses scenarios are in `BudgetSpendCapsApiTest`, the off and shadow configs are `budget-caps-off.json` and `budget-caps-shadow.json`, and the cost is measured at the store layer in `BudgetCounterStoreTest`. In a manifest batch the host's assignment must come before the cap's.

## Not done
- The full suite was not rerun after merging #2369; the budget, policy and key families were.
- `ApiKeyStoreTest.testPointWriteSurvivesConcurrentRebuildSwap` failed on `development` when checked and is unrelated.
- Caps are not listed in `budgets[]` of `GET /v1/user/limits`, and no cap can be attached to a key's derived budget.
