# Tasks

## 1. Tool skeleton: CLI, config, Core client

- [x] 1.1 Tests first, in `tools/key_budget_migration/tests/test_api.py`, against a stub HTTP server
  (`http.server` on a loopback port): the bearer token and the `api-key` header from the environment (D13); the
  pagination of `GET /v1/metadata/keys/platform/?recursive=true&limit=...` — the `token` query parameter carries the
  listing response's `nextToken`; error mapping — a 4xx body is surfaced whole (Core's message is what the summary
  prints), a network failure is a failed entry, not a crash.
- [x] 1.2 `tools/__init__.py` and `tools/key_budget_migration/` (`__init__.py`, `__main__.py`, `api.py`, `cli.py`):
  `python -m tools.key_budget_migration {plan,apply}` with `--base-url` / `DIAL_MIGRATION_BASE_URL`, `--token-env`,
  `--api-key-env`, `--file-config`, `--out`, `--dry-run`; standard library only, Python 3.10+.
- [x] 1.3 `python -m unittest discover -s tools/key_budget_migration -p "test_*.py"` — the whole suite runs against
  stubs, no Core and no network.

## 2. `plan`: discovery and proposal

- [x] 2.1 Tests first, in `tools/key_budget_migration/tests/test_plan.py`: discovery (listing pagination; the file
  config's `keys` map — id, budget, project, roles, secured, allowed ip ranges; the roles ladder blob → file → file
  view; the policies listing for taken paths); the observed record per key — for an API key the key read's fields
  minus the write-only `key` and `id` and the read-only GET envelope (`name`, `status` — E1: Core's `projectItem`
  injects them, and echoing them in the bind PUT body gets 400 "unrecognized field"), for a file key the file record
  minus the secret (D12); a file key whose resolved name a blob entry already holds is listed **once** — the file
  entry, not also an `api` entry for the same key (E3, D11/D12); the proposal (the
  composite limit: max per window over the merged roles, `default`-role fallback, the `Long.MAX_VALUE` sentinel never
  mapped — D6; `day`/`month` into `cost`; a `minute` or `week` limit produces a warning naming the key and the
  window; both `day` and `month` unlimited → `unproposed`; a project that is not one valid cost-object name →
  `unproposed`; a taken policy path → `unproposed` (a taken path is never overwritten — D4); `copyCounters` true only for the sole key of a project — D8); the
  file-key name resolution (D14): a declared `id`'s path element, or the endpoint's derived hash name for an id-less
  key — the sha256 of the secret in hex truncated to 12 characters, prefixed `project.toLowerCase() + "-"` when the
  project is a valid name, else the bare hash — the plan recording the resolved name per key either way; the
  file-key statuses by occupancy of that resolved name (D12): the name free → `move` — an id-less file key is a
  first-class `move` entry, exactly like one with an id (D9); a blob key at the name with the same project and
  roles → `bind` with the cannot-see-secrets warning, or `already-bound` when its binding equals the target; a blob
  key of another project or roles → `unproposed` ("the name is taken by a different key"); statuses
  `bind`, `move`, `already-bound`, `unproposed` — D12.
- [x] 2.2 `plan.py`: writes the plan JSON (`--out`, default `key-migration-plan.json`) and prints the summary counts
  plus every unproposed key with its reason. No secret or token anywhere in the plan; the file records it holds carry
  only their non-secret fields.
- [x] 2.3 `python -m unittest discover -s tools/key_budget_migration -p "test_*.py"`.

## 3. `apply`: preconditions, writes, report

- [x] 3.1 Tests first, in `tools/key_budget_migration/tests/test_apply.py`, against a stub Core that serves the
  plan's records and asserts the writes: the whole-run refusals before any write — a malformed or hand-broken plan
  (amounts ≤ 0, unknown fields, a bad policy path; D12); the per-entry precondition refusals — an API key's binding, project or roles drifted, the
  policy path taken since the plan — including a path a hand edit introduced (D12) — the policy content moved; a file key's record in the supplied file drifted from
  the plan's observation; all answer "re-run plan" and write nothing (D2); the write order (D10) — every entry's
  policy `PUT` first (D4, D5: no `subject`, `kind` `"budget"`, `quantity` `"cost"`), then one
  `POST /v1/admin/config/file/migrate` with `{"types": ["keys"]}` exactly when the plan holds file entries (D9), then
  each key `PUT`; the key `PUT` body is the observed record plus the target `budget`, with no `key`, no `id`, and
  neither of the read-only GET-envelope fields `name`/`status` (E1; the update arm preserves the stored secret,
  D9/D12); the stub Core's migrate places id-less file keys under the
  endpoint's derived hash names, so the verification at the derived name is exercised (D14); a key missing at the
  expected name — declared or derived — after the migrate call, the secret already living under an unrelated blob
  name, is a failed entry naming the hand path, and a key there of
  another project or roles is drift; `?copyCounters=true` only where the plan says (D8); a failing entry does not
  stop the run, the summary lists every entry, exit code 1 on any failure (D10); a second `apply` of the same plan
  performs no writes; the closing report mirrors `findUnboundKeys` (D11) — a blob key's `budget` field, and a file
  key reported only when no moved-and-bound entry stands for it.
- [x] 3.2 `apply.py`, with `--dry-run` (preconditions and the closing report, no writes).
- [x] 3.3 Tests first, in `tools/key_budget_migration/tests/test_apply.py`, for the run report (D15): written beside
  the plan at the derived default (`key-migration-plan.json` → `key-migration-plan-report.json`) and at `--report-out`
  when given; secret-free — no secret, token or file-config key material anywhere in it (D13); the run context — a UTC
  ISO-8601 start timestamp, the tool version, the base URL, the plan file's path and the sha256 hex digest of its
  bytes as read, the `dryRun` flag, the counts; one row per plan entry — `keyId`, `source`, the resolved `name`, the
  outcome `bound`/`already-bound`/`skipped` (an `unproposed` entry, its reason carried)/`failed` — a `bound` row with
  the `policyPath`, `costObject` and `copyCounters` it landed with, a `failed` row with the reason verbatim, the same
  string the summary prints (Core's message where Core refused, the tool's drift reason on a "re-run plan" refusal,
  the network error's text); the closing unbound-key set as the report's last section (D11); the exit status; a
  `--dry-run` run writes it marked `dryRun`; a report the run cannot write is said so on stdout and exits 1. Then the
  code: the version constant in `__init__.py`, the report writing in `apply.py`.
- [x] 3.4 `python -m unittest discover -s tools/key_budget_migration -p "test_*.py"`.

## 4. Runbook

- [x] 4.1 `docs/key-migration.md`: prerequisites (every pod on a version with #2369, an admin credential, the
  deployment's `aidial.config.json` when it declares file keys); the `plan` → review → `apply` walkthrough, including
  what may be hand-edited (amounts,
  `costObject`, `priority`, `copyCounters`, a target for an `already-bound` key) and what may not (the observations);
  id-less file keys — first-class `move` entries: the endpoint names them from the secret's hash, the tool predicts
  the name and binds them at it (D9, D14); a curated `id` in the file is optional hygiene for readable names, mixed
  mode is fine, and the trade it buys back is that hash-named keys are slightly worse to triage in budget stats;
  the no-ceiling keys — a key with no cost-limit role, or a zero or unlimited one, is `unproposed` with the reason
  and is the operator's to resolve before `apply` (assign a limit, delete, or exclude); there is no default amount,
  and the `enforce` boot guard requires every key bound, so they must be resolved for the deployment to reach
  `enforce` at all (D6); what `apply` does to file keys (the migrate call moves them while the
  file still declares them — no window in which a key stops authenticating); the **two-pass** sequence for an
  id-bearing file key (D9's correction) — the first `apply` fails that entry with Core's 409, a rebuild releases the
  `id`, and a re-`plan`/re-`apply` binds it; the hand path for a file key whose
  secret already lives under an unrelated key; the apply report (D15) — `apply` writes a run report beside the plan
  (default `<plan filename>-report.json`, `--report-out` to place it elsewhere): the persisted run summary — run
  context (timestamp, tool version, base URL, the plan's path and digest), an outcome row per key with every
  failure's message verbatim, the closing unbound-key set, the exit status — secret-free like the plan, and the
  artifact the operator keeps for the change ticket; the
  file-config cleanup — drop the moved keys from `aidial.config.json` in one edit and reload, never
  per-key, **before** the `enforce` switch on a Core before #2464: a pre-#2464 Core that still declares the migrated
  file keys does not start in `enforce` — the boot guard counts them unbound, its overlap skip never firing at
  rebuild (a Core bug tracked separately by the owner; fixed upstream by #2464, commit 738518cc3, after which the
  guard's skip fires at boot and the cleanup is recommended, not required; Migration Plan) — and until the drop the
  `shadow` warning lists them too on such a Core, with a duplicate-secret WARN on every rebuild and a stale second
  source of truth per leftover entry (Migration Plan);
  verification (re-run `plan` until every entry is
  `already-bound`, the `apply` closing report, the `shadow` rebuild warning, and, before trusting a run on a
  deployment, the unit suite and the local-Core end-to-end check of task 6 — the tool's tests are not in CI, and
  the runbook is the mitigation, not automation); the full `off → shadow → enforce`
  sequence with when to copy counters, including the `shadow` nuance — while `shadow` runs with role budgets pinned,
  an unbound key's spend is paid by a roles-pinned budget instance and charged to that instance's `key:<name>` row
  besides the role cost records, and the copy reads only the role records, so run `plan`/`apply` before such spend
  accrues or know that the copied spend is the role-record spend (D8); the orphan-policy residue — deleting a key
  leaves its policy behind (Core does not cascade, and has no orphan search): the cleanup is a second, ordered step
  owned by whatever owns key lifecycle (the panel, the deployment's ops — never this tool, which has no delete path):
  delete the key first, then its policy, never the reverse while the key lives (deleting a bound key's policy
  withdraws the key, 403 `no_budget`); with per-key policies the orphan is exactly one key's — 1:1 and recorded, the
  plan file naming each key's policy path — and the flagged follow-ups that would make it durable; what the records
  look like when the next milestone arrives (M3, Virtual Users — budgets live on
  the virtual user, the binding is a pointer `<costObject>/<id>`, a virtual user's credentials share its slice): the
  tool emitted no M3 pre-conditions — no tier catalogs, no grouping that assumes a layout M3 wants — and each key's
  `budget.policy` is stored data the re-migration reads and re-points — keep the plan file and the apply report;
  rollback (mode back to `shadow`/`off`; `budget` and `id` off the keys before a
  downgrade). Link `docs/dynamic-settings/keys.md` and `docs/dynamic-settings/policies.md`.
- [x] 4.2 Check every endpoint, field and status code the runbook names against `KeyBudgetBindingApiTest`,
  `KeyIdApiTest`, `ConfigFileMigrateApiTest` and `docs/dynamic-settings/keys.md` — all in this change's base, which
  carries the merged #2369.

## 5. Checks and validation

- [x] 5.1 `python -m unittest discover -s tools/key_budget_migration -p "test_*.py"` — all green; also run under the
  oldest supported interpreter (deferred: needs a Python 3.10 interpreter).
- [x] 5.2 `npx -y @fission-ai/openspec@1.14.3 validate key-migration-tool --strict`.
- [ ] 5.3 No Java source is touched: `git diff --stat` names only `tools/`, `docs/key-migration.md` and the change
  folder (verified); `./gradlew checkstyleMain checkstyleTest` and the touched suites of #2369
  (`:server:test --tests "*KeyBudgetBindingApiTest" --tests "*KeyIdApiTest" --tests "*ConfigFileMigrateApiTest" --tests "*PolicyApiTest"`)
  run unchanged to prove the tool's contract holds — the suites are on `development` in this change's base
  (deferred: needs the GitHub Packages credentials and network the Gradle build requires).

## 6. End-to-end against a local Core: the acceptance gate

The stub suites prove the tool does what we believe Core wants; only a real Core proves the boot guard passes and
migrated keys keep authenticating. This group is the change's acceptance criterion, and it is an e2e run on a local
instance: a local DIAL Core stack carrying #2369 — an image built from this change's base (6.2) — run by the
developer. Nothing about the environment is committed: the stack's location, its Core base URL and the admin
credential are run-time inputs to the harness, so the committed code and this task text carry no host, port, path
or credential. The prerequisites are generic: a compose-driven local stack running the spending-limits mode in
`shadow` or `off`, whose dynamic config and settings the harness can be pointed at.

- [x] 6.1 The harness under `tools/key_budget_migration/e2e/` — `run_e2e.py`, standard library only, which generates
  its compose override and the fixture config (6.3) at run time. Everything environment-specific is a run-time
  input: the local stack's compose directory; the stack's dynamic config file (the one its `core` service mounts);
  the admin credential, taken from the environment exactly as the tool takes it (D13) — how the developer mints an
  admin token for their stack is that stack's business, not the harness's; the smoke-probe deployment (6.4); and
  the compose command (default `docker compose`, overridable for setups that reach compose through a wrapper). The
  harness reads the stack's compose file and its environment — by shelling out to the configured compose command with
  `config --format json` (which also resolves interpolation and merge) and parsing the output with `json` — and never
  writes into the stack's directory. The
  generated override pins the `core` service to the built image and replaces that service's own config mount with
  the fixture — the mount target is read from the stack's compose; the settings mount is left as the stack has it.
  The e2e stack runs under its own compose project (`-p key-migration-e2e`, so a stack the developer already runs,
  and its named volumes, are untouched), starting the `core` service and the services it needs — the stack's Redis,
  its identity provider, the adapters its models route through. The Core base URL for the run is derived from the
  host port the stack's compose binds for `core`. The script refuses to start while any host port the stack's
  compose binds is already listening — a stack already running must be down first. Compose resolves relative paths
  against the project directory, so the override's own mounts are absolute, filled in by the script. Exit path is
  teardown: `docker compose -p key-migration-e2e down -v`.
- [ ] 6.2 The Core image, built from this change's base: `docker build --secret id=GPR_USERNAME,env=GPR_USERNAME
  --secret id=GPR_PASSWORD,env=GPR_PASSWORD -t ai-dial-core:key-migration-e2e .` from the repo root of this branch.
  The Dockerfile's Gradle build needs the GitHub Packages credentials of CLAUDE.md; the developer supplies them as
  those two environment variables, from wherever they keep them. The branch holds no code diff against its base,
  so the image is the base's Core (deferred: needs the developer's GPR credentials and a Docker build).
- [x] 6.3 The fixture and the key populations. The fixture config is generated from the stack's own dynamic config:
  its `keys` map replaced, one role added — `e2e-limited`, a `costLimit` with `day` 10 and `month` 200 — and
  everything else exactly as the stack runs it (the models and adapters it serves, the `default` role); the stack's
  settings are untouched, so the e2e Core starts in `shadow` or `off`. File keys, in the fixture's `keys` map:
  `e2e-file-id-key` — project `E2E-Project`, role `e2e-limited`, declaring
  `"id": "keys/platform/e2e-named-file-key"`; and `e2e-file-hash-key` — the same project and role, no `id`: the
  derived-hash case. Blob keys, created by the script through the admin API before `plan`, with the writes
  `KeyBudgetBindingApiTest` performs (`PUT /v1/keys/platform/<name>`): `e2e-blob-key` (project `E2E-Project`,
  unbound), `e2e-blob-solo-key` (the sole key of `E2E-Solo-Project`, so the plan sets `copyCounters`), and
  `e2e-blob-bound-key`, hand-bound first — its policy `PUT`, then the key `PUT` carrying `budget` — the partially
  hand-migrated deployment. The tool's `--file-config` is this same fixture file; the fixture's secrets are its own
  synthetic values.
- [x] 6.4 The run and its assertions, in this order — each a hard failure that names its step. The id-bearing file
  key drives a **two-pass** apply (D9's correction, E2): Core refuses its bind 409 while the file entry still holds
  its `id`, the release needs a full rebuild the tool cannot trigger, so the first `apply` binds everything else and
  fails that one entry, a rebuild releases the `id`, and the second `apply` binds it:
  1. the guard is real: `PUT /v1/settings/platform/global` with `{"spendingLimits": {"mode": "enforce"}}` answers
     409 naming the unbound keys (`ConfigResourceController.handleSettingsPut` → `findEnforceBlocker`);
  2. `plan` with the e2e Core's base URL (6.1) and the fixture file config: `e2e-file-hash-key` is a `move` at the
     derived hash name `e2e-project-<first 12 hex of sha256 of the secret>` — the script derives the same name and
     the two must match (D14); `e2e-file-id-key` a `move` at `keys/platform/e2e-named-file-key`; the two unbound
     blob keys `bind` (`e2e-blob-solo-key` with `copyCounters` true); `e2e-blob-bound-key` `already-bound` — the
     occupancy ladder and the derived-hash name path against real Core, the populations combined;
  3. the **first** `apply` exits 1: the id-less file key and the two blob keys are `bound`, and the id-bearing file
     key is `failed` with Core's verbatim 409 (`Key id '...' is held by a key of the file config`); the closing
     report names it unbound (D11) — the two-pass reality, asserted as the report that drives the second pass;
  4. a restart of the e2e project's `core` service — the full rebuild that releases the `id`
     (`MergedConfigStore.releaseFileKeyIdsHeldByBlobKeys`; no admin rebuild endpoint exists, so a restart is the
     deterministic trigger) — comes up healthy (`/health` 200);
  5. re-run `plan` then `apply`: `apply` exits 0; the id-bearing file key is now `bind` and lands; the closing report
     names no unbound key (D11); every key read back at its predicted name (`GET /v1/keys/platform/<name>`) carries
     the target `budget`, the hash-named key included;
  6. re-run `plan`: every entry `already-bound`; re-run `apply`: no writes (D10). The fixture's file entries stay
     in place through the binds, deliberately — they hold the `id` the rebuild releases — and are dropped before
     the switch: the harness removes them from the fixture in one edit and reloads, because a Core before #2464
     (the e2e image is built from this change's base, 6.2) that still declares the migrated file keys does not
     start in `enforce`; the cleanup is required on that Core, not recommended (on a Core carrying #2464 the
     guard's skip fires at boot and the drop is recommended; Risks) — the boot guard counts them unbound as
     verified live (Risks);
  7. the acceptance criterion: with the file entries dropped, the same settings `PUT` now answers 200 and a restart
     in `enforce` comes up healthy — the restart is the proof, not the `PUT`, which checks the stored config and
     passes even while the file still declares the keys (Risks); and a chat completion, on the
     smoke-probe deployment (6.1) — a deployment the stack already serves and whose upstream is known to answer —
     with `Api-Key:` set to the secret of the hash-named file key, then of `e2e-blob-key`, clears Core: no 401
     (authentication), no 403 `no_budget` (the binding), no 404 (routing), and a 200 with a completion when the
     probe's upstream answers; the script reports the raw status when it does not.
- [ ] 6.5 Execute the gate: `python tools/key_budget_migration/e2e/run_e2e.py` with the run-time inputs of 6.1 —
  green, exit 0 (deferred: needs a running local compose Core stack, the built image, and a known-answer probe
  deployment — the developer's run-time inputs; 6.1-6.4 implement the harness and its assertions, and the oldest
  interpreter check stays the only other deferral, in 5.1).
