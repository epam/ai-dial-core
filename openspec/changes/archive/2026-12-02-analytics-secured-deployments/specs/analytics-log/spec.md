# Spec Delta

## MODIFIED Requirements

### Requirement: Bodies in the analytics row
For a caller that is not secured (see "Secured callers"), Core SHALL write the request body as `request.body` and the
response body as `response.body`, a body over 4 MiB cut there and ending in `>>`, and, for a streamed response that Core
assembled, the assembled response as `assembled_response`, except while the log writer is behind, in the row of an
alias pass (see the two requirements on rows without bodies), and in the rows "Secured deployments" names. For a
secured caller, Core SHALL write none of these three fields.

#### Scenario: Key not secured
- **WHEN** a pass with a key that is not `secured`, whose caller matches no `analytics.securedSubject` rule, writes its
  row, and no deployment of its trace has `deploymentSecured: true`
- **THEN** the row has `request.body` and `response.body` with the bodies of that pass

#### Scenario: Secured key
- **WHEN** a pass with a `secured` key writes its row
- **THEN** the row has no `request.body`, `response.body` or `assembled_response`, and has every other field

#### Scenario: Call from an origin plugin
- **WHEN** plugin `p1` serving application `app` calls model `m` with a key that is not `secured`, whose caller matches
  no `analytics.securedSubject` rule, neither `app` nor `m` has `deploymentSecured: true`, and both passes write their
  rows
- **THEN** `app`'s row and `m`'s row each have their `request.body` and `response.body`

### Requirement: A limit on bodies waiting to be logged by default
When `analytics.maxPendingBodyHeapPercent` (env `aidial.analytics.maxPendingBodyHeapPercent`) is absent, Core SHALL
take it as `10`. When it is 0 or below, Core SHALL keep the bodies of every row that "Bodies in the analytics row" says
carries them, whatever the backlog.

#### Scenario: Setting absent
- **WHEN** the JVM's maximum heap is 10,000 bytes, Core runs without `analytics.maxPendingBodyHeapPercent` (a limit of
  1,000 bytes), a row with a 2,000-byte request body is waiting to be written, and another pass writes its row
- **THEN** that row has no `request.body`, `response.body` or `assembled_response`

#### Scenario: Value 0 or below
- **WHEN** Core runs with `analytics.maxPendingBodyHeapPercent` `0` or `-1`, a row with a 2,000-byte request body is
  waiting to be written, and another pass writes its row
- **THEN** that row has its `request.body` and `response.body`

## ADDED Requirements

### Requirement: Secured deployments
A pass that serves a deployment with `deploymentSecured: true` in the config in force when it runs, or one of its
interceptors, or that is reached with a per-request key minted at or below such a pass, SHALL be a secured pass. Core
SHALL write the row of a secured pass, and the row of every pass above one in the same trace that is written after the
secured pass started, without `request.body`, `response.body` and `assembled_response`, and with every other field.

#### Scenario: Secured model
- **WHEN** model `m` has `deploymentSecured: true` and a caller that is not secured calls `m`
- **THEN** `m`'s row has no `request.body`, `response.body` or `assembled_response`, and has its `deployment`, user
  and token usage

#### Scenario: Streamed call to a secured model
- **WHEN** model `m` has `deploymentSecured: true` and a caller that is not secured sends `m` a streamed chat completion
- **THEN** `m`'s row has no `assembled_response`

#### Scenario: Secured application calls a model
- **WHEN** application `app` has `deploymentSecured: true`, model `m` does not, a caller that is not secured calls
  `app`, and `app` calls `m` with its per-request key
- **THEN** neither `app`'s row nor `m`'s row has a `request.body` or `response.body`

#### Scenario: Application calls a secured model
- **WHEN** model `m` has `deploymentSecured: true`, application `app` does not, and `app`, called by a caller that is not
  secured, calls `m` with its per-request key and then answers its caller
- **THEN** neither `app`'s row nor `m`'s row has a `request.body` or `response.body`

#### Scenario: Two levels above
- **WHEN** application `a` calls application `b` with its per-request key, `b` calls model `m`, only `m` has
  `deploymentSecured: true`, and each answers after its call returns
- **THEN** none of the rows of `a`, `b` and `m` has a `request.body` or `response.body`

#### Scenario: Sibling call after the secured one
- **WHEN** application `app`, not `deploymentSecured`, calls model `m`, which has `deploymentSecured: true`, and then
  calls model `m2`, which does not
- **THEN** `m2`'s row has its `request.body` and `response.body`

#### Scenario: Interceptor of a secured model
- **WHEN** model `m` has `deploymentSecured: true` and interceptor `i` in its `interceptors`, `i` does not, a caller
  that is not secured calls `m`, and `i` calls model `guard` with its per-request key before passing the request on
- **THEN** neither `m`'s row nor `guard`'s row has a `request.body` or `response.body`

#### Scenario: Secured interceptor
- **WHEN** interceptor `i` has `deploymentSecured: true`, models `m1` and `m2` list it in their `interceptors` and do
  not have the flag, a caller that is not secured calls `m1` and then `m2`, and `i` calls model `guard` with its
  per-request key each time
- **THEN** none of the rows of `m1`, `m2` and `guard` has a `request.body` or `response.body`

#### Scenario: Secured router
- **WHEN** router `r` has `deploymentSecured: true`, decides for model `m`, which does not, and a caller that is not
  secured calls `r`
- **THEN** `m`'s row has no `request.body` or `response.body`

#### Scenario: Secured alias
- **WHEN** alias `a` has `deploymentSecured: true` and targets model `m`, which does not, and a caller that is not
  secured calls `a`, then calls `m` directly
- **THEN** `m`'s row of the call through `a` has no `request.body` or `response.body`, and `m`'s row of the direct
  call has both

#### Scenario: Secured application served by an origin plugin
- **WHEN** plugin `p1` serves application `app`, which has `deploymentSecured: true`, and calls model `m` in process
- **THEN** neither `app`'s row nor `m`'s row has a `request.body` or `response.body`

#### Scenario: Public application secured by an admin
- **WHEN** an admin sends `PUT /v1/applications/public/conf-app` with `deploymentSecured: true`, and a caller that is not
  secured calls it
- **THEN** its row has no `request.body` or `response.body`

#### Scenario: Background job of a secured model
- **WHEN** model `m` has `deploymentSecured: true` and a caller that is not secured sends `m` a Responses API request
  with `background: true`, and the job completes
- **THEN** the job's row has no `request.body` or `response.body`

#### Scenario: Flag turned off
- **WHEN** model `m` had `deploymentSecured: true`, the config is reloaded with `m` not `deploymentSecured`, and a caller
  that is not secured calls `m`
- **THEN** `m`'s row has its `request.body` and `response.body`
