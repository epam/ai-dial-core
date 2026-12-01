# Tasks

## 1. Cap policies and attachment on write

- [x] 1.1 Tests first in `PolicyAssignmentValidatorTest` and `PolicyApiTest`: a cap is accepted, a token or request cap
  and a cap with a `priority` are refused, `kind` cannot change, `attachedTo` is refused on a policy and accepted on an
  assignment of a cap with a stored host, refused for a missing host, another cost object, a budget assignment and a cap
  host, an assignment of a self-applying cap is refused, `caps` is refused as a folder and a cost object ("Cap policy",
  "Attached cap", "Standalone cap").
- [x] 1.2 Add `PolicyKind.CAP` and `PolicyAssignment.attachedTo`; make `Policy.isSelfApplying` kind-aware; apply the cap
  rules in `PolicyAssignmentValidator.validatePolicy` and move `attachedTo` between `POLICY_ONLY_FIELDS` and the
  assignment checks (D1, D6). Verify: the 1.1 tests pass.
- [x] 1.3 Add the host, kind-immutability and `caps` checks to `PolicyService.checkPolicy` and `checkAssignment`, and
  the same record rules in `ConfigPostProcessor.validateSinglePolicy` and `validateSingleAssignment`; add the 409 on
  `deleteAssignment` and `deletePolicy` while a cap is attached (D7). Verify: "Host deleted" and "Cap deleted, then
  host" in `PolicyApiTest`, and a rebuild under `skip` that drops a cap whose host is missing.
- [x] 1.4 Check that no existing cost object or folder is named `caps` in the test resources and the sample config;
  note the reserved name in the release notes text of the docs task. Verify: `grep` shows none.
- [x] 1.5 Run `./gradlew checkstyleMain checkstyleTest` and
  `./gradlew :config:test :server:test --tests "*PolicyAssignmentValidatorTest" --tests "*PolicyApiTest" --tests "*ConfigPostProcessorTest"`.

## 2. Caps in the index, the rows and the check

- [x] 2.1 Tests first: `CostObjectIndexTest` (caps split from budgets, attached caps by host, caps with no cost
  object), `EffectiveBudgetsTest` (a cap's `TRUE` subject through a header cost object, expired cap, chain matching of a
  cap's object, the matched object), `BudgetCounterStoreTest` (the three cap row layouts, the `%63aps` key, the
  one-row read) ("Cap counter rows", "Cap effective for a call").
- [x] 2.2 Add the cap lists to `CostObjectIndex` and `BudgetInstance`, the effective-cap lookups to `EffectiveBudgets`
  (D4), and the cap row layouts, the one-row read and the `caps` key to `BudgetCounterStore` (D2, D6). Verify: the 2.1
  tests pass.
- [x] 2.3 `BudgetEnforcerTest` first: a used-up standalone cap refuses before the payer for an indicated, default and
  walked call, an attached cap makes the host dry, the walk falls through, the retry-after is the latest reset, shadow
  logs and meters ("Standalone caps are checked before the payer", "Attached caps are checked inside the payer step",
  "Used-up cap refused with 429", "Cap refusals metered").
- [x] 2.4 Add the standalone step to `BudgetEnforcer.checkBudgets` and the dry-by-cap rule to `pickPayer` and `next`
  (D5), with `SpendingRefusal.CAP_EXHAUSTED`. Verify: the 2.3 tests pass.
- [x] 2.5 Run `./gradlew checkstyleMain checkstyleTest` and
  `./gradlew :server:test --tests "*CostObjectIndexTest" --tests "*EffectiveBudgetsTest" --tests "*BudgetCounterStoreTest" --tests "*BudgetEnforcerTest"`.

## 3. Charge, sweep, routes

- [x] 3.1 Tests first: `BudgetCapsApiTest` (new, server module, configs `dial-config/budget-chain-coverage.json` and its
  `budget-caps-off.json` and `budget-caps-shadow.json` variants: models `m`, `m2`, aliases `strong` and `hi-end`, a
  routing-target alias, a pool budget with an attached cap, a personal budget, a per-cost-object ceiling, a company-wide
  cap): the six acceptance criteria of #2368, "Attached cap charged with its host", "Cap does not cover the call",
  "No budget pays", "Order of the checks", "Mode off", the shadow scenario of "Cap refusals metered", and the row paths
  read back through the resource service. Add the Messages and Responses scenarios of "Cap refusal in the client's
  format" to `BudgetSpendCapsApiTest`, where the JWT-and-budget helpers of those routes live. Add the sweep scenarios to
  `BudgetCounterSweepServiceTest` ("Sweep of cap rows") and "Overshoot" to `BudgetCounterStoreTest`.
- [x] 3.2 Carry the effective caps on `BudgetPayer` and charge them in `BudgetEnforcer.charge` (D3); give a cap
  refusal the route's exhausted format in the Messages and Responses answers; teach `BudgetCounterSweepService.sweepRow`
  and `isLive` the cap rows. Verify: the 3.1 tests pass.
- [x] 3.3 Measurement: in `BudgetCounterStoreTest`, count the resource-service calls of reading and charging a cap
  (one read with no listing, one update), and of reading a budget (one listing); in `BudgetEnforcerTest`, check that
  a call with no effective cap loads none ("Effect per request").
- [x] 3.4 Run `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests "*BudgetCapsApiTest"
  --tests "*BudgetPerShapesApiTest" --tests "*BudgetResolutionApiTest" --tests "*BudgetChainCoverageApiTest"
  --tests "*MessagesSpendLimitApiTest" --tests "*ResponsesSpendLimitApiTest" --tests "*BudgetCounterSweepServiceTest"`.

## 4. Docs and checks

- [x] 4.1 Update `docs/dynamic-settings/policies.md` (the cap kind, attached and standalone caps with examples, the
  order of the checks, the counter rows, the reserved `caps` name, "write caps after every pod is upgraded"),
  `docs/error_codes.md` (`cap_exhausted`) and `docs/anthropic-spend-limits.md` where it lists refusals.
- [x] 4.2 Regenerate `docs/open_api_core.yaml` with the repo's generator task. Verify: the diff holds only
  `attachedTo` on the assignment and the `cap` kind.
- [x] 4.3 Run `npx -y @fission-ai/openspec@1.14.3 validate --all --strict`, `./gradlew checkstyleMain checkstyleTest`
  and the touched test classes with `--tests`.
