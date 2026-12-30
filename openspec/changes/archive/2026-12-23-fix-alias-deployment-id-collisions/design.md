## Context

Platform aliases join the merged config under their short name; public aliases are read by their full resource path.
The rebuild checks six deployment types, but the alias PUT writes before checking the shared namespace.
Manifest validation and apply already check existing aliases for the supported deployment types; alias manifests are not supported.

## Effect per request

None: the added lookup runs only on platform alias writes, not deployment calls.

## Code map

- `ConfigResourceController.java:handleAliasPut` holds the admin bucket locks through validation and writing.
- `ConfigResourceController.java:rejectDuplicateDeploymentId` checks the merged config using `ConfigPostProcessor.java:isDeploymentIdTakenByAnotherDeploymentType`.
- `ConfigPostProcessor.java:processSemantic` and `skipOnDuplicate` track names during rebuild.
- `ConfigManifestSupport.java:validateDeploymentIdUniqueness` checks supported deployment manifests against aliases.
