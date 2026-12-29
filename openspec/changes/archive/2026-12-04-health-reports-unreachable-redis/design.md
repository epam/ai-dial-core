# Design

## Context

`Proxy` answers `GET /health` before authentication by calling `HealthCheckController.handle`. The controller runs
Redisson's `pingAll()` on a worker thread: it pings every node Redisson knows, one second each, and returns `false`
when a node does not answer. The controller answers `200` whenever the call returns and `500` only when it throws, so
an unreachable node still gives `200`.

## Decisions

### D1. A node that does not answer fails `/health`

`/health` is the only signal a load balancer or Kubernetes gets about Core's Redis, and a Core that cannot reach a
node fails requests that touch it. Reading the `false` makes the check do what #872 added it for.

**Rejected: keep `200` and only document it** — the Redis check would stay a no-op, and probes would keep routing
traffic to a Core that cannot reach Redis.

**Rejected: add a Redis-free liveness endpoint in the same change** — a new route is a separate API decision; a
deployment can already use `GET /version` for liveness.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| `GET /health`, a Redis node does not answer the ping | `200` | `500` | Health check |
| `GET /health`, every node answers | `200` | `200` | same |
| `GET /health`, the ping call throws | `500` | `500` | same |

## Effect per request

None: `/health` already pings every node; only the result is now read. Other routes are untouched.

## Risks / Trade-offs

- A liveness probe on `/health` restarts Core while Redis does not answer. A restarted Core can fail to start until
  Redis is back, so a Redis outage can become a crash loop. Readiness on `/health` takes Core out of rotation instead.

## Migration Plan

none — deployments that use `/health` as a liveness probe and do not want restarts on a Redis outage point liveness at
`GET /version`.

## Code map

- `HealthCheckController.handle` — read the `Boolean` from `pingAll()`; `500` when it is not `true`.
- `HealthCheckController.getRedisNodes` — unchanged; picks cluster, single, master-slave or sentinel nodes.
- `Proxy.handleRequest` — `HEALTH_CHECK_PATH`, the unauthenticated short-circuit; unchanged.
- Redisson `RedissonBaseNodes.pingAll` — one-second ping per node, `false` on a failure.
- Tests: `HealthCheckControllerTest` (true, false, throws); `HealthCheckApiTest` (stops `ResourceBaseTest.redis`).
