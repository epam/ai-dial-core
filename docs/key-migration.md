# Migrating API keys to budgets

The key-budget migration tool binds every API key of a deployment to a budget. Run it before the
deployment switches `spendingLimits.mode` to `enforce`: in `enforce` Core refuses to start while any
key is bound to no budget, so every key must be bound first — and a deployment that declares file keys must also drop
their moved entries from `aidial.config.json` before the switch on a Core before #2464, or Core will not start
(the cleanup section below explains the Core-version dependency).
Read
[Budget of a key](dynamic-settings/keys.md#budget-of-a-key) and
[API keys](dynamic-settings/policies.md#api-keys) for the binding itself; this page is the runbook
for the tool.

The tool runs two commands against Core's admin API, `plan` and `apply`, and writes two files: the
plan it proposes and the run report of what an `apply` did. It is standard-library Python (3.10 or
later) run from the repository root:

```bash
python -m tools.key_budget_migration plan  --base-url https://core.example --file-config aidial.config.json
python -m tools.key_budget_migration apply --out key-migration-plan.json --file-config aidial.config.json
```

## Prerequisites

- Every pod runs a Core version that carries the spending-limits behaviour this tool depends on
  (#2369). An older Core rejects a key with `budget` or `id`.
- If the file-config cleanup will be deferred past the `enforce` switch, every pod must also carry the
  boot-guard fix from #2464 (commit `738518cc3`). Without it the cleanup is required before the switch;
  with it the cleanup is recommended, not required (the cleanup section below says why).
- An admin credential. The tool reads the token from an environment variable and sends it as an
  `Authorization: Bearer` header by default; `--api-key-env <VAR>` switches to the `api-key` header
  for a deployment that admits an admin API key. Credentials never reach the command line or the
  plan file.
- The deployment's `aidial.config.json`, when it declares file keys: `GET /v1/admin/config/file/keys`
  is denied to every caller, so the file the deployment mounts is the only source for them. A
  deployment with no file keys needs no `--file-config`.

`--base-url` (or the `DIAL_MIGRATION_BASE_URL` environment variable) names Core; `--token-env`
(default `DIAL_ADMIN_TOKEN`) names the environment variable holding the token.

## The sequence

```
off  ->  shadow  ->  enforce
        \________/
        run plan/apply here
```

Run `plan` and `apply` while the mode is `off` or `shadow`. A bound key in a non-enforce mode is
harmless: its budget sits dormant and its calls work. Watch the `shadow` rebuild warning until it
lists no unbound key — on a deployment with file keys, on a Core before #2464 that point comes only
after the cleanup drops their moved entries (there the warning lists a still-declared migrated file
key too, as the boot guard counts it unbound); on a Core carrying #2464 the same skip applies in
shadow, so a still-declared migrated file key is no longer listed and only the duplicate-secret WARN
persists — then switch to `enforce`.

Run `plan`/`apply` **before** the roles-pinned budgets accrue spend, or know this: while `shadow`
runs with role budgets pinned, an unbound key's spend is paid by a roles-pinned budget instance and
charged to that instance's `key:<name>` row, besides the role cost records. The counter copy reads
only the role cost records, so spend accrued that way on the paying instance's rows is not the figure
the copy takes. Run the migration before such spend accrues to avoid the gap.

## `plan`

`plan` reads the deployment and writes a proposal per key. It lists the blob keys
(`GET /v1/metadata/keys/platform/`, recursively, following `nextToken`) and reads each
(`GET /v1/keys/platform/<name>`); for a file key it reads the `keys` map of the `--file-config` file.
Roles come from `GET /v1/roles/platform/<name>`, then the file config, then
`GET /v1/admin/config/file/roles/<name>`.

For each key it records what it observed and, for a proposal, the target: a policy path
`<costObject>/key-<name>`, the cost object (the key's `project`), the amounts, the priority and
`copyCounters`. Every entry has a status: `bind`, `move`, `already-bound` or `unproposed`.

The amounts come from the composite cost limit of all the key's roles, the same figure Core's rate
limiter enforces today: the largest amount per window across the roles, falling back to the `default`
role when none of them sets one. Only `day` and `month` map — a budget has no `minute` or `week`
window — so a `minute` or `week` limit is dropped with a warning that names the key and the window.
A window at `Long.MAX_VALUE` is unlimited and is not mapped. The policy sets `cost.day` and
`cost.month` from the composite and pins no subject: the key's `budget` binding is what derives the
`key EQUAL` rule, and Core refuses a policy that pins a subject.

`copyCounters` is `true` only for the sole key of its project. The counter copy raises the bound
budget's rows to the key's role cost records, and those records are kept per project, not per key, so
a project with several keys would give each key the whole project's spend. Copy for one key per
project; the plan does this for you and warns on a shared project. You can flip the flag in review.

`plan` prints a summary — the counts and every `unproposed` key with its reason — and writes the plan
JSON to `--out` (default `key-migration-plan.json`).

### Keys with no ceiling

A key whose composite `day` and `month` are both unlimited or missing has no representable budget — a
policy must set at least one window, greater than 0 — and is listed `unproposed` with that reason: no
cost-limit role, or a zero or unlimited one, means the roles set no ceiling the tool could state.
There is no default amount. Such a key is yours to resolve before `apply`: assign a cost limit to a
role it holds, delete the key, or exclude it. The `enforce` boot guard requires every key bound, so
these keys must be resolved for the deployment to reach `enforce` at all. That decision is the
cutover decision.

### What you may edit in the plan

A plan is committed for review, then applied. You may hand-edit an entry's **target** fields: the
amounts (`day`, `month`), `costObject`, `priority`, `copyCounters`, and a target **for an
`already-bound` key** if you want to rebind it. You may not edit the **observations** — the recorded
key, its binding and the policy at the proposed path. `apply` re-reads the live state and refuses any
entry whose observation no longer matches, with "re-run plan". A hand-edited `policyPath` is
re-checked too: the tool never writes a policy at a path it did not observe empty.

`apply` validates the plan before writing anything and refuses the whole run on a malformed plan: an
unknown field, a bad policy path, or an amount that is not greater than 0.

## File keys

A file key reaches the key API only through Core's file-migration endpoint, and the tool moves it for
you inside `apply`. A file key is a first-class `move` entry, whether or not it declares an `id`.

- A key with a declared `id` keeps it: the plan shows `name` as that id's path element.
- An id-less key is named by the endpoint from the secret's hash — sha256 in hex truncated to 12
  characters, prefixed with the lowercased project when the project is a valid name, else the bare
  hash. The tool mirrors that formula, records the derived name in the plan and binds the key at
  exactly that name, so no key needs an `id` before `apply`.

A curated `id` in the file is optional hygiene for readable names, per key; mixed mode is fine. The
trade it buys back is that a hash-named key is slightly worse to triage in budget stats.

`apply` calls `POST /v1/admin/config/file/migrate` with `{"types": ["keys"]}` once, when the plan
holds file entries. The endpoint moves every file key server-side, as it is — the secret from the
file's map key, the whole record, and any declared `budget` — and removes the file shadow from its
own validation scratch, so nothing collides. The moved key is then bound by a key `PUT` that carries
no secret: the body is the observed record plus the target `budget`, never a `key`. The file still
declares the key until you drop it — after the moves are done and before the switch to `enforce` (the
cleanup below) — so there is no window in which the secret stops authenticating: until then the API's
key stands for the file key, and the closing report does not list a moved-and-bound file key as unbound.

**A file key with a declared `id` binds on the second pass.** Core rejects a key `PUT` over an `id`
a file entry still holds (`409 Key id 'keys/platform/<name>' is held by a key of the file config`)
until a full config rebuild releases that `id` to the moved blob key. The move `apply` triggers does
not perform that release on the same write — the `id` check runs before the move's in-memory swap,
and the release is a full-rebuild pass — and there is no admin endpoint to trigger a rebuild. So,
when your file declares any key with an `id`:

1. run `apply`. It binds every id-less file key and every key the API already owns; each id-bearing
   file key ends `failed` with Core's `409` in the run report. That report is your list of what
   remains.
2. trigger a full rebuild — a Core restart, or the periodic reload interval passes.
3. run `plan` and `apply` again. The moved keys now read as `bind`, and the second `apply` binds
   them.

Leave the file entries in place until step 3 is done: the file is what held the `id`, and keeping it
is what lets the rebuild hand that `id` to the moved blob key. Drop the entries afterwards — before the switch to
`enforce` on a Core before #2464, where the cleanup is a required step, not a tidy-up; on a Core carrying #2464
the drop is recommended, not required (the cleanup section below says why).

**The hand path.** If the migrate endpoint skips a file key because its secret already lives under an
unrelated blob name (it reports "already in blob"), no key appears at the expected name, and that
entry fails, naming this hand path: bind the key that holds the secret by hand — a key `PUT` to
`keys/platform/<its name>` with the target `budget`. The tool cannot see secrets, so it cannot find
that key itself. A file-key entry fails this way; it never stops the run.

## `apply`

`apply` performs only the transitions the plan describes, in this order:

1. Every entry's **policy** `PUT` first — a key write checks the binding against the stored policy and
   gets 422 without it.
2. The one **migrate** call, when the plan holds file entries (see above). If that call fails —
   Core refuses it, or the network drops — the file entries are marked failed with Core's message
   verbatim, and the run still continues to the closing listing and the report; it never crashes.
3. Each entry's **key** `PUT` — the observed record plus the target `budget`, never a secret — with
   `?copyCounters=true` when the plan says.

Before any write, `apply` checks each entry against live state; an entry whose live state drifted (the
binding, project or roles changed, the policy path was taken, or its content moved) is refused with
"re-run plan", and a file entry whose record in the supplied file drifted is refused the same way. A
refused or failed write marks that entry failed and the run continues: every entry ends `bound`,
`already-bound`, `skipped` or `failed`, the summary lists them all, and the process exits 1 when
anything failed. A retry after a partial failure is safe: the policy `PUT` is an upsert, the key `PUT`
preserves the stored secret, and the counter copy raises, never adds. Re-running `plan` then `apply`
on a migrated deployment writes nothing.

`--dry-run` runs the preconditions and the closing listing and writes nothing.

### The run report

`apply` writes a run report beside the plan: the plan's filename with `-report` before the extension
(`key-migration-plan.json` → `key-migration-plan-report.json`), or `--report-out` to place it
elsewhere. It is the persisted form of the summary — the same outcomes, counts and error strings —
and the artifact to attach to the change ticket. It holds:

- the run context: a UTC ISO-8601 start timestamp, the tool version, the base URL, the plan file's
  path and the sha256 hex digest of its bytes as `apply` read them, the `dryRun` flag and the counts;
- one row per plan entry: `keyId`, `source`, the resolved `name`, and the outcome — `bound` (with the
  `policyPath`, `costObject` and `copyCounters` it landed with), `already-bound`, `skipped` (an
  `unproposed` entry, its reason carried) or `failed` (the reason verbatim: Core's message, the
  "re-run plan" drift reason, or the network error's text);
- the closing unbound-key set (each key with the source of its entry, `api` or `file`) and the exit
  status; `unboundKeysStatus` is `"ok"` when the set was read and `"unavailable"` when it could not
  be (then `unboundKeys` is empty and must not be read as clean).

It is secret-free, like the plan and for the same reason: no secret, token or file-config key
material anywhere in it, so it is attachable wherever the plan is. If the report cannot be written,
`apply` says so on stdout and exits 1; the writes that landed stay landed.

### The closing unbound-key report

At the end of a run, `apply` lists the keys still bound to no budget — the set the `enforce` boot
guard refuses for and the `shadow` rebuild warning logs. That listing is the go/no-go signal for the
mode switch. A blob key is unbound when its read's `budget` field is absent. A file key the file still
declares is reported only when no moved-and-bound entry stands for it (the API's key stands for it
once it has moved). On a deployment with file keys the go is valid only after the cleanup: while the
file still declares a moved-and-bound key, this report stays silent on it, but on a Core before #2464
the boot guard does not (the cleanup section says why; on a Core carrying #2464 the guard's skip fires
too, so the go holds without the drop). The blob side is enumerated live, so a key added to the deployment after `plan`
is seen; the file side is enumerated from the `--file-config` file, so a key added to the file after
`plan` is seen too.

An unavailable listing is **not** an empty one: if the listing or a key read cannot be taken, the
summary says `unbound keys: listing unavailable (...)` and the report sets `unboundKeysStatus` to
`unavailable` with an empty `unboundKeys`. Never read that empty set as "no unbound keys" — the two
are different answers, and only `"ok"` with an empty `unboundKeys` is a clean go.

## Verification

- Re-run `plan`: every entry should be `already-bound`. Re-run `apply`: it should write nothing. (On a
  deployment whose file declares an id-bearing key, this holds only after the second pass of the
  sequence above — a re-plan before the rebuild still shows those file keys to bind.)
- Read the `apply` report's `unboundKeys`: it should be empty before the switch — and, on a deployment
  with file keys, read it after the cleanup: the report does not list a moved-and-bound file key, but a
  Core before #2464's boot guard does while the file still declares it.
- Watch the `shadow` rebuild warning in the pod logs until it lists no unbound key.
- Before trusting a run on a deployment, run the tool's unit suite and the local-Core end-to-end
  check (below). The tool's Python tests are not in CI — it is a one-time operator tool — so this
  runbook is the mitigation, not automation.

```bash
python -m unittest discover -s tools/key_budget_migration -p "test_*.py"
python tools/key_budget_migration/e2e/run_e2e.py   # needs a local compose stack; see its --help
```

## File-config cleanup: drop the moved keys from `aidial.config.json`

On a Core **before #2464** (commit `738518cc3`) the cleanup is **REQUIRED** before the `enforce` switch: the boot
guard counts a still-declared migrated file key as unbound, because the guard runs before the rebuild step that fills
a file key's secret in, so the guard's overlap rule (a file key whose secret a key of the API also holds is not
counted) never matches at check time. Verified live on a pre-fix Core, where the `enforce` restart fails naming the
file keys and the same restart is healthy once the entries are dropped — a Core bug, since fixed by #2464 and tracked
separately; this runbook's sequencing works around it on a pre-fix Core.

On a Core carrying **#2464** the guard's overlap tolerance fires at boot too — `findUnboundKeys` compares a file
key's map key (its raw secret) instead of its not-yet-back-filled `Key.key` — so a Core with the migrated entries
still declared starts in `enforce`; the cleanup is then **RECOMMENDED**, not required. The reasons to still do it
persist until the entries are dropped:

- the duplicate-secret WARN on every rebuild;
- the inert stale entry whose edits silently do nothing;
- resurfacing: delete the blob key and the file key reappears, unbound, blocking enforce;
- the two sources of truth for one key.

Note that the settings `PUT` to `enforce` answers 200 even while the file still declares the keys — it
checks the config Core is already running, not a fresh boot — so a green `PUT` is not proof the
restart will pass; on a Core before #2464, drop the entries first.

While the entries remain — between the moves and the cleanup — calls do not misroute: at load the file
keys go in first and the API keys over them, so the blob key wins.

The cleanup is one edit plus a reload, never per-key: remove the moved entries from the `keys` map and
let the reload land. It comes after the second pass of the file-key sequence and before the `enforce`
switch.

## Orphan policies

The tool writes one policy per key, and Core does not cascade a delete: deleting a key leaves its
policy behind. The cleanup is a second, ordered step, owned by whatever owns key lifecycle (the
admin panel, or the deployment's ops) — never this tool, which has no delete path. Delete the key
first, then its policy, **never the reverse while the key lives**: deleting the policy a live key
binds withdraws that key, and its calls get 403 `no_budget`. With per-key policies the orphan is
exactly one key's — 1:1 and recorded, because the plan file names each key's policy path.

## Rollback

The mode switch is the rollback: move `spendingLimits.mode` back to `shadow` or `off`. No key
unbinding is needed. To downgrade Core, remove `budget` and `id` from the keys first — an older Core
rejects a key that carries them.

## When the next milestone arrives

The tool makes no assumption about a later budget layout, and emits nothing that assumes one: no tier
catalogs, no cost-object-aligned grouping. Each key's binding is stored data
(`budget.policy`), which the next milestone (M3, Virtual Users, where budgets live on the virtual user
and the binding is a pointer `<costObject>/<id>`) reads and re-points. Keep the plan file and the
apply report: they name each key's policy path and record what the run did.

## Links

- [Dynamic Setting for API Keys](dynamic-settings/keys.md) — the key record, the binding and the
  counter copy.
- [Policies](dynamic-settings/policies.md) — budgets, assignments and how a key's budget pays.
