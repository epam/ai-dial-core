# Review

## What shipped

- The alias pass names the target's url in `grantedDeployment`, next to the `READ` entry; only that field lets the
  key's holder call a deployment past its `userRoles` and `accessibleByPerRequestKey`. It goes on with the grant to
  interceptors and calls back for the target, and stops at a router's decision.
- `aliasName` and `grantedDeployment` are stored only in the keys of an alias call.
- An interceptor's hop finds the grant of a resource target whose decoded name holds a `%`.
- `docs/dynamic-settings/aliases.md` describes the field.

## Verification

- `./gradlew checkstyleMain checkstyleTest`, JDK 25: pass.
- `ApiKeyDataTest`, `DeploymentServiceGrantTest`, `DeploymentServiceTest`, `AliasApiTest`,
  `PerRequestPermissionsApiTest`: pass. The full suite runs in CI.
- `AliasApiTest.readShareDoesNotOpenTargetClosedToPerRequestKeys` fails with the grant check reading the `READ` entry
  (`400` instead of `403`).

## Drift from design.md

None.

## Not done

- A fallback for a key written with `lentDeployment` (D4).
