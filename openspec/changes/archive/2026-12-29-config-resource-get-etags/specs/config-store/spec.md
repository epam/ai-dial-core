## MODIFIED Requirements

### Requirement: Per-entity GET is blob-only
GET of a config entity URL SHALL read stored blobs only: `200` with entity JSON including `name`,
`status: "valid"` and the current `ETag`, or `404` for an absent blob, file-only entity or empty name.
Model, role, key, route and schema GETs SHALL check `If-Match` first (`412` on mismatch), then
`If-None-Match` (`304` with no body on match). A successful conditional GET SHALL include the current ETag.
Existing bucket bindings and entity-name projections SHALL remain unchanged.

#### Scenario: File entity not addressable
- **WHEN** an admin GETs the config entity URL for model `test-model-v1`, which exists only in file configuration
- **THEN** Core answers `404`

#### Scenario: Conditional GET
- **WHEN** an admin creates model `cond-304` and GETs its config entity URL with `If-None-Match` equal to the creating PUT's ETag
- **THEN** Core answers `304` with no body; a stale `If-None-Match` gets `200` with the full body and current ETag

#### Scenario: Plain GET returns the stored ETag
- **WHEN** an admin creates a valid model, role, key, route or schema and GETs its config entity URL
- **THEN** Core answers `200` with the same ETag as the creating PUT

#### Scenario: Matching If-Match on GET
- **WHEN** an admin GETs a valid model, role, key, route or schema with `If-Match` equal to its stored ETag
- **THEN** Core answers `200` with the current ETag

#### Scenario: Stale If-Match on GET
- **WHEN** an admin GETs a valid model, role, key, route or schema with a stale `If-Match`
- **THEN** Core answers `412`

#### Scenario: If-Match fails before If-None-Match
- **WHEN** an admin GETs a valid model, role, key, route or schema with a stale `If-Match` and a matching `If-None-Match`
- **THEN** Core answers `412`, not `304`
