# Tasks

## 1. The Alias as a root

- [x] 1.1 `DependencyTypePolicy`: the `ALIAS` entry of `TRAITS` is a root (D1), and the Javadoc of `Traits.isRoot` names the Alias. `DependencyRequestParser.toRoot`: the message names six types (D2). Verify with `DependencyTypePolicyTest` (the Alias is `ROOT_AND_DEPENDENCY` in `platform/` and in `public/`, as the table at its head says) and `DependencyRequestParserTest` (the message of the `400` holds the six types and not the URL, scenario "Root that is not an Application"; the URL of an Alias parses as a root, and a folder URL of an Alias is still a `400`).
- [x] 1.2 `DependencyAccessPolicyTest`: `testRootOfAdminIsApplicationModelInterceptorRouterAliasOrToolSetWhereItsTypeIsKept` (an explicit admin is allowed a platform and a public Alias as roots, and is refused an Alias in a folder of `aliases/public/` and in a user bucket; scenarios "Alias in a folder" and "Alias in a user bucket") and `testUserRootIsOwnSharedOrPublicAndReadable` (a user is allowed a public Alias they may read and is refused one they may not, a platform Alias, an Alias in a folder and in a user bucket; scenarios "Public Alias as a root" and "Platform Alias for a user").
- [x] 1.3 `DependencyWalkerTest`: `testPlatformAliasAsRootListsItsTarget` and `testPublicAliasAsRootListsItsTarget` (scenario "Alias as a root"; `roots` is `[0]`, the edge has the pointer `/target/path`), `testAliasAsRootThatDoesNotExistIsNotFound`, `testPublicAliasThatTheRuntimeIgnoresAsRootIsNotFound` (scenario "Public Alias that Core ignores") and `testAliasThatOnlyTheFileDefinesAsRootIsNotFound` (scenario "Alias that only the file defines").
- [x] 1.4 Run `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests "*DependencyTypePolicyTest" --tests "*DependencyRequestParserTest" --tests "*DependencyAccessPolicyTest" --tests "*DependencyWalkerTest"`.

## 2. The HTTP boundary

- [x] 2.1 `DependencyListApiTest`, for an explicit admin: `testPlatformAliasAsRootIsListedWithItsTarget` and `testPublicAliasAsRootIsListedWithItsTarget` (scenario "Alias as a root"), `testAliasThatDoesNotExistAsRootIsNotFound`, `testPublicAliasThatTheRuntimeIgnoresAsRootIsNotFound` (scenario "Public Alias that Core ignores") and `testAliasInFolderAsRootIsRefusedForAnAdminWithTheMessageOfTheLocation` (scenario "Alias in a folder"); `testAliasAsRootIsBadRequest` is gone, and the tests that assert the message of a Prompt or a File assert the six types (scenario "Root that is not an Application").
- [x] 2.2 `DependencyListAccessApiTest`, for another caller: `testPublicAliasRootIsListedWhenTheCallerMayReadItWhateverItsRoles` (scenario "Public Alias as a root"), `testPlatformAliasRootIsForbiddenWhetherOrNotItExists` (scenario "Platform Alias for a user"), `testPublicAliasRootThatDoesNotExistIsNotFound` (scenario "Public Alias that does not exist") and `testAliasRootInFolderAndInUserBucketIsForbidden` (scenarios "Alias in a folder" and "Alias in a user bucket") and, for an explicit admin, `testAliasRootInUserBucketIsBadRequestForAnAdmin` (scenario "Alias in a user bucket").
- [x] 2.3 Run `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests "*DependencyListApiTest" --tests "*DependencyListAccessApiTest" --tests "*DependencyListLimitApiTest"`.

## 3. Texts and docs

- [x] 3.1 `DependencyListController`: the class Javadoc and the `400` and `403` descriptions of `@ApiOperation` name the Alias. Verify with `./gradlew :openapi-generator:mergeOpenApiSpec` and a diff of its output against `docs/open_api_core.yaml`, which changes only the description lines.
- [x] 3.2 `docs/dependency-list.md`: the intro, the paragraph on what a root is, the access section (who may name a platform and a public Alias) and the status table name the Alias; the sentence "it is never a root" is gone. `docs/error_codes.md`: the `400` and `403` rows name the Alias. Verify with a search of both files for `Router or a ToolSet`, `alias` and `Alias`: every hit says what the endpoint does now.
- [x] 3.3 The Purpose of `openspec/specs/dependency-listing/spec.md` names the Alias among the roots, after the archive. Run `./gradlew checkstyleMain checkstyleTest`, the test classes of groups 1 and 2, and `npx -y @fission-ai/openspec@1.14.3 validate --all --strict`.

## Workflow follow-up

- Write `review.md`, archive with `npx -y @fission-ai/openspec@1.14.3 archive dependency-graph-alias-roots -y`, then `validate --specs --strict`.
