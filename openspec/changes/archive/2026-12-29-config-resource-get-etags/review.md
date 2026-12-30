## What shipped
Key and route GETs return the stored ETag and enforce If-Match before If-None-Match. Other types retain their blob reads.
Parameterized tests cover five types. The 412 description no longer excludes GET/HEAD; GET annotations are unchanged.

## Verification
- Merged Gradle 9 checkstyle and `ConfigResourceConditionalHeaderTest` / `ConfigEntityWriteApiTest`: passed.
- Merged OpenSpec specification validation: passed.

## Drift from design.md
Development integration narrows the fix to the key/route helper and retains other blob reads; the design now reflects this.

## Not done
The full suite runs in CI.
