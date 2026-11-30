## ADDED Requirements

### Requirement: Root deployment in the analytics row
Every analytics row SHALL carry `root_deployment`, after `parent_deployment` or, without one, after `deployment`: the
first deployment or route of the request's call chain that is not an interceptor. A call an interceptor makes with only
interceptors before it in the chain SHALL get the deployment those interceptors stand in front of. A background
Responses job's row SHALL get the value of the request that started it. A root request that names no deployment or
route SHALL have none.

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

#### Scenario: Interceptor calling another model
- **WHEN** the config declares `globalInterceptors: ["i1"]`, a client calls model `m`, and `i1` calls model `guard`
  with the key Core sent it
- **THEN** `guard`'s row has `execution_path` `["i1", "guard"]`, `parent_deployment` `i1` and `root_deployment` `m`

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

#### Scenario: Application calling an unknown deployment
- **WHEN** application `app` calls a deployment that does not exist with the key Core sent it
- **THEN** that call's row has no `deployment` and has `root_deployment` `app`
