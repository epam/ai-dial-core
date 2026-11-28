## MODIFIED Requirements

### Requirement: Request body size limit
Core SHALL answer `413`, before the health, version and metadata checks and without credentials, to a request whose
`Content-Length` exceeds `storage.maxUploadedFileSize` (default 536870912) when its `Content-Type` starts with
`multipart/form-data`, or exceeds `resources.maxSize` (default 67108864) otherwise, except a
`POST /v1/admin/system-import` body. A request without a parsable `Content-Length` SHALL be checked as 1024 bytes
long. The body of the answer SHALL be as "Size rejection body" says.

#### Scenario: Oversized JSON body
- **WHEN** `resources.maxSize` is `1024` and a client sends `PUT /v1/conversations/<bucket>/c` with
  `Content-Length: 2048` and `Content-Type: application/json`
- **THEN** Core answers `413` with body `Request body is too large`

#### Scenario: Large system import archive
- **WHEN** a client sends `POST /v1/admin/system-import` with `Content-Type: application/zip` and a `Content-Length`
  larger than `resources.maxSize`
- **THEN** Core does not answer `413` and passes the request on to authentication

## ADDED Requirements

### Requirement: Size rejection body
The body of the `413` of "Request body size limit" SHALL be the plain text `Request body is too large`, except on the
Anthropic API routes (a path that starts with `/anthropic/`), where it SHALL be the plain text
`prompt is too long: request body <length> bytes > <limit> maximum`, with the `Content-Length` that Core checked and
the limit it exceeded.

#### Scenario: Oversized Messages request
- **WHEN** `resources.maxSize` is `1024` and a client sends `POST /anthropic/v1/messages` with `Content-Length: 2048`
  and `Content-Type: application/json`
- **THEN** Core answers `413` with body `prompt is too long: request body 2048 bytes > 1024 maximum`

#### Scenario: Oversized request on another route
- **WHEN** `resources.maxSize` is `1024` and a client sends `POST /openai/v1/responses` with `Content-Length: 2048`
- **THEN** Core answers `413` with body `Request body is too large`

### Requirement: Size rejection is logged
Core SHALL log one WARN line for each `413` of "Request body size limit", with the method, the path, the
`Content-Length` that Core checked, the limit it exceeded and, when the request has one, its trace id.

#### Scenario: Rejection leaves a log line
- **WHEN** `resources.maxSize` is `1024` and a client sends `POST /openai/v1/responses` with `Content-Length: 2048`
- **THEN** Core logs one WARN line that holds `POST`, `/openai/v1/responses`, `2048` and `1024`
