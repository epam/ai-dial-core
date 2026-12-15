# Proposal

## Why

`GET /health` answers `200` when a Redis node does not answer, so it does not report what #872 added the Redis ping
for. Redisson's `pingAll()` reports an unreachable node by returning `false`, not by throwing, and Core ignores the
result.

## What Changes

- `GET /health` answers `500` with an empty body when a Redis node Core knows does not answer the ping within one
  second. It still answers `500` when the call throws, and `200` when every node answers.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `request-routing`: "Health check" — `500` when a node does not answer, not only when the call throws.

## Impact

- **Code:** `HealthCheckController.handle`. **API:** `/health` answers `500` in a case that answered `200`.
- **Motivation:** #2450 (this change covers all of it); #872 asked for the Redis check, which this change makes work.
- **Out of scope:** a separate liveness endpoint that does not depend on Redis, and a setting for the ping timeout.
- **Operators:** a liveness probe on `/health` now restarts Core while Redis does not answer (see design.md).
