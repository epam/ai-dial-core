# Tasks

## 1. Package in the row of an exhausted budget

- [x] 1.1 In `GfLogStoreTest`, add: a `BudgetCheck` exhausted with package `engineering` writes
  `"outcome":"exhausted","package":"engineering"` in that order; no `package` when it is `null`; a package name with
  `"` or `\` still parses as JSON and reads back unchanged. Fails before 1.5.
- [x] 1.2 In `LogStoreTest`, add: the error row of a `429` refusal keeps the check's `limitPackage`; `isRefusal` is the
  same for an exhausted check with a package. Fails before 1.3.
- [x] 1.3 In `BudgetCheck`, add the component `limitPackage`, set by `exhausted(package, key)` (2.2 adds the key), and keep the four-argument constructor. Verify: 1.2 passes.
- [x] 1.4 In `EffectiveBudgets`, add `resolveLimitPackage` (unit test in `EffectiveBudgetsTest` or the existing test of
  that class: `"*"`, listed by name, one package, two packages, no package contains it, alias on the chain). Verify: it passes.
- [x] 1.5 In `BudgetEnforcer`, keep the deciding instance in `Outcome` and from `checkStandaloneCaps`, and set the
  package on the two `exhausted` checks; in `GfLogStore`, write `package` after `outcome`. Verify: 1.1 passes.
- [x] 1.6 Add `BudgetPackageAnalyticsLogApiTest` (specs: analytics-log) with the scenarios of the delta, one test each:
  `testBudgetUsedUpThroughPackage`, `testShadowMode`, `testCoveredThroughAlias`, `testAttachedCapUsedUp`,
  `testStandaloneCapUsedUp`, `testTwoUsedUpBudgets`, `testRouterLastCandidateRefused`, `testEveryDeployment`,
  `testDeploymentListedByName`, `testTwoPackagesContainTheMatchedObject`, `testNoBudget`, `testBudgetPays`. Verify: they pass.
- [x] 1.7 Docs: `docs/dynamic-settings/policies.md`, "Spending limits in the analytics log": add the `package` row to
  the table and say that an `exhausted` row of a refusal in `enforce` mode is an error row, correcting the sentence that
  says Core writes no row for a refused call. Verify: the table and the text agree with the spec.
- [x] 1.8 Run `./gradlew checkstyleMain checkstyleTest`, `:server:test --tests` for `GfLogStoreTest`, `LogStoreTest`,
  `RateLimiterTest`, `BudgetPackageAnalyticsLogApiTest`, `BudgetChainCoverageApiTest`, `BudgetAnalyticsLogApiTest`,
  `ErrorRowsApiTest`, `RouterDecisionApiTest`, and `npx -y @fission-ai/openspec@1.14.3 validate analytics-limit-package --strict`.

## 2. Key of an exhausted bound budget in the row

- [x] 2.1 In `GfLogStoreTest`, add: `"package":"engineering","key":"keys/platform/imf-app"` in that order after `outcome`; no `key`
  when null; a key id with `"` or `\` still parses as JSON and reads back unchanged. In `LogStoreTest`, add: the error row of
  a `429` keeps `limitKey`. Fails before 2.2.
- [x] 2.2 In `BudgetCheck`, add `limitKey` and `exhausted(String, String)`, keeping `exhausted()` and the four-argument constructor. Verify: 2.1 passes.
- [x] 2.3 In `BudgetEnforcer`, pass `boundKey.getId()` to the `exhausted` check of `pickAndReport` when the key is bound and
  the package is not null (the standalone-cap check passes no key); in `GfLogStore`, write `key` after `package`. Verify: 2.1 and the tests of 1.6 pass.
- [x] 2.4 Add to `BudgetPackageAnalyticsLogApiTest` the scenarios of "Key of an exhausted bound budget", one test each, on
  `dial-config/api-key-budgets.json` (the key `imf-secret` bound to `IMF/apps`):
  `testBoundKeyBudgetUsedUpThroughPackage`, `testPerRequestKey`, `testBoundKeyShadowMode`,
  `testBoundKeyWithoutPackage`, `testJwtCallerHasNoKey`, `testUnboundKeyInShadowMode`, `testBoundKeyBudgetPays`. Verify: they pass.
- [x] 2.5 Docs: `docs/dynamic-settings/policies.md`, "Spending limits in the analytics log": add the `key` row to the table.
  Verify: the table agrees with the spec.
- [x] 2.6 Run `./gradlew checkstyleMain checkstyleTest`, `:server:test --tests` for `GfLogStoreTest`, `LogStoreTest`,
  `BudgetPackageAnalyticsLogApiTest`, `ApiKeyBudgetApiTest`, `BudgetAnalyticsLogApiTest`, `ErrorRowsApiTest`, and
  `npx -y @fission-ai/openspec@1.14.3 validate analytics-limit-package --strict`.
