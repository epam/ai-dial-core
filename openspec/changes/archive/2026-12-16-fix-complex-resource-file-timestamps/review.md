## What shipped

Each file entry in a project or skill marker now holds `createdAt`, `updatedAt` and `author`. The v2 files listing and the v1 file metadata report them, so both APIs agree. A single-file write stamps only the written file and keeps its `createdAt`; copy, move and publication carry the source values; a whole-resource `PUT` keeps the values of unchanged files. A marker without a file map gets the values from blob metadata. `docs/universal-file-api.md` describes this.

## Verification

- `./gradlew checkstyleMain checkstyleTest`: passed.
- `:server:test` for `ProjectResourceApiTest`, `SkillResourceApiTest`, `SkillPublicationApiTest`, `ResourceOperationApiTest` and `ComplexResourceServiceTest`: passed. The new project tests fail with the marker overlay disabled.
- `openspec validate --all --strict`: passed. The full suite runs in CI.

## Drift from design.md

None, apart from the test names in the spec and tasks, which now name the classes that exist.

## Not done

- A marker that already has a file map but no per-file values keeps the old v2 values until each file is written.
- Rolling back to an older Core after a resource is written fails to read its marker (see Risks in design.md).
