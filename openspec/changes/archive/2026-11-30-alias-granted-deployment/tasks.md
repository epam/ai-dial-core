# Tasks

## 1. Tests first

- [x] 1.1 `AliasApiTest.readShareDoesNotOpenTargetClosedToPerRequestKeys` for "Read share of a deployment closed to
  per-request keys"; `AliasApiTest.targetPassCarriesTheCallChain` asserts `grantedDeployment` for "Grant in the key";
  `RouterDecisionApiTest`: the model a granted router chose has no `grantedDeployment`.
- [x] 1.2 `AliasApiTest.aliasWithoutUserRolesTakesTheLimitsOfTheTargetRoles` for "Limits through an alias without
  userRoles" (fixture key `power-limited-key`).
- [x] 1.3 `DeploymentServiceGrantTest`: `READ` alone is not the right to call, and each branch of
  `DeploymentGrants.urlOf`.
- [x] 1.4 `ApiKeyDataTest`: a `READ` share of the served deployment is not carried as a grant; `aliasName` and
  `grantedDeployment` are stored only for an alias call; an interceptor's hop finds the grant by a decoded name that
  holds a `%`.

## 2. Key and grant check

- [x] 2.1 `ApiKeyData`: `grantedDeployment`, set by the alias pass and carried with the grant (D1);
  `aliasName` and `grantedDeployment` left out when null (D2); `isServedDeploymentGranted` matches without decoding
  (D3).
- [x] 2.2 `DeploymentGrants.isGranted` compares `grantedDeployment`; `urlOf` answers config names only (D1, D3).
  `DeploymentService.isGranted` calls it.
- [x] 2.3 Run `./gradlew checkstyleMain checkstyleTest` and `ApiKeyDataTest`, `DeploymentServiceGrantTest`,
  `DeploymentServiceTest`, `AliasApiTest`, `PerRequestPermissionsApiTest`.

## 3. Docs

- [x] 3.1 `docs/dynamic-settings/aliases.md`: the right to call is `grantedDeployment`, and a `READ` share is not.
