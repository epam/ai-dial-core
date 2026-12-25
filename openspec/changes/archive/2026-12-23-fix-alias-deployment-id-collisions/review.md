## What shipped

Platform alias writes reject deployment-name collisions; rebuild errors name both types. The guide and audit skill cover the namespace distinction.

## Verification

`checkstyleMain`, `checkstyleTest`, `AliasPlatformApiTest`, `ConfigPostProcessorAliasTest` and `openspec validate --all --strict` passed.

## Drift from design.md

None.

## Not done

The cross-pod stale-snapshot race affecting deployment writes is deferred by the user.
