## ADDED Requirements

### Requirement: Root deployment in the analytics row
Every analytics row SHALL carry `root_deployment` right after `parent_deployment`: the deployment or route the client
called in the request that started the chain, which is the first entry of the chain's execution path that is not an
interceptor. Every row of one request SHALL carry the same value, a background Responses job's row included. A row of
a root request that names no deployment or route SHALL have none.

#### Scenario: Direct call
- **WHEN** a client calls model `m`
- **THEN** the row has `deployment` `m`, no `parent_deployment`, and `root_deployment` `m`

#### Scenario: Application calling a model
- **WHEN** a client calls application `app` and `app` calls model `gpt-4` with the key Core sent it
- **THEN** both rows have `root_deployment` `app`

#### Scenario: Alias
- **WHEN** a client calls alias `assistant`, which targets `gpt-4-internal`
- **THEN** the row of `assistant` and the row of `gpt-4-internal` both have `root_deployment` `assistant`

#### Scenario: Router in decision mode behind an alias
- **WHEN** a client calls alias `tier`, which targets router `r1` in decision mode, and the router chooses alias
  `channel`, whose target is model `m`
- **THEN** the rows of `tier`, `channel` and `m` and the router row of `r1` all have `root_deployment` `tier`

#### Scenario: Global interceptor
- **WHEN** the config declares `globalInterceptors: ["i1"]` and a client calls model `m`
- **THEN** `m`'s row has `execution_path` `["i1", "m"]` and `root_deployment` `m`

#### Scenario: Deployment with its own interceptors
- **WHEN** model `m` has `interceptors: ["i2"]` and a client calls `m`
- **THEN** `m`'s row has `execution_path` `["i2", "m"]` and `root_deployment` `m`

#### Scenario: Decided background job
- **WHEN** a client sends `POST /openai/v1/responses` with `{"model": "r3", "background": true, "input": "hi"}`, the
  router `r3` answers `{"candidates": ["gpt-4"]}` and the job later ends
- **THEN** the `gpt-4` row and the router row that Core writes when the job ends both have `root_deployment` `r3`

#### Scenario: Unknown deployment
- **WHEN** a client calls a deployment that does not exist
- **THEN** the client gets `404` and the row has neither `deployment` nor `root_deployment`
