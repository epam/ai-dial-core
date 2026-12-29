## MODIFIED Requirements

### Requirement: Write visible on return
Core SHALL apply a successful Configuration API write or delete to the merged config before answering, so the
next request on that pod sees it; other pods SHALL apply it on the resource event, and every pod SHALL converge on
the next full rebuild.

#### Scenario: New key authenticates at once
- **WHEN** an admin sends `PUT /v1/keys/platform/test-key-auth` with `{"key":"secret-auth-roundtrip","project":"projA","roles":["admin"],"expiresAt":"<30 days from now>"}`
  and Core answers `200`
- **THEN** `GET /v1/bucket` with `Api-key: secret-auth-roundtrip` answers `200`
