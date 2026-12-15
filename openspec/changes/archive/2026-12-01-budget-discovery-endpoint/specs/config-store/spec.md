# Spec Delta

## ADDED Requirements

### Requirement: Assignment display name
Core SHALL accept an optional string `displayName` on a policy assignment in per-assignment PUT and admin manifests,
retain a supplied string on reads, and leave the assignment unnamed on omission or null. An empty or whitespace-only
string SHALL remain valid. The name SHALL NOT change the assignment path or its grants. A non-string value SHALL
get 400.

#### Scenario: Assignment name survives a write and reload
- **WHEN** an admin PUTs a valid assignment with `displayName: "Alice's budget"` and reloads the configuration
- **THEN** GET of the assignment returns that name and the same path

#### Scenario: Assignment name in a manifest
- **WHEN** an admin validates and applies a `PolicyAssignment` manifest with a `displayName`
- **THEN** validation and apply succeed and GET returns the name

#### Scenario: Not a string
- **WHEN** an admin PUTs an assignment with `displayName: 5`
- **THEN** Core answers 400 and writes nothing
