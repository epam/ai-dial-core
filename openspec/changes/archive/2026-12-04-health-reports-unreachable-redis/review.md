## What shipped

`GET /health` answers `500` with an empty body when Redisson's `pingAll()` returns `false`, that is when a Redis node
does not answer the ping within one second, and logs an error. `200` when every node answers and `500` when the call
throws are unchanged. No docs change: no doc describes what `/health` checks.

## Verification

- `HealthCheckApiTest.testHealthCheckFailsWhenRedisDoesNotAnswer` (scenario "Redis does not answer") failed before the
  fix (`expected: <500> but was: <200>`) and passes after it; `testHealthCheck` (scenario "Healthy") passes.
- `HealthCheckControllerTest`: the `false` case failed before the fix; all three cases pass after it.
- `./gradlew checkstyleMain checkstyleTest :server:test --tests "*HealthCheck*"`: 5 tests, all pass.

## Drift from design.md

None.

## Not done

None.
