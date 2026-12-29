## ADDED Requirements

### Requirement: Timestamps and author of complex files
For a file of a project or skill, the v2 files listing and the v1 file metadata SHALL report the same `createdAt`,
`updatedAt` and `author`. They SHALL change only when that file is written. Writing an existing file SHALL keep its
`createdAt`.

#### Scenario: Write to another file
- **WHEN** a client writes `files/conversations/a.json`, waits, writes `files/conversations/b.json`, and requests both APIs for `a.json`
- **THEN** both report the `createdAt`, `updatedAt` and `author` of the `a.json` write, and the v2 listing reports a later `updatedAt` for `b.json`
- **Test:** `ProjectResourceApiTest.testFileTimestampsFollowTheFileWrite`; `SkillResourceApiTest.testFileTimestampsFollowTheFileWrite`

#### Scenario: Rewrite of an existing file
- **WHEN** a client writes `a.json` again with new content
- **THEN** `createdAt` is unchanged, `updatedAt` is later, and `author` is unchanged, as for a plain file
- **Test:** `ProjectResourceApiTest.testFileTimestampsFollowTheFileWrite`

### Requirement: Whole-resource operations keep file timestamps
A copy, move or publication of a project or skill SHALL keep the `createdAt`, `updatedAt` and `author` of every file. A
whole-resource `PUT` SHALL keep them for every file whose content did not change. For a resource stored before this
change, both APIs SHALL report the values stored with the file.

#### Scenario: Copy, move and publication of a resource
- **WHEN** a client copies or moves a project (or skill) with `/v1/ops/resource/copy` or `/v1/ops/resource/move`, or a skill is published
- **THEN** every file at the destination reports the `createdAt`, `updatedAt` and `author` it had at the source, in both APIs
- **Test:** `ProjectResourceApiTest.testMoveAndCopyKeepFileTimestamps`; `SkillPublicationApiTest.testPublishedSkillKeepsFileTimestamps`

#### Scenario: Whole-resource PUT
- **WHEN** a client replaces a resource with a multipart `PUT` in which one file changed and the others did not
- **THEN** the unchanged files keep their `createdAt`, `updatedAt` and `author`; the changed file keeps its `createdAt` and gets a new `updatedAt` and `author`
- **Test:** `ProjectResourceApiTest.testWholePutKeepsTimestampsOfUnchangedFiles`

#### Scenario: Resource stored before this change
- **WHEN** a marker has no per-file timestamps and a client requests the file in both APIs
- **THEN** both answer 200 with the values stored with the file blob
- **Test:** `ComplexResourceServiceTest.testLegacyMarkerFileTimestamps`
