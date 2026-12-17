# Review

## What shipped

- `POST /v1/ops/resource/list-dependencies` accepts a Model, an Interceptor or a ToolSet as a root, besides an Application. The request and the answer (`roots`, `nodes`, `edges`) do not change.
- An explicit admin names roots in `public/` and `platform/`, where the type is kept: a Model and an Interceptor in `platform/`, an Application and a ToolSet in both. Any other caller names what they may read: an Application or a ToolSet in their own, a shared or the public bucket. A Model or an Interceptor root is `403` for them, whether or not it exists, and a public ToolSet is decided by the right to read, not by `user_roles`.
- A root in a location that does not hold its type (a Model or an Interceptor in `public/`) is a `400` for an admin with the message `resources[<i>] is in a location that does not hold its type`, and a `403` for anyone else.
- The `400` for a type that cannot be a root names the four types; the `404` for a missing root says "resource".
- A selected root is examined even when the merged configuration skipped its platform blob; the same blob reached as a dependency is still missing.
- Docs: `docs/dependency-list.md` and the OpenAPI texts in the controller and in `docs/open_api_core.yaml`.

## Verification

- `./gradlew checkstyleMain checkstyleTest`: clean.
- Passing on the final code: `DependencyTypePolicyTest`, `DependencyAccessPolicyTest`, `DependencyRequestParserTest`, `DependencyWalkerTest`, `DependencyListApiTest`, `DependencyListAccessApiTest`, `DependencyListLimitApiTest`, `DependencyListControllerSelectionTest`, `DependencyListSettingsTest`.
- `./gradlew :openapi-generator:mergeOpenApiSpec`: no difference from `docs/open_api_core.yaml`.
- `openspec validate --all --strict`: passes.

## Drift from design.md

- D7 and the scenario of the skipped platform blob were added after the first draft, when a gap analysis showed that an admin naming `models/public/m` got a text that says the opposite of the truth, and that the spec did not say whether a skipped blob is read as a root. Both are written in place in `design.md` and the spec.
- The scenario "Root that is not an Application" keeps its name with new content, because the validator treats a renamed scenario as a dropped one.

## Not done

- A Model, an Interceptor or a ToolSet that only `aidial.config.json` defines cannot be a root; a request form without a URL is a separate change (D6).
- `describeRefusedRoot` in the controller repeats the location test of the admin policy; the policy class is package-private, so the duplication was left.
- Consumers of the `x-preview` endpoint outside this repository that relied on the `400` for a Model root or on the old `404` text have not been asked.
