## MODIFIED Requirements

### Requirement: Encrypted bucket names in resource URLs
Core SHALL address a private resource as `<type>/<bucket>/<path>` where `<bucket>` is the AES-encrypted, Base58-encoded
bucket location, and SHALL treat `public` as the public bucket. A bucket segment of the form `sa-<UUID>` (the UUID in
lowercase) SHALL NOT be decrypted: it names the bucket `ServiceAccounts/<sa-id>/` of that service account. A bucket
segment that does not decrypt SHALL be answered `400` with body `Url has invalid bucket: <url>` before any access
check.

#### Scenario: Undecryptable bucket
- **WHEN** a client sends `PUT /v1/files/testbucket/` with a multipart file
- **THEN** Core answers `400` with body `Url has invalid bucket: files/testbucket/`

#### Scenario: Service account bucket
- **WHEN** an admin sends `PUT /v1/files/sa-3f2c9e1a-0000-4000-8000-000000000001/a.txt` with a file
- **THEN** Core answers `200` and stores it at `ServiceAccounts/sa-3f2c9e1a-0000-4000-8000-000000000001/files/a.txt`

#### Scenario: Segment that only resembles an account id
- **WHEN** a client sends `PUT /v1/files/sa-3F2C9E1A-0000-4000-8000-000000000001/a.txt` (uppercase) or
  `PUT /v1/files/sa-1234/a.txt`
- **THEN** Core answers `404` with body `Route is not found`, as for any bucket segment that is not a bucket name

#### Scenario: Resembling segment in a resource reference
- **WHEN** a request body names the resource `files/sa-1234/a.txt` where a resource URL is expected
- **THEN** Core answers `400` with body `Url has invalid bucket: files/sa-1234/a.txt`

### Requirement: Admin access
Core SHALL treat a caller as admin when it does not use a per-request key and its roles or claims match
`access.admin.rules` (default `[{"function":"CONTAIN","source":"roles","targets":["admin"]}]`; an empty list matches
everyone; the Configuration API fails closed instead, see config-store). An admin SHALL get `READ`, `WRITE` and
`SHARE` on the `public` bucket, on publication review buckets and under `public/deployments/`, `READ` and `WRITE`
(not `SHARE`) on every service account bucket `ServiceAccounts/<sa-id>/` (service-accounts), and SHALL get no admin
grant on user buckets.

#### Scenario: Admin writes public
- **WHEN** a JWT with role `admin` sends `PUT /v1/applications/public/admin-write-app` with a valid application body
- **THEN** Core answers `200`

#### Scenario: Admin denied on a user bucket
- **WHEN** a JWT with role `admin` sends `GET /v1/applications/<b1>/owner-app` that `proxyKey1` owns and has not shared
- **THEN** Core answers `403`

#### Scenario: Admin writes a service account bucket
- **WHEN** a JWT with role `admin` sends `PUT /v1/files/<sa-id>/a.txt` with a file
- **THEN** Core answers `200`, and a user without the role gets `403` for the same request

#### Scenario: Admin permissions in a service account bucket
- **WHEN** a JWT with role `admin` sends `GET /v1/metadata/files/<sa-id>/a.txt?permissions=true` for a stored file
- **THEN** Core answers `200` with `"permissions":["READ","WRITE"]`

#### Scenario: Application is never admin
- **WHEN** an application calls with a per-request key whose initiator has role `admin`
- **THEN** approving a publication is answered `403`
