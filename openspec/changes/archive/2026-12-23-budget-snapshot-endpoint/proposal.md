# Proposal

## Why

DIAL analytics (ADAS) must show limit, used, remaining and expiry for every budget, and the limit that held when a call
was made. Core's log names the budget that paid but not its amounts, and no endpoint lists every budget: a user sees
only their own on `GET /v1/user/budgets`, and an admin would have to read each policy, assignment, package and key.

## What Changes

- **`GET /v1/admin/spending-limits`**: one JSON snapshot of the budgets and caps in the config this instance holds in
  memory, with the packages, spending-limit settings, reset schedule, record counts and `formatVersion`.
- **`updatedAt`** on each budget, cap and package: the last edit of the stored records behind it. Core reads this time
  from storage today and drops it.
- **`configBuiltAt`**: when the instance started its last successful full config rebuild, so a reader can refuse the
  answer of an instance whose rebuilds keep failing.
- **`windows`**: start and end of each day and month window, 12 months back to the end of next month. Core knows the
  time zone; ADAS SQL has none.
- **`access.budgetReader.rules`**, a new static setting: who besides admins may read the snapshot. Unset, only admins.
- The snapshot never holds a key's secret. A file key without an `id` is counted, not listed.

## Capabilities

### New Capabilities

- `budget-snapshot`: what `GET /v1/admin/spending-limits` returns and who may read it.

### Modified Capabilities

- `config-store`: "Admin role for config" leaves this one route under `/v1/admin/*` to `budget-snapshot`.

## Impact

- Motivated by phase 1 (points 1 to 4) of the ADAS plan for `pull` pipelines, a local document; no Core issue yet. This
  change covers all of phase 1. Phases 2 to 5 are changes in ADAS and the Enrichment Runner, and depend on this one.
- Two field names differ from the plan's example: `formatVersion` and `configBuiltAt`, not `format_version` and
  `config_built_at` (design D7).
- Code: `config` (`CostObjectIndex`) and `server` (`MergedConfigStore`, `ConfigState`, the config write paths,
  `AccessService`, a new controller). Docs: `README.md`, `docs/dynamic-settings/policies.md`, `docs/open_api_core.yaml`.
- Out of scope: spend and counters, past versions of a budget, budgets of a config that failed to load, pagination,
  filters, `ETag`, and any change to the analytics log or to `GET /v1/user/budgets`.
