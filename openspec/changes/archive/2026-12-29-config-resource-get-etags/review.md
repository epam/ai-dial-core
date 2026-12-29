## What shipped
Config entity GETs return the stored ETag and enforce If-Match before If-None-Match. Parameterized tests cover
models, roles, keys, routes and schemas. The 412 description no longer excludes GET/HEAD; GET annotations are unchanged.

## Verification
- Gradle 8.14.5 checkstyle and `ConfigResourceConditionalHeaderTest` / `ConfigEntityWriteApiTest`: passed.
- Strict OpenSpec change and canonical spec validation: passed.

## Drift from design.md
None.

## Not done
Gradle 8.10.2 wrapper checks need package credentials. Existing merge conflicts with development remain.
The full suite runs in CI.
