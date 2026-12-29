# Review

## What shipped

- `POST /v1/ops/resource/list-dependencies` answers `{roots, nodes, edges}` instead of one flat list per root, on the same path. A node holds `id`, `type`, `url`, `name` and `origin` (`public`, `platform`, `file`, `private`); an edge holds `from`, `to` and every RFC 6901 pointer of the references of `from` that name `to`. A root is a node, a self-reference is an edge, edges are ordered by `from` then `to`, pointers as text.
- Pointers are exact in the answer and use the normalized names of the entity (`/icon_url` for a body with `iconUrl`; an entity of the file configuration is addressed as itself). The log keeps the `{U+XXXX}` form and renders it only when a record is written.
- New setting `dependencyList.maxReferences` (50000 by default, at least 1): a walk whose resources hold more references, followed or not, is a `400`; the declared `interceptors` and `dependencies` are counted before they are classified.
- Docs: `docs/dependency-list.md`, `docs/error_codes.md`, `README.md` (the setting) and the generated `docs/open_api_core.yaml`. The Purpose line of the `dependency-listing` main spec describes the graph.

## Verification

- `./gradlew checkstyleMain checkstyleTest`: clean.
- Tests on the final code, all passing: `DependencyWalkerTest`, `DependencyListSettingsTest`, `DependencyListApiTest`, `DependencyListAccessApiTest`, `DependencyListLimitApiTest`, `DependencyListControllerSelectionTest`, `PlatformBlobReachedByUrlWalkTest`, `DependencyAccessPolicyTest`, `DependencyNamesTest`, `DeploymentEdgeDiscoveryTest`, `MarkerRecorderTest`, `MarkerCollectionTest`, `ApplicationSchemaServiceTest`, `CatalogSchemaServiceTest`, `RequestTimeCollectionCompatibilityTest`.
- The second check of the reference limit (`checkReferences(0)` after discovery) was removed once to see the test fail; it fails, and passes with the check restored.
- `./gradlew :openapi-generator:mergeOpenApiSpec`: no difference in a description; `docs/open_api_core.yaml` was regenerated with `replaceSpec`.
- `openspec validate --all --strict`: passes.
- By hand: a local Core on a local Redis, the runner of the application type schema mocked with `quickapp2.json`, and an application of 23 resources (models, toolsets, skills, applications, a file, the schema) answered `200` with 23 nodes and 22 edges, the schema downloaded once from the mock.

## Drift from design.md

- D13 first said that pointers are not capped. A review showed that a user can store a body that names one resource hundreds of thousands of times and make one request allocate gigabytes, so D13 now sets the limit above and the spec has its requirement. D14 (normalized pointers) was added in the same round. Both are written in place in `design.md` and the spec.
- The spec scenario with two roots had seven edges; the Application whose `application_properties` carry a marker needs an `application_type_schema_id`, which adds an edge to the schema, so the scenario and the docs say eight.
- The measurement harness of "Effect per request" was removed after the numbers were recorded: it asserted only counts that the walker tests already cover. The numbers in `design.md` are a record and cannot be reproduced from the code.

## Not done

- The default of 50000 references is a judgement: five times the busiest shape that was measured. A reviewer may want another value.
- A body with a huge `application_properties` is still evaluated against its schema before its marked values are counted; this work is older than the change and is not bounded by it.
- Up to 50000 not-followed references of a `platform/` or `public/` resource can write as many WARN records for one request.
- Consumers of the `x-preview` answer outside this repository must move to the new shape; their owners have not been asked.
- The order of the edges of the example file used to propose the shape does not follow the rule of D9; the spec follows the rule.
- `DependencyWalkerTest` is large (graph shape, limits and logging in one class); splitting it was left out. The test helpers `nodesOf`, `dependenciesOf`, `edgesOf` and `edgeLines` are not verb phrases, like the older helpers beside them.
