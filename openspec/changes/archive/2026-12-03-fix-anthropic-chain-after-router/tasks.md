## 1. Continue Anthropic chains by the key's interface

- [x] Add `routerCandidateRunsOnlyTheInterceptorsTheRouterDidNotRun` in `MessagesInterceptorApiTest` with
  `dial-config/messages-global-interceptors.json` (scenario: Router candidate after a global interceptor); it fails
  before the fix with `g`, `i2`, `g`, `i2`.
- [x] Set `initialDeploymentApi` on every interceptor key, and continue on the Anthropic route by it instead of the list.
- [x] Keep the four chat-key tests passing (scenarios of "Key of another chain on the Anthropic Messages route").
- [x] Update `docs/dynamic-settings/interceptors.md`, keys from another API.
- [x] Run `./gradlew checkstyleMain checkstyleTest`, the touched test classes with `--tests`, and
  `openspec validate fix-anthropic-chain-after-router --strict`.
