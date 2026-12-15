## 1. Sibling calls after a secured one

- [x] 1.1 `TraceContext.addSpan` reads the parent span's mark; `startSpan` makes the pass secured; the interceptor's key
  takes the flag after `startSpan`
- [x] 1.2 Tests in `SecuredDeploymentAnalyticsLogApiTest`: "Sibling call after the secured one"
  (`testSiblingCallAfterTheSecuredOne`), "Sibling call before the secured one" (`testSiblingCallBeforeTheSecuredOne`),
  "Call of a caller further up after the secured one" (`testCallOfCallerFurtherUpAfterTheSecuredOne`)

## 2. Error and MCP rows

- [x] 2.1 `TokenStatsTracker.readSecuredBelow`; error rows of `BaseDeploymentPostController` and MCP rows read it
  before they are saved, and the root's `endSpan` waits for the read
- [x] 2.2 Tests: "Broken stream above a secured call" (`testBrokenStreamAboveSecuredCall`), "MCP call above a secured
  call" (`testMcpCallAboveSecuredCall`)

## 3. Docs and checks

- [x] 3.1 `docs/dynamic-settings/analytics.md`: "Down and up the call chain" and "Rows the rule does not reach"
- [x] 3.2 `./gradlew checkstyleMain checkstyleTest` and `--tests` `SecuredDeploymentAnalyticsLogApiTest`,
  `ErrorRowsApiTest`, `ErrorRowsDisabledApiTest`, `TokenStatsTrackerTest`, `ProxyContextTest`, `GfLogStoreTest`
