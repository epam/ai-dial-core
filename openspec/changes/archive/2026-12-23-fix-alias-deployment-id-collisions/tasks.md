## 1. Alias deployment uniqueness

- [x] Reject platform alias collisions before writes and retain public alias behavior.
- [x] Include both types in rebuild duplicate diagnostics without changing processing order.
- [x] Update the validation audit skill for shared namespaces and all supported write paths.
- [x] Document the platform and public alias namespace distinction in `docs/dynamic-settings/aliases.md`.
- [x] Test platform collisions and reload (`AliasPlatformApiTest.platformAliasRejectsOtherDeploymentNamesBeforeWriting`),
      public namespace (`publicAliasCanUseDeploymentShortName`), reverse manifest collisions
      (`modelWritesCannotTakePlatformAliasName`), and rebuild diagnostics (`ConfigPostProcessorAliasTest`).
- [x] Test that model writes colliding with applications and routers write nothing
      (`AliasPlatformApiTest.modelNamesTakenByOtherDeploymentsAreRejected`).
- [x] Run `./gradlew checkstyleMain checkstyleTest` and the touched test classes with `--tests`.
