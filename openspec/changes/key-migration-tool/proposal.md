# Proposal

## Why

With `spendingLimits.mode: enforce` Core refuses to start while any key is bound to no budget. A deployment upgrading
from the role `costLimit` must bind every key — API-managed and file-config — before the switch, and the binding is
also where this period's spend is kept or lost. Doing that by hand over the admin API is error-prone at hundreds of
keys.

## What Changes

- A standalone Python 3 operator CLI under `tools/key_budget_migration/` (standard library only, run as
  `python -m tools.key_budget_migration`), no Core change: it drives the existing admin API.
- `plan` writes a reviewable JSON plan: every API-managed key (from the key listing) and every file-config key (from
  an operator-supplied `aidial.config.json`), each with a proposed budget policy derived from the cost limit the key
  has today, the binding, the `copyCounters` choice, and every key it cannot propose for, with the reason.
- `apply` executes a reviewed plan through the admin API only: one policy `PUT` and one secret-less key `PUT` per key
  (with `?copyCounters=true` where the plan says), and one call to `POST /v1/admin/config/file/migrate` when the plan
  moves file keys in, each then bound by the same key `PUT`. It refuses entries that drifted since the plan, isolates
  failures, is safe to re-run, and ends with the unbound-key report the boot guard would see.
- An operator runbook `docs/key-migration.md`: the full `off → shadow → enforce` cutover — what `shadow` shows, when
  to copy counters, the keys with no representable budget (the operator resolves them; no default amount), the
  file-config cleanup (the moved keys dropped from `aidial.config.json` before the `enforce` switch — required on a
  Core before #2464, where a Core that still declares them does not start in `enforce`, and recommended on a Core
  carrying it), verification, and rollback.

Out of scope: bulk-withdraw of budgets (epic #2361 open item); token and request budgets, rolling windows; any
proposal source beyond the role `costLimit`; enumerating file-config keys through Core's API (the file-keys surface is
denied to every caller by design, so the tool reads the operator's file — a flagged follow-up, not a delta); the
panel's key Budget tab rework (create-and-bind with a copy-on-write edit check, orphan cleanup on key delete) and
Core's policy surfaces (search/filter, usages/`usedBy`, orphan search, the budget's policy path in the key metadata
listing) — flagged follow-ups in design.md, not deltas.

## Capabilities

None. The tool changes no observable Core behaviour: it issues requests any admin could issue, and Core writes no
record it would not write without the tool. `.openspec.yaml` sets `skip_specs: true`; `openspec validate` rejects a
zero-delta change without that marker. No existing capability is touched.

## Impact

- Issue epam/ai-dial-core#2438 (part of epic #2361, open item "Key-migration script that proposes and applies key
  budgets through the key API"). Covered: every "What to build" point and every acceptance criterion, with six
  departures from the issue's wording argued in design.md: the proposed policy carries no subject rule — the binding
  is the rule (D5); the amounts come from the composite limit of all the key's roles, not one role (D6); the `minute`
  and `week` windows do not map and are dropped with a warning (D6); the file-key move is the branch's migrate
  endpoint plus a binding write, not one key `PUT` by secret — a one-`PUT` move is refused with 409 while the file
  still declares the key (D9); a file key whose secret already lives under an unrelated key surfaces as a failed
  `apply` entry, not an unproposed plan entry — secrets are never returned to the tool (D9, D2); file keys are named
  in the plan only when `--file-config` is supplied (D3).
- Depends on #2369 (archived change `2026-11-30-api-key-budgets`, merged to `development` by PR #2416 — the base of
  this change carries it, so the dependency is already satisfied): the key `budget` field, the `enforce` boot guard,
  `copyCounters`, the binding validation and the file-migrate endpoint are that change's behaviour. The tool is
  inapplicable without it.
- Supersedes: none.
- Code: new files under `tools/key_budget_migration/` and `docs/key-migration.md` only. No Java module is touched.
