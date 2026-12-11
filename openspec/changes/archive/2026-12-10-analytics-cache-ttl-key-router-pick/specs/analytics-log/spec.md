## ADDED Requirements

### Requirement: API key in the analytics row
Every row of a chain started with an API key that has an id, and no token, SHALL carry `api_key` with `id`, the key's
id (`keys/platform/<name>`), after `cost_object`, whatever `spendingLimits.mode` is: the root's row, the rows of the calls
below it, the router's row and a background Responses job's row, which carries the key that started the job. A row of
a chain started with a token, or with a file key that declares no `id`, SHALL carry no `api_key`.

#### Scenario: Direct call with a key
- **WHEN** `spendingLimits.mode` is `off` and a client with the file key `imf-file-secret`, declared with `"id": "keys/platform/imf-app"`, calls model `m`
- **THEN** the row has `"api_key":{"id":"keys/platform/imf-app"}` right after `cost_object`

#### Scenario: Model called by an application
- **WHEN** `spendingLimits.mode` is `off`, a client with key `imf-file-secret` calls application `app`, and `app` calls model `m`
  with the key Core sent it
- **THEN** both rows have `api_key.id` `keys/platform/imf-app`

#### Scenario: File key without an id
- **WHEN** a config file declares key `edu-file-secret` without an `id` and a client with it calls model `m`
- **THEN** the row has no `api_key`

#### Scenario: Token caller
- **WHEN** a caller with a token calls model `m`
- **THEN** the row has no `api_key`

#### Scenario: Background job
- **WHEN** a client with key `imf-file-secret` starts a background Responses job on model `m` and the job ends
- **THEN** the row Core writes from the job record has `api_key.id` `keys/platform/imf-app`
