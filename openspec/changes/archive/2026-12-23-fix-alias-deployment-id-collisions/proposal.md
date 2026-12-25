## Why

A platform alias can be stored with an existing deployment's ID, breaking the subsequent config rebuild.

## What Changes

- Reject a conflicting platform alias before writing it, and identify both types in rebuild duplicate diagnostics.
- Cover the shared deployment namespace in the write-validation audit skill.

## Capabilities

### Modified Capabilities

- `config-store`: deployment ID uniqueness on write.
- `deployment-aliases`: the shared namespace and duplicate-name failure.

## Impact

Fixes [#2563](https://github.com/epam/ai-dial-core/issues/2563). Public aliases and adding alias manifests are out of scope.
