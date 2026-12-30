# Proposal

## Why

An API key never expires today: a key that leaks keeps working until an admin notices and deletes it. Spending
limits M2.5 makes expiry mandatory on every API-managed credential, and this change gives keys that expiry. Core then
owns the key lifecycle, and the products on top of DIAL (the admin panel, the key manager) become clients of the Core
field instead of tracking expiry themselves.

## What Changes

- A key gains `expiresAt`, an ISO-8601 date-time with an offset (`2027-12-01T00:00:00Z`), returned by key reads.
- **BREAKING**: `PUT /v1/keys/platform/<name>` and a `Key` manifest on `/v1/admin/apply` and `/v1/admin/validate`
  are refused with `400` when `expiresAt` is missing or malformed. A new or changed `expiresAt` is also refused when
  it is not in the future, or is more than the maximum lifetime after the write. These checks apply in every
  `spendingLimits.mode`. The file migration (`POST /v1/admin/config/file/migrate`) still moves a key as it is.
- A new static setting `credentialExpiry.globalKeyMaxDays` (default `365`) sets the maximum lifetime of a key.
- A call with an expired key gets `401` with `error.code` `credential_expired`. This also holds when the key comes in
  the `Authorization` header. A key without `expiresAt` keeps authenticating.
- A startup guard, staged by `spendingLimits.mode` like the unbound-keys guard: `shadow` logs the keys without
  `expiresAt` after each rebuild. `enforce` refuses to start, refuses a reloaded config and refuses a settings write
  that turns `enforce` on (`409`) while any key lacks `expiresAt`. `off` does neither.
- A file-config key may carry `expiresAt`, with the same meaning. A malformed value fails the file load.

## Capabilities

### New Capabilities

- `credential-expiry`: the key's `expiresAt`, its checks on the key write paths, the maximum lifetime setting, the
  `401 credential_expired` at call time and the startup guard.

### Modified Capabilities

- `config-store`: the scenario "New key authenticates at once" of "Write visible on return" sends a body without
  `expiresAt`, which is now refused. The scenario gains `expiresAt`.

## Impact

- Issue [epam/ai-dial-core#2545](https://github.com/epam/ai-dial-core/issues/2545), part of the epic
  [epam/ai-dial-core#2543](https://github.com/epam/ai-dial-core/issues/2543) (design §3, requirement 7). This
  change covers all its acceptance criteria for keys: expiry required on every write, a maximum lifetime,
  `401 credential_expired` and the staged startup guard. Legacy keys keep authenticating, and
  `error_codes.md` gains `credential_expired`.
- Out of scope: PATs and their maximum lifetime (epam/ai-dial-core#2551, which adds `patMaxDays` next to
  `globalKeyMaxDays`), and `credential_session_ended`. Giving existing keys an `expiresAt` belongs to the migration
  (epam/ai-dial-core#2553). Key records in Virtual User buckets come with epam/ai-dial-core#2548, and hash-only
  secrets with epam/ai-dial-core#2546. Warning owners before a key expires is not part of this change.
- Clients that write keys must send `expiresAt` once this ships: DIAL Admin, the key manager, and the M2
  key-migration tool (`tools/key_budget_migration`, epam/ai-dial-core#2438), which must run before the upgrade, as
  the epic requires.
- Docs: `docs/dynamic-settings/keys.md`, `docs/error_codes.md`, the static settings table in `README.md`.
