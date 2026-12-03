# Proposal

## Why

Some agents work with confidential data, and their owners need those conversations kept out of the analytics log,
while the log still records who called the agent and how many tokens it spent. Today Core decides by caller only (a
`secured` key, or `analytics.securedSubject`), so there is no way to say "never log the bodies of agent X" without
hiding every other conversation of the same users.

## What Changes

- A new field on every deployment, `deploymentSecured` (default `false`): models, applications, toolsets,
  interceptors, routers and aliases in the dynamic config, and custom applications and toolsets stored as resources.
- A pass that serves an `deploymentSecured` deployment is a secured pass. Its row has no `request.body`,
  `response.body` or `assembled_response`; every other field (user, deployment, tokens, cost, execution path) is still
  written.
- The rule goes down and up the call chain. Down: the deployment's interceptors and every pass reached with its
  per-request key. Up: every pass above a secured pass in the same trace, when its row is written after the secured
  pass started. A background Responses API job keeps the decision made when it was submitted, and takes the "up"
  rule when its row is written.
- On custom applications and toolsets the field is admin-managed, as `app_identity` and
  `allow_user_external_services` are: a user's write never sets it; the config file, an admin apply, or an admin
  `PUT` to `public` does.

Out of scope:
- Choosing other fields to leave out (for example, only the response body). The flag removes the same three fields a
  secured caller does.
- Rows the rule cannot reach, documented as limits: a sibling row written before the secured pass started, a pass that
  ends after its parent's row was written, requests without a trace (all-zero OpenTelemetry ids), and the error rows
  and MCP rows of a pass above a secured one.
- Routes (`routes.<r>`, application routes): they are not deployments.
- Showing the flag in the deployment listing (`/openai/deployments`, `/openai/applications`, ...).
- Body stores other than the analytics log, such as the Responses API job record in Redis.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `analytics-log`: a new requirement, "Secured deployments"; "Bodies in the analytics row" and "A limit on bodies
  waiting to be logged by default" also leave the bodies out for a secured pass and the passes around it.
- `config-store`: "Admin-managed application fields" covers `deploymentSecured` too, and toolsets as well as
  applications.

## Impact

- Motivation: issue #2425 (hide the conversations of sensitive deployments while keeping the fact of the call and the
  spent tokens). This change covers on/off for the bodies per deployment, down and up the chain. It leaves out
  field-by-field choice and the rows listed as limits above.
- Depends on the `secured-subject` change (PR #2388), which must merge first: this change extends its secured check
  and reuses its row and job-record flag.
- Config: `Deployment.deploymentSecured`, a boolean, in the config module.
- Server: the per-request key carries `deploymentSecured` when it is `true` (a stored Redis record); the trace's usage
  record marks a secured span and its ancestors; the analytics row and the job record use both; the admin-managed
  write mode covers the new field and toolsets.
- Docs: `docs/dynamic-settings/models.md`, `applications.md`, `toolsets.md`, `interceptors.md`, `routers.md`,
  `aliases.md`, `analytics.md`, `keys.md`; `docs/org-units.md`; the application and toolset schemas in
  `docs/open_api_core.yaml`.
- Per request: one boolean read per pass; for a secured pass, a walk over its ancestor spans inside the trace-record
  update `startSpan` already makes. No Redis or blob round trips added.
