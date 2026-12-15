## MODIFIED Requirements

### Requirement: Bucket, user and schema routes
Core SHALL route `GET /v1/bucket`, `GET /v1/user/info`, `GET /v1/user/limits`, `GET /v1/user/usage`,
`GET /v1/user/offline-credentials`, `POST /v1/user/offline-credentials/(signin|signout)`, `GET /v1/consent`, `GET`,
`POST` and `DELETE /v1/consent/{id}`, `GET`, `POST` and `DELETE /v1/admin-consent/{id}`, and
`GET /v1/application_type_schemas/(schemas|schema|meta_schema)` and
`GET /v1/catalog_schemas/(schemas|schema|meta_schema)` to their handlers.

#### Scenario: Bucket
- **WHEN** an authenticated client sends `GET /v1/bucket`
- **THEN** the bucket handler answers

#### Scenario: Admin consent
- **WHEN** an admin sends `GET /v1/admin-consent/applications/public/dependency-consent-app`
- **THEN** the admin consent handler answers

#### Scenario: Admin-consent suffix on a user consent path
- **WHEN** an admin sends `POST /v1/consent/applications/public/dependency-consent-app/admin-consent` with no body
- **THEN** the user consent handler answers `400` (it demands a body), and no admin consent is stored

#### Scenario: User consent list and revoke
- **WHEN** a user sends `GET /v1/consent` and `DELETE /v1/consent/applications/<bucket>/app`
- **THEN** the user consent handler answers both
