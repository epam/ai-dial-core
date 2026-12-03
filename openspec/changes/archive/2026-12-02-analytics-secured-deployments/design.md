# Design

## Context

Each pass writes one analytics row, and the row carries a "secured" flag. When the flag is set, the log writer leaves
out `request.body`, `response.body` and `assembled_response` and writes every other field. Today the flag means "the
caller is secured", and the caller travels with the per-request key, so every pass of a chain gets it. A pass that
enters an interceptor chain first resolves the target deployment and then switches the pass to the interceptor. Every
pass adds its span to the trace's usage record in Redis when it starts, and before it writes its row it reads that
record back to sum up what its children used. A pass writes its row only after its origin's response has ended, so
an application's children have normally reported by then. Router and alias rows already have no bodies. A Responses
API background job writes its row later, from a record stored at submit time, after reading the same usage record.
Custom applications and toolsets live in blob storage; `app_identity` and `allow_user_external_services` on them can
be set by an admin only.

```mermaid
sequenceDiagram
    participant U as User
    participant A as App (not secured)
    participant M as Model (deploymentSecured)
    participant R as Trace record (Redis)
    U->>A: request
    A->>M: call with per-request key
    M->>R: start span: mark M and its ancestors
    M-->>A: answer (M's row: no bodies)
    A->>R: read usage before the row
    R-->>A: usage, and "secured below"
    A-->>U: answer (A's row: no bodies)
```

## Decisions

### D1. The flag lives on the deployment, not in a list in the analytics settings
The owner of an agent knows it handles confidential data, so the flag goes where the agent is defined: on the
deployment in the dynamic config, or on the custom application.
**Rejected: `analytics.securedDeployments`, a list of deployment names in Global Settings** - the names of custom
applications would have to be kept in step with the resources, and the flag would live apart from the deployment.

### D2. `deploymentSecured`, a flat boolean
It reuses the word Core already has for the effect (`keys.<k>.secured`, `analytics.securedSubject`; the docs say "as a
secured key does"), and the prefix says it is about the analytics log only. JSON alias `deployment_secured`, as other
deployment fields have one.
**Rejected: `sensitive`** - describes the data, not what Core does, and reads as a promise that nothing stores the
conversation, while the job record, adapters and the app itself still may.
**Rejected: `analyticsOmitBodies`** - exact, but a third word for an effect that already has one.
**Rejected: `analyticsLogging: "full" | "metadata"`** - room for field choice that no one has asked for yet, and an
enum to validate.
**Rejected: `analyticsContent: false`** - a default-true flag set to false.
**Rejected: `secured`** - "secured" alone already names `SecuredResource`, which is about auth.

### D3. The rule goes down and up the chain, through what each pass already shares
Down: the per-request key carries the flag (D4). Up: when a secured pass starts its span, Core marks that span and
every ancestor span in the trace's usage record, in the same locked update that adds the span. A pass reads the
record before it writes its row anyway, so the mark comes back with its usage. An orchestrator above a confidential
agent forwards the data and repeats the answer, so down-only would leave it in the orchestrator's row.
**Rejected: down only** - leaks through every caller above the deployment that is marked.
**Rejected: holding every row of a trace until it ends, to cover siblings too** - rows held in memory for the length
of the trace, and a pass that writes after the root ended still escapes.

### D4. The per-request key carries the flag, set once and never cleared
A pass is secured when its deployment is, when an earlier deployment of the same pass was (an interceptor chain or a
router's candidate is served in the pass of the deployment the client called), or when its incoming per-request key
says so. The key it mints carries the result. The key lives for one request.
**Rejected: looking up every entry of the execution path when the row is written** - an entry that is a custom
application needs a blob read, per row.

### D5. On custom applications and toolsets the field is admin-managed
It goes with `app_identity` and `allow_user_external_services`: a field that changes what the operator controls is set
by the operator. With D3, a user's own secured application would also take the bodies out of the rows of the
company's models it calls, which today only an admin can do (a `secured` key, `analytics.securedSubject`). A
confidential agent is published, and an admin sets the flag on the `public` copy.
**Rejected: any writer may set it** - a user can hide the content of their own calls to the company's models.
**Rejected: users may set it when an operator setting allows** - no such switch exists for other fields, and once it
is on, every user can hide every call.
**Rejected: config deployments only** - the confidential agents of the issue are often published custom
applications.

### D6. The row and the job record reuse the existing flag
"Secured" in the row and `securedApiKey` in the job record already mean "write without bodies"; they are set from
"secured caller, secured pass, or secured below". The job record keeps its shape.
**Rejected: a second flag in the row and the job record** - one more stored field, read by the same check.

### D7. Every deployment type has the field
All config types are admin-only already, and each has one meaning under D3 and D4: on an interceptor, every
deployment it fronts; on a router, its pass and the candidate it picks; on an alias, the calls made through that name.
**Rejected: models, applications and toolsets only** - a validator and an exception in the docs, to forbid a flag
whose effect on the others is clear.

## Differences from today

| What | Today | After | Requirement |
|------|-------|-------|-------------|
| Row of a pass serving an `deploymentSecured` deployment | Bodies written | No bodies | Secured deployments |
| Rows of the calls its interceptors make, and of every pass below it (an interceptor pass writes no row of its own) | Bodies written | No bodies | Secured deployments |
| Rows above it in the trace, written after it started | Bodies written | No bodies | Secured deployments |
| Sibling rows, error and MCP rows above it, untraced requests | Bodies written | Unchanged | Secured deployments |
| `deploymentSecured` on a user's write, copy or move of an application or toolset | - | Dropped on create, kept on update | Admin-managed application fields |
| Application and toolset JSON (GET, stored blob) | - | `deployment_secured: true` when set, absent otherwise | Admin-managed application fields |
| Per-request key in Redis | - | `deploymentSecured: true` when set, absent otherwise | - |
| Trace usage record in Redis | - | A span carries `securedBelow: true` when set | - |
| Deployment listing | - | Unchanged, the flag is not shown | - |

## Effect per request

| | Today | After |
|---|---|---|
| Per pass | - | One boolean read of the deployment, one of the incoming key, one of the usage read |
| Secured pass, `startSpan` | One locked read-modify-write of the trace record | The same update, plus a walk over the ancestor spans in memory |
| Per-request key, trace record | - | One more field in each, only when `true` |
| Redis / blob round trips, body copies | - | None added on a live pass; one usage read when a background job with no usage of its own ends |

Not measured: the walk is bounded by the depth of the call chain, the same walk `updateStats` already does per report.

## Risks / Trade-offs

- [A Core that does not ignore unknown fields refuses a stored per-request key with `deploymentSecured`] → the field is
  left out when `false`, as `rootDeployment` is, and the Migration Plan orders the upgrade. The trace record ignores
  unknown fields.
- [Rows the rule cannot reach: a sibling written before the secured pass started, a pass that writes after its parent,
  untraced requests, error and MCP rows above a secured pass] → documented; to hide a whole conversation, mark the
  deployment the client calls.
- [A callee marked by an admin hides its callers' bodies] → intended (D3); only an admin can set the flag (D5).
- [A trace record lost to eviction or a Redis restart] → the "up" mark is lost with the usage roll-up; the pass's own
  row and the rows below it still follow D4.

## Migration Plan

Upgrade every Core replica before setting `deploymentSecured: true` on any deployment: an older replica can refuse a
per-request key that carries it. Rollback: set it to `false` everywhere, then downgrade. The field defaults to `false`,
so existing configs and resources behave as today.

## Code map

- `config/src/main/java/com/epam/aidial/core/config/Deployment.java` - new field `deploymentSecured`, boolean, default
  `false`, `@JsonAlias({"deploymentSecured", "deployment_secured"})`, `@JsonInclude(NON_DEFAULT)` so that the JSON of a
  deployment without it does not change; `Application.java`'s copy constructor copies it.
- `server/src/main/java/com/epam/aidial/core/server/ProxyContext.java:setDeployment` - a hand-written setter that keeps
  a sticky bit once a secured deployment is set; `ProxyContext.java:isDeploymentSecured` - the bit or the incoming key's
  flag; a field for "secured below" set from the usage read; `ProxyContext.java:isSecured` stays as it is.
- `server/src/main/java/com/epam/aidial/core/server/data/ApiKeyData.java:initFromContext` - sets `deploymentSecured` on
  the minted key; the field with `@JsonInclude(JsonInclude.Include.NON_DEFAULT)`, as `rootDeployment` is kept out when
  null.
- `server/src/main/java/com/epam/aidial/core/server/controller/BaseInterceptorController.java:handle` and
  `ChatCompletionsController.java:serveCandidate` - switch the pass's deployment through `setDeployment`, so the bit
  survives; no change expected.
- `server/src/main/java/com/epam/aidial/core/server/token/TokenStatsTracker.java:TraceContext.addSpan` - for a secured
  pass, marks the span and walks `parentSpanId` with a visited set, as `TraceContext.updateStats` does;
  `TokenStats` gets `securedBelow`; `UsageStats` carries it from `TraceContext.getUsageStats`.
- `server/src/main/java/com/epam/aidial/core/server/controller/BaseDeploymentPostController.java:trackDeploymentStats`
  - sets the context's "secured below" from `UsageStats`; `RouterDecisionFlow.java` reads usage the same way.
- `server/src/main/java/com/epam/aidial/core/server/log/AnalyticsLogContext.java:from` (live) - `secured` from
  `isSecured() || isDeploymentSecured() || securedBelow`; `AnalyticsLogContext.java:from` (job) - from the record's flag
  or the usage read in `BackgroundJobService.java` before the row; a job with no usage of its own now reads the usage
  record too (one Redis read per such job), not only when it has a router row.
- `server/src/main/java/com/epam/aidial/core/server/data/BackgroundJobRecord.java:from` - `securedApiKey` from
  `isSecured() || isDeploymentSecured()`.
- `server/src/main/java/com/epam/aidial/core/server/log/GfLogStore.java:admit`, `GfLogStore.java:append` - unchanged.
- Admin-managed: `server/src/main/java/com/epam/aidial/core/server/service/AdminManagedFieldsWriteMode.java` - a third
  flag `honorDeploymentSecured` and its name in `of`; `ApplicationService.java:prepareAdminManagedFields`;
  `ToolSetService.java:writeToolSet` takes the mode, passed by `ResourceController.java` and
  `ConfigResourceController.java` and `ConfigApplyService.java` as for applications; `PublicationService.java` passes
  `INHERIT_ONLY`. `ToolSetService.java:copyToolSet` (copy, move, publication of a toolset) writes under the lock with
  `computeResource` and keeps the destination's stored value, as `ApplicationService.java:copyApplication` does.
- `server/src/main/java/com/epam/aidial/core/server/alias/AliasPasses.java:build` - the alias pass takes the alias's
  `deploymentSecured`, so the target pass gets it through the key.
- Tests: `SecuredSubjectAnalyticsLogApiTest.java` and `dial-config/secured-subject.json` as the model for
  `SecuredDeploymentAnalyticsLogApiTest.java`; `ResourceBaseTest.java:createLogStore`; `RouterDecisionApiTest.java`
  background-job harness; `EmbeddedCallApiTest.java` (beside "Call from an origin plugin") with
  `config/TestOriginPluginProvider.java`; `DeploymentSecuredAdminFieldApiTest.java` for the admin-managed scenarios, and
  `OrgUnitEditApiTest.java`, whose editor writes `public/Acme`, for "User edit keeps an admin's flag";
  `token/TokenStatsTrackerTest.java` for the ancestor mark. An interceptor pass writes no row of its own, so the
  interceptor scenarios check the rows of the model behind it and of a model it calls.
