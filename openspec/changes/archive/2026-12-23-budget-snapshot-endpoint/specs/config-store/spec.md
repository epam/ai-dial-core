# Spec Delta

## MODIFIED Requirements

### Requirement: Admin role for config
Core SHALL require the admin role for every method on the `platform` bucket of the Configuration API, the metadata
listing, `/v1/admin/*` except `GET /v1/admin/spending-limits` (see budget-snapshot), and the file migration: the
caller is admin as resource-access-control defines it (matches `access.admin.rules`, not a per-request key). A denial
SHALL answer `403` `Forbidden`.

#### Scenario: Non-admin write
- **WHEN** a caller without the `admin` role sends `PUT /v1/interceptors/platform/x` with a valid body
- **THEN** Core answers `403` and writes nothing
