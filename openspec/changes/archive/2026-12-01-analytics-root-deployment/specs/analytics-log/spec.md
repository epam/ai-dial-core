## ADDED Requirements

### Requirement: Root deployment in the analytics row
An analytics row SHALL carry `root_deployment`, after `deployment` and `parent_deployment`, before `execution_path`: the
deployment or route the client called in the request that started the chain. All rows of one request SHALL carry the
same value, the calls an interceptor makes, the calls below them and a background Responses job's row included. A row
SHALL have none when Core answers a client's own call before it resolves the deployment or route, or when its call's
key has no root.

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

#### Scenario: Deployment with its own interceptor
- **WHEN** model `m` has `interceptors: ["i2"]` and a client calls `m`
- **THEN** `m`'s row has `execution_path` `["i2", "m"]` and `root_deployment` `m`

#### Scenario: Decided request behind an interceptor
- **WHEN** a client calls router `r1` in decision mode and the router chooses model `m-int`, which has
  `interceptors: ["i2"]`
- **THEN** `m-int`'s row has `execution_path` `["r1", "i2", "m-int"]`, and it and the router row both have
  `root_deployment` `r1`

#### Scenario: Interceptor calling another model
- **WHEN** the config declares `globalInterceptors: ["i1"]`, a client calls model `m`, and `i1` calls model `guard`
  with the key Core sent it, so that `guard`'s call goes through `i1` too
- **THEN** `guard`'s row has `execution_path` `["i1", "i1", "guard"]`, `parent_deployment` `i1` and
  `root_deployment` `m`

#### Scenario: Decided background job
- **WHEN** a client sends `POST /openai/v1/responses` with `{"model": "r3", "background": true, "input": "hi"}`, the
  router `r3` answers `{"candidates": ["gpt-4"]}` and the job later ends
- **THEN** the `gpt-4` row and the router row that Core writes when the job ends both have `root_deployment` `r3`

#### Scenario: Route
- **WHEN** a client calls a config route `r`
- **THEN** the row has `route_name` `r` and `root_deployment` `r`

#### Scenario: Refused call
- **WHEN** a client's call to model `m` is refused with `429` by `m`'s rate limit
- **THEN** the row has `deployment` `m` and `root_deployment` `m`

#### Scenario: Unknown deployment
- **WHEN** a client calls a deployment that does not exist
- **THEN** the client gets `404` and the row has neither `deployment` nor `root_deployment`

#### Scenario: Forbidden deployment
- **WHEN** a client calls model `m`, whose `userRoles` do not include the client's role
- **THEN** the client gets `403` and the row has neither `deployment` nor `root_deployment`

#### Scenario: Application calling an unknown deployment
- **WHEN** application `app` calls a deployment that does not exist with the key Core sent it
- **THEN** that call's row has no `deployment` and has `root_deployment` `app`
