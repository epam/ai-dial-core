# Tasks

## 1. Fail `/health` when a Redis node does not answer

- [x] 1.1 In `HealthCheckApiTest`, add the scenario "Redis does not answer": stop `redis`, send `GET /health` with no
  credentials, assert `500` with an empty body. Assert the empty body in `testHealthCheck` (scenario "Healthy"). The
  new test fails before 1.3.
- [x] 1.2 Add `HealthCheckControllerTest`: `pingAll()` returning `true` answers `200`, returning `false` answers `500`,
  throwing answers `500`. The `false` case fails before 1.3.
- [x] 1.3 In `HealthCheckController.handle`, answer `500` and log an error when `pingAll()` returns anything but
  `true`. Verify: 1.1 and 1.2 pass.
- [x] 1.4 Run `./gradlew checkstyleMain checkstyleTest :server:test --tests "*HealthCheck*"` and
  `npx -y @fission-ai/openspec@1.14.3 validate health-reports-unreachable-redis --strict`.
