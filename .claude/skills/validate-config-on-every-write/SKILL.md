---
name: validate-config-on-every-write
description: Make a rule that the config rebuild enforces on an entity also run before the blob is written, on every supported write path (e.g. PUT, /v1/admin/validate and /v1/admin/apply). Use when adding a validation to ConfigPostProcessor or auditing an entity type whose rule runs only at reload.
argument-hint: "[<entity-type>] [<rule>]"
allowed-tools: Read, Grep, Glob
---

# Validate on every write path

Arguments: `$ARGUMENTS` — optionally the entity type (e.g. `route`, `translator`) and the rule to enforce (e.g.
`BEARER upstream needs a key`). With none, audit every entity type for rules that run only at reload.

**Rule:** whatever the rebuild (`ConfigPostProcessor`) rejects, a write must reject first.

**Why:** a rule checked only at reload lets a write store a blob the next rebuild rejects. The caller gets a `500` (apply
says `APPLIED`), the blob stays, and under `onInvalidEntity: abort` the pod will not start. Seen with model invariants
(#2001) and route `BEARER` upstream without a `key` (#2225).

## Steps

1. Find all rebuild rules affecting the entity, including shared checks in `processSemantic` (such as deployment ID
   uniqueness), not only `validateSingle<Entity>`. Entity invariants and namespace collisions are hard at every gate;
   reference checks (such as interceptor names) follow their own `softValidation` policy.
2. Put the invariants in one `validate<Entity>Invariants(entity, ..., warnings)` and call it from the rebuild too, so the
   gate cannot drift (see `validateModelInvariants`, `validateRouteInvariants`). For a shared namespace, use a shared
   check against the appropriate config snapshot; do not treat a cross-entity collision as an entity-only invariant.
3. Call it before the write on every path. An empty `-> { }` arm or a missing `instanceof` branch is the gap.
   Enumerate all entity kinds sharing a namespace and test collisions in both directions. Check each kind's actual
   entry points, including dedicated handlers and service writes, and distinguish platform entities from public
   resources with full-path names. A manifest kind may be unsupported; verify this rather than assuming a gate exists.
   Namespace checks must use the current merged or batch scratch config under the write's existing locks.

   | Path | Place | Failure |
   |---|---|---|
   | `PUT` | `ConfigResourceController.handlePut`, after the secret merge, before `putResource` | `422` via `rejectWithValidationWarnings` |
   | validate | `ConfigValidationService.validateOnly` | `FAILED` |
   | apply | `ConfigApplyService`, before the blob write | `FAILED` |

   Applications and toolsets: hook in `ApplicationService` / `ToolSetService`.
4. Tests in the existing API classes: `PUT` gives `422`, `GET` gives `404`, a retry with `If-None-Match: *` gives `200`
   (nothing was written); an update omitting a secret passes; validate and apply with `precheck: false` give `FAILED`.
   For a namespace conflict, use its documented status (normally `409`), verify no blob was written and reload succeeds;
   test same-type updates and non-conflicting namespaces as well as both directions of each collision.
5. Use the OpenSpec flow for a behavior change, updating `config-store` and any other affected capability; update
   operator docs when needed.

## Traps

- `PUT` checks the merged entity; apply checks the manifest as sent.
- The gate has no entity name yet; keep message prefixes null-safe.
- Do not change the rebuild's behaviour.

Present the plan and wait for approval before editing code; use the OpenSpec flow.
