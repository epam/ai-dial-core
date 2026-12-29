# Tasks

## 1. Display name and `packages`

- [x] 1.1 Add `displayName` to `PolicyAssignment`, drop it from `POLICY_ONLY_FIELDS`, and validate it as a string; verify with `PolicyAssignmentValidatorTest` (the "belongs to the policy" case moves to `priority`) and a `PolicyApiTest` PUT, reload and manifest case.
- [x] 1.2 Add one display name helper (assignment, policy, budget value) and use it in `BudgetEnforcer.toBudgetStats`; verify with `BudgetDisplayNameApiTest`, updated for the new fallback, plus assignment-wins and blank-assignment cases.
- [x] 1.3 Add `packages` to `BudgetStats` and fill it in `toBudgetStats`; verify with `UserBudgetsApiTest`: mixed list, `*`, dangling package, and no member names in the body.
- [x] 1.4 Update `docs/dynamic-settings/policies.md` (display name section: assignment name, new fallback, `packages`) and verify the example JSON matches a real response.
- [x] 1.5 Run `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests "com.epam.aidial.core.server.BudgetDisplayNameApiTest" --tests "com.epam.aidial.core.server.UserBudgetsApiTest" --tests "com.epam.aidial.core.server.PolicyApiTest"` plus the config module's `PolicyAssignmentValidatorTest`.

## 2. `GET /v1/user/budgets`

- [x] 2.1 Add a chain-free listing of standalone and attached caps in `EffectiveBudgets`, and blocking and per-object cap loaders in `BudgetCounterStore`; verify with `EffectiveBudgetsTest` and `BudgetCounterStoreTest`.
- [x] 2.2 Add the listing in `BudgetEnforcer` for a JWT, key and per-request key caller, with `windows` or `slices`, caps, `default` and the top-level fields; verified by `BudgetDiscoveryApiTest` (a unit test of `listHeldBudgets` would need a mocked `ProxyContext`, so the API test carries it).
- [x] 2.3 Add the `USER_BUDGETS` route, the `LimitController` handler with `@ApiOperation`, and 401 and 500 handling; verify the route is not shadowed by `/v1/user/budgets/default`.
- [x] 2.4 Write `BudgetDiscoveryApiTest`, a test for each scenario of `budget-discovery` that the API can set up (not "unresolvable instance" and "dangling package reference": the policy API refuses to write either, so the index never holds them): project default and ticket, expired, unresolvable, per-object slices, packages, dangling package, default withdrawn, attached and standalone caps, bound key, unbound key, per-request key, 401, unreadable counters, mode `off`.
- [x] 2.5 Regenerate `docs/open_api_core.yaml` with the repo's OpenAPI task and add the endpoint section to `docs/dynamic-settings/policies.md`; verify the generated diff holds only this endpoint and `packages`.
- [x] 2.6 Confirm the call path is unchanged: `LimitApiTest`, `ApiKeyBudgetApiTest`, `BudgetCapsApiTest`, `BudgetResolutionApiTest` and `DefaultBudgetApiTest` pass; checkstyle and the touched test classes pass.
- [x] 2.7 Run `npx -y @fission-ai/openspec@1.14.3 validate --all --strict`.
- [ ] 2.8 Count the Redis reads of one `GET /v1/user/budgets` for a caller with two budgets and one cap (deferred: needs a read counter on `ResourceService` in the tests).
