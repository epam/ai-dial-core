## ADDED Requirements

### Requirement: Service account routes
Core SHALL route `GET`, `POST`, `PUT` and `DELETE` on `/v1/service_accounts/{bucket}/{path}` and `GET` on
`/v1/metadata/service_accounts/{bucket}/{path}`, `{bucket}` `[a-zA-Z0-9_-]+`, to the config entity API, and `POST` on
`/v1/service_accounts/{bucket}`, with no path and no trailing slash, to the same API, where it creates a service
account (service-accounts).

#### Scenario: Service account entity
- **WHEN** an authenticated client sends `GET /v1/service_accounts/platform/sa-3f2c9e1a-0000-4000-8000-000000000001`
- **THEN** the config entity API receives type `service_accounts`, bucket `platform`, path
  `sa-3f2c9e1a-0000-4000-8000-000000000001`

#### Scenario: Service account creation
- **WHEN** an authenticated client sends `POST /v1/service_accounts/platform`
- **THEN** the config entity API receives type `service_accounts`, bucket `platform` and an empty path, and answers
  `403` unless the caller is admin
