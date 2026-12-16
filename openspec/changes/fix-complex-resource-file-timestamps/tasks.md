## 1. Per-file timestamps and author

- [ ] 1.1 Write the tests first: one per scenario in `specs/resource-listing/spec.md`, named there
- [ ] 1.2 Add `createdAt`, `updatedAt`, `author` to `FolderResourceMarker.ResourceFileMetadata` (nullable)
- [ ] 1.3 Stamp in `writeFile` and `putCopiedFile`; carry in `copyOnWriteLocked`, `copyResourceLocked` and whole-resource `put` (D2)
- [ ] 1.4 Report the marker values in `listFiles` and `readFileMetadata`; fill them in `currentFileMetadata` for a marker without a file map (D1, D3)
- [ ] 1.5 Check `docs/universal-file-api.md` for timestamp wording and update it
- [ ] 1.6 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests` for `ProjectResourceApiTest`, `SkillResourceApiTest`, `ResourceOperationApiTest`, `PublicationApiTest`, `ComplexResourceServiceTest`
- [ ] 1.7 `npx -y @fission-ai/openspec@1.14.3 validate --all --strict`
