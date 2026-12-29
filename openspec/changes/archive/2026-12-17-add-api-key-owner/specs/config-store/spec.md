## ADDED Requirements

### Requirement: API key owner contact
An API key SHALL accept an optional `owner` string as contact information and return it unchanged on reads.

#### Scenario: Create and read a contact
- **WHEN** an admin sends `PUT /v1/keys/platform/team-key` with a valid key and `owner: "contact@example.com"`
- **THEN** Core answers `200`, and `GET /v1/keys/platform/team-key` returns `owner: "contact@example.com"`
