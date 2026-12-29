# Tasks

## 1. Key contact

- [x] 1.1 Add optional, null-omitted `Key.owner`. No owner-specific test, at the user's request.
- [x] 1.2 Update `docs/dynamic-settings/keys.md` and verify the OpenAPI generator includes the optional contact;
  CI updates `docs/open_api_core.yaml`.
- [x] 1.3 Run `./gradlew checkstyleMain checkstyleTest` and `:server:test --tests com.epam.aidial.core.server.ConfigKeyTest`.
