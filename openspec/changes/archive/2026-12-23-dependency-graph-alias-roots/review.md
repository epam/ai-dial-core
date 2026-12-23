# Review

## What shipped
- An Alias is a root of `POST /v1/ops/resource/list-dependencies`: the Alias entry of `DependencyTypePolicy` is a root, and the `400` for a type that cannot be a root names six types (the parser, the controller texts, `docs/open_api_core.yaml`).
- A platform Alias is a root for an explicit admin only (`403` for any other caller, whether or not it exists); a public Alias directly in `aliases/public/` is a root for a caller who may read it, whatever its `userRoles`. A missing Alias, a public Alias that Core ignores and an Alias that only the file defines are `404`; an Alias in a folder of `aliases/public/` or in a user bucket is a `400` for an admin and a `403` for another caller.
- Docs: `docs/dependency-list.md` (intro, roots, who sees what, status table) and `docs/error_codes.md`. The Purpose of the main spec names the Alias among the roots.

## Verification
- `./gradlew checkstyleMain checkstyleTest`: clean.
- `:server:test` on `DependencyTypePolicyTest`, `DependencyRequestParserTest`, `DependencyAccessPolicyTest`, `DependencyWalkerTest`, `DependencyListApiTest`, `DependencyListAccessApiTest`, `DependencyListLimitApiTest`, `DeploymentEdgeDiscoveryTest`, `ShortNameResolverTest`, `PlatformBlobPathsTest` and `ConfigStatePublicationTest`: no failures.
- `:openapi-generator:mergeOpenApiSpec`: no difference from `docs/open_api_core.yaml`. `openspec validate --all --strict`: passes.

## Drift from design.md
None.

## Not done
None. Not run: a manual run of a local Core with an Alias as a root (the API tests cover it).
