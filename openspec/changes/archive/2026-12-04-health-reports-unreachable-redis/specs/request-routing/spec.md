# Spec Delta

## MODIFIED Requirements

### Requirement: Health check
Core SHALL answer `GET /health` without credentials: `200` with an empty body when every Redis node Core knows answers
the ping within one second, and `500` with an empty body when a node does not answer in that time or the call throws.
The path is compared after percent-decoding.

#### Scenario: Healthy
- **WHEN** a client sends `GET /health` with no `API-KEY` or `Authorization` header and Redis is up
- **THEN** Core answers `200` with an empty body

#### Scenario: Redis does not answer
- **WHEN** Redis has stopped and a client sends `GET /health` with no `API-KEY` or `Authorization` header
- **THEN** Core answers `500` with an empty body
