## MODIFIED Requirements

### Requirement: Secured deployments
A pass that serves a deployment with `analyticsSecured: true` in the config in force when it runs, or one of its
interceptors, that is reached with a per-request key minted at or below such a pass, or that starts under a caller
already above one, SHALL be a secured pass. Core SHALL write the rows of a secured pass and of every pass above one in
the same trace written after it started, error and MCP rows included, without `request.body`, `response.body` and
`assembled_response`.

#### Scenario: Secured model
- **WHEN** model `m` has `analyticsSecured: true` and a caller that is not secured calls `m`
- **THEN** `m`'s row has no `request.body`, `response.body` or `assembled_response`, and has its `deployment`, user
  and token usage

#### Scenario: Streamed call to a secured model
- **WHEN** model `m` has `analyticsSecured: true` and a caller that is not secured sends `m` a streamed chat completion
- **THEN** `m`'s row has no `assembled_response`

#### Scenario: Secured application calls a model
- **WHEN** application `app` has `analyticsSecured: true`, model `m` does not, a caller that is not secured calls
  `app`, and `app` calls `m` with its per-request key
- **THEN** neither `app`'s row nor `m`'s row has a `request.body` or `response.body`

#### Scenario: Application calls a secured model
- **WHEN** model `m` has `analyticsSecured: true`, application `app` does not, and `app`, called by a caller that is not
  secured, calls `m` with its per-request key and then answers its caller
- **THEN** neither `app`'s row nor `m`'s row has a `request.body` or `response.body`

#### Scenario: Two levels above
- **WHEN** application `a` calls application `b` with its per-request key, `b` calls model `m`, only `m` has
  `analyticsSecured: true`, and each answers after its call returns
- **THEN** none of the rows of `a`, `b` and `m` has a `request.body` or `response.body`

#### Scenario: Sibling call after the secured one
- **WHEN** application `app`, not `analyticsSecured`, calls model `m`, which has `analyticsSecured: true`, and then
  calls model `m2`, which does not
- **THEN** `m2`'s row has no `request.body` or `response.body`

#### Scenario: Sibling call before the secured one
- **WHEN** application `app`, not `analyticsSecured`, calls model `m2`, which does not have `analyticsSecured`, and
  then calls model `m`, which has `analyticsSecured: true`
- **THEN** `m2`'s row has its `request.body` and `response.body`

#### Scenario: Call of a caller further up after the secured one
- **WHEN** application `a` calls application `b` with its per-request key, `b` calls model `m`, which has
  `analyticsSecured: true`, and after `b` answers, `a` calls model `m2`, which does not
- **THEN** `m2`'s row has no `request.body` or `response.body`

#### Scenario: Broken stream above a secured call
- **WHEN** application `app`, not `analyticsSecured`, calls model `m`, which has `analyticsSecured: true`, and then
  its streamed answer breaks before it ends
- **THEN** `app`'s error row has no `request.body` or `response.body`

#### Scenario: MCP call above a secured call
- **WHEN** toolset `t`, not `analyticsSecured`, gets the per-request key, and its MCP server calls model `m`, which has
  `analyticsSecured: true`, with that key before it answers an MCP request
- **THEN** `t`'s row has no `request.body` or `response.body`

#### Scenario: Interceptor of a secured model
- **WHEN** model `m` has `analyticsSecured: true` and interceptor `i` in its `interceptors`, `i` does not, a caller
  that is not secured calls `m`, and `i` calls model `guard` with its per-request key before passing the request on
- **THEN** neither `m`'s row nor `guard`'s row has a `request.body` or `response.body`

#### Scenario: Secured interceptor
- **WHEN** interceptor `i` has `analyticsSecured: true`, models `m1` and `m2` list it in their `interceptors` and do
  not have the flag, a caller that is not secured calls `m1` and then `m2`, and `i` calls model `guard` with its
  per-request key each time
- **THEN** none of the rows of `m1`, `m2` and `guard` has a `request.body` or `response.body`

#### Scenario: Secured router
- **WHEN** router `r` has `analyticsSecured: true`, decides for model `m`, which does not, and a caller that is not
  secured calls `r`
- **THEN** `m`'s row has no `request.body` or `response.body`

#### Scenario: Fallback after a secured candidate
- **WHEN** router `r`, which does not have `analyticsSecured`, decides for models `m1`, which has `analyticsSecured:
  true`, and `m2`, which does not, and `m1` fails so the pass falls back to `m2`
- **THEN** `m2`'s row has no `request.body` or `response.body`: the pass already served a secured deployment

#### Scenario: Secured alias
- **WHEN** alias `a` has `analyticsSecured: true` and targets model `m`, which does not, and a caller that is not
  secured calls `a`, then calls `m` directly
- **THEN** `m`'s row of the call through `a` has no `request.body` or `response.body`, and `m`'s row of the direct
  call has both

#### Scenario: Secured application served by an origin plugin
- **WHEN** plugin `p1` serves application `app`, which has `analyticsSecured: true`, and calls model `m` in process
- **THEN** neither `app`'s row nor `m`'s row has a `request.body` or `response.body`

#### Scenario: Public application secured by an admin
- **WHEN** an admin sends `PUT /v1/applications/public/conf-app` with `analyticsSecured: true`, and a caller that is not
  secured calls it
- **THEN** its row has no `request.body` or `response.body`

#### Scenario: Background job of a secured model
- **WHEN** model `m` has `analyticsSecured: true` and a caller that is not secured sends `m` a Responses API request
  with `background: true`, and the job completes
- **THEN** the job's row has no `request.body` or `response.body`

#### Scenario: Flag turned off
- **WHEN** model `m` had `analyticsSecured: true`, the config is reloaded with `m` not `analyticsSecured`, and a caller
  that is not secured calls `m`
- **THEN** `m`'s row has its `request.body` and `response.body`
