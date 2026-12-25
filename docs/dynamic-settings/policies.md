# Budget policy display names

A budget policy can have an optional string `displayName`. Use it for a readable label such as
"Engineering Pro"; the policy path remains its identifier. The field uses camelCase, as the other policy fields do.

Set the name through the policy API or an admin Policy manifest. Policies are API-managed records; they are
not loaded from the dynamic configuration JSON files. For example, an admin can PUT this body to
`/v1/policies/platform/engineering-pro`:

```json
{
  "displayName": "Engineering Pro",
  "priority": 10,
  "kind": "budget",
  "quantity": "cost",
  "object": "*",
  "per": ["subject"],
  "cost": { "day": 10, "month": 200 }
}
```

The policy still needs an assignment matching the user, unless it pins both `subject` and `costObject` and
applies by itself. An assignment accepts an optional `displayName` too, and its name wins over the policy's, so that
two people granted the same policy can have differently named budgets. GET of a stored policy retains its configured name. An omitted or null name is omitted from policy reads;
an empty or whitespace-only string is accepted and retained.

## User budget responses

`GET /v1/user/limits` and `GET /v1/user/usage` include a `displayName` in each entry of `budgets[]`. `budgets[]` there is
deprecated: read `GET /v1/user/budgets` (see below), which lists the same budgets with more fields. Both routes still
return it unchanged, and it will be removed in a later release.
The value is the assignment's non-blank name, else the policy's non-blank name, each unchanged, else the **budget
value** `<costObject>/<id>`, the one `X-DIAL-BUDGET` takes. A name that is absent, null, empty or whitespace-only
counts as not set. Assigned and self-applying policies follow the same rule. Before this rule the last fallback was
the policy path; a client that matched on it must use `policy` instead.

An illustrative budget entry:

```json
{
  "costObject": "project-a",
  "policy": "engineering-pro",
  "displayName": "Engineering Pro",
  "priority": 10,
  "packages": ["*"],
  "day": { "total": 10, "used": 4.25, "resetsAt": "2026-11-14T00:00:00Z" },
  "month": { "total": 200, "used": 4.25, "resetsAt": "2026-12-01T00:00:00Z" }
}
```

`packages` is the policy's `object` as a sorted list: `@<package>` for a package, a deployment name, or `*`. It
never lists the deployments inside a package. An older instance rejects an assignment with `displayName`, so write one
only after every instance runs this version.

Budget visibility is unchanged: the user's claims must match, the assignment must not have expired, and
`spendingLimits.mode` must be `shadow` or `enforce`. API-key callers receive no budget entries.

The label is not unique and must not be used as a budget identifier. Multiple assignments of the same policy
share its name. Updating only the display name at the same policy path changes subsequent responses without
resetting spend or changing limits, priority order or enforcement. No locale selection is performed.

## Discovering the budgets a caller can indicate

`GET /v1/user/budgets` lists the budgets the caller can name in `X-DIAL-BUDGET` before a session starts, in every
cost object, one entry each. It is read-only, takes no parameter, is not paginated and is not part of any call's
budget check. It works in every `spendingLimits.mode`; with `off` the list is empty.

```json
{
  "autoBudgetSelection": true,
  "budgetMandatory": false,
  "defaultBudget": "projA/eng-alice",
  "costObject": "projA",
  "budgets": [
    {
      "budget": "projA/eng-alice",
      "displayName": "Engineering Pro",
      "costObject": "projA",
      "policy": "engineering",
      "priority": 10,
      "packages": ["@engineering", "gpt-6-luna"],
      "default": true,
      "per": ["subject"],
      "windows": {
        "day": { "total": 10, "used": 4.25, "resetsAt": "2026-11-14T00:00:00Z" },
        "month": { "total": 200, "used": 4.25, "resetsAt": "2026-12-01T00:00:00Z" }
      },
      "caps": [
        { "cap": "projA/opus-cap", "displayName": "projA/opus-cap", "attached": true, "packages": ["opus"], "per": ["subject"],
          "windows": { "day": { "total": 5, "used": 0, "resetsAt": "2026-11-14T00:00:00Z" },
                       "month": { "total": 50, "used": 0, "resetsAt": "2026-12-01T00:00:00Z" } } }
      ]
    }
  ]
}
```

- `budget` is the exact `X-DIAL-BUDGET` value. `displayName` follows the rule above.
- `policy` is the path of the budget's policy and `priority` is that policy's priority. `budget` identifies the budget
  instance and the spend counter belongs to it, so when an assignment is pointed at another policy, `budget` and the spend
  stay and `policy` changes.
- The top-level `costObject` is the cost object the caller's model calls are charged to, as in `GET /v1/user/limits`: the
  token's project claim, else `spendingLimits.defaultCostObject`. It is absent when `spendingLimits.mode` is `off` and
  when the root caller is an API key. Only the entries with this `costObject` can pay the caller's calls.
- `packages` is the policy's `object` as written, sorted: `@<package>` for a package, a deployment name, or `*`. The
  models inside a package are never listed.
- `default` is `true` on the caller's own default budget (see below); `defaultBudget` repeats its id, or is `null`.
  An API key, and an application calling with a per-request key, have no default.
- `windows` is the spend of the slice the caller draws on, as in `GET /v1/user/limits`. A budget whose `per` has
  `object` has `slices` instead, one `{slice, windows}` for each object.
- `caps` holds the standalone caps that reach the caller in the entry's cost object and the caps attached to the
  budget; `attached` tells them apart. A cap is listed whatever the model.
- `autoBudgetSelection` and `budgetMandatory` are the `spendingLimits` settings.
- An API key sees its bound budget, `<costObject>/key:<name>`, and a key without a binding sees none. An application
  calling with a per-request key sees the budgets of the caller that started the chain.
- A budget whose assignment has expired, or whose policy can no longer be resolved, is not listed. If a counter cannot
  be read the answer is 500, not a partial list.

## Default budget

A user can pick one budget they hold as their **default budget**. It pays the user's calls that indicate no budget,
when it is on the call's cost object (see [Which budget pays a call](#which-budget-pays-a-call)). Only the user picks it: an admin cannot set it, and neither an
API key nor an application calling with a per-request key can read or set it (403).

- `GET /v1/user/budgets/default` answers `{"budget": "<costObject>/<id>"}`, or `{"budget": null}` when no default is
  set or the user no longer holds that budget (its assignment was withdrawn or has expired, or its subject no longer
  matches them).
- `PUT /v1/user/budgets/default` with `{"budget": "projA/engineering-alice"}` sets it, and answers with the same body.
  The budget must be one the user holds now, one of those `GET /v1/user/limits` lists for them, in any cost object.
  Otherwise the answer is 400, with the same message whether or not the budget exists.
- `PUT /v1/user/budgets/default` with `{"budget": null}` clears it.

The id is the path of the assignment that grants the budget, `<costObject>/<id>`, or the policy path of a
self-applying policy. The default works in every `spendingLimits.mode`. Core keeps it as a private record in the
user's bucket, which the files and resource APIs cannot reach. A default whose budget is withdrawn stays stored and
reads as unset. It counts again if the same assignment is granted back.

## Which budget pays a call

The budget that pays a JWT caller's call to a model is **declared**, not chosen by Core:

1. **The indication.** `X-DIAL-BUDGET: <costObject>/<id>` names the budget instance that pays: an assignment, or a
   self-applying policy. It is the only payer: when the caller does not hold it (no such budget, another subject's,
   expired) the call gets 403 `no_budget`, the same message in each case; when it does not cover the call, 403
   `budget_not_applicable`, naming the deployment the caller asked for; when it is used up, 429 `budget_exhausted`.
   Core never lets another budget pay instead.
2. **The default budget**, when the call indicates none and the default is on the call's cost object. When it does not
   cover the call, 403 `default_budget_not_applicable`, even when another budget would cover it; used up, 429. A default
   on another cost object is skipped.
3. **The walk**, when `spendingLimits.autoBudgetSelection` is `true` (the default): the first budget of the cost
   object, by priority, that covers the call and has room, as before. With `false` the call gets 403 `no_budget` asking
   to indicate a budget.

With `spendingLimits.budgetMandatory: true` (default `false`) a call that indicates no budget gets 400
`budget_indication_required`.

**The cost object of a call** is the token's claim at `identityProviders.*.costObjectPath`, else
`spendingLimits.defaultCostObject`: a token without the claim is charged to the default. An indicated budget on
another cost object gets 400 `cost_object_mismatch`, whose message names the call's cost object and where it came
from. Where the identity provider sets no `costObjectPath`, the request can name the cost object instead: the
indicated budget's own, or `X-DIAL-COST-OBJECT: <name>` when nothing is indicated. Where `costObjectPath` is set,
`X-DIAL-COST-OBJECT` is ignored.

**A cost object named by a header attests nothing.** A budget whose subject reaches everybody (`"function": "TRUE"`,
"everyone on this cost object") pays only when the cost object came from the claim or the default. Through a header,
a budget pays only through a subject rule that names the caller, such as `sub` or another claim.

**Calls an application makes** with its per-request key use the indication and the header cost object of the user's
request: their own `X-DIAL-BUDGET` and `X-DIAL-COST-OBJECT` are ignored. The indication is looked up again on each
call, so a budget withdrawn mid-session refuses the next call with 403. API keys are paid by the one budget they are
bound to; see [API keys](#api-keys).

The 400s (`invalid_budget_indication` for an `X-DIAL-BUDGET` that is not `<costObject>/<id>`, `invalid_cost_object`
for an `X-DIAL-COST-OBJECT` that is not one name, `cost_object_mismatch`, `budget_indication_required`) are checked on
the user's request to any deployment, in every `spendingLimits.mode`, `off` included. In `shadow` mode the 403s and
429s are logged and counted but do not refuse the call.

## Rollout

Existing policies require no migration and use the policy path as their label. Deploy supporting Core versions
on all instances before configuring names: older versions reject unknown policy fields. Before rolling back,
remove `displayName` from stored policy records while the supporting version is still running.

## API keys

An API key is bound to exactly one budget by the key's `budget` field (see
[Budget of a key](keys.md#budget-of-a-key)). Core derives its assignment, `<costObject>/key:<name>`, whose subject is
`{"source": "key", "function": "EQUAL", "targets": ["keys/platform/<name>"]}`. That budget pays every call of the key,
and of the applications the key calls, as a standing indication: it is the only payer.

* **The `key` subject source** matches an API key caller by its id. It never matches a user signed in with a JWT,
  whatever their token's claims. Only a key's binding creates a `key` rule: a policy or assignment with one is
  refused with 422, and so is an assignment id starting with `key:`.
* **For a key caller**, only `key` and `roles` rules match, `roles` against the key's `role` and `roles`. Rules on
  any other source, `TRUE` included, never reach a key. A role rule reaches keys that are not bound yet, in
  `shadow`: they are walked over their `project`, so the spend they would have is visible before `enforce`.
* **Counters.** A key's per-user folder is `key:<name>`; a user whose id starts with `key:` is stored under
  another name and never shares it.
* **Off, shadow, enforce.** In `off` no key call is checked. In `shadow` bound keys are charged to their budget and
  unbound keys are walked; nothing is refused. In `enforce` every key must be bound, the bound budget refuses with 403
  `budget_not_applicable`, 403 `no_budget` (withdrawn) or 429 `budget_exhausted`, and the role `costLimit` is not read.

**Rollout.** Before upgrading a deployment in `shadow` or `enforce`, check which keys hold the roles that budgets'
`roles` rules name: in `shadow` they are walked from then on. Upgrade every instance before writing a binding: an
older Core rejects a key with `budget` or `id`. Then add an `id` to each file key, bind each key (with
`copyCounters=true` to keep this period's spend), and switch to `enforce` once the `shadow` rebuild warning lists no
unbound key. To roll back, switch to `off`, remove `budget` and `id` from the keys, then downgrade.

## Reading every budget

`GET /v1/admin/spending-limits` answers with every budget, cap and package in effect, as the instance that takes the
call holds them in memory. It is for a job that joins budgets with the analytics log. It is read by admins and by the
callers that `access.budgetReader.rules` matches (see the [README](../../README.md)); anyone else gets 403.

```json
{
  "formatVersion": 1,
  "configBuiltAt": "2026-12-23T10:15:00.123Z",
  "spendingLimits": { "mode": "enforce", "defaultCostObject": "ORG" },
  "resetSchedule": { "timezone": "UTC", "weekStartDay": "Mon", "resetTime": "00:00" },
  "counts": { "budgets": 1, "caps": 0, "packages": 1, "fileKeysWithoutId": 0, "skippedRecords": 0 },
  "budgets": [
    {
      "id": "projA/eng-alice",
      "kind": "budget",
      "origin": "assignment",
      "costObject": "projA",
      "policy": "project",
      "keyId": null,
      "displayName": "projA/eng-alice",
      "priority": 10,
      "quantity": "cost",
      "objects": ["@engineering"],
      "per": ["subject"],
      "limits": { "day": 10, "month": 200 },
      "subject": [ { "source": "sub", "function": "EQUAL", "targets": ["alice"] } ],
      "attachedTo": null,
      "expiresAt": null,
      "updatedAt": "2026-12-20T08:00:00.456Z"
    }
  ],
  "packages": [
    { "name": "engineering", "deployments": ["strong", "weak"], "updatedAt": "2026-12-01T09:00:00.789Z" }
  ],
  "windows": [
    { "period": "day", "name": "2025-12-01", "start": "2025-12-01T00:00:00Z", "end": "2025-12-02T00:00:00Z" }
  ]
}
```

* **Every field is present**, `null` when it has no value. `budgets` are sorted by `id`, `packages` by `name`.
* **`id`** is the assignment path, as in the analytics log, or the policy path for a policy that applies by itself.
  `origin` tells which: `assignment`, `policy`, or `key` for the budget of an API key, whose id is in `keyId`.
* **`costObject`** is `null` only for a cap that counts every cost object.
* **What is listed.** The mode does not matter: with `off` the budgets are listed too. Expired budgets are listed with their
  `expiresAt`; withdrawn ones are not. `objects` names a package without expanding it.
* **`updatedAt`** of a budget is the last edit of its policy and its assignment or key. An edit of a package moves only the
  package's. It is `null` for a key of a config file. A system import restores the times in the archive, so it can go back.
* **`configBuiltAt`** is when the instance started its last successful full rebuild. An edit shows at once and does not move
  it; if it stops moving, rebuilds fail and the budgets may be stale.
* **`windows`** are the day and month windows from 12 months before the current month to the end of the next one, each ending
  where the next starts, by the reset schedule of today: a window before a change of the schedule is not as it was.
* **`counts.fileKeysWithoutId`** are config file keys that no budget can be bound to; **`counts.skippedRecords`** are policies,
  assignments, packages and keys left out as invalid. A key's secret is never in the answer.

# Packages in a policy's object

A policy's `object` says what its budgets cover: `"*"` for every deployment, or a list of deployment names. It can
also name a [package](packages.md) with `@`: a single package as a string, or packages mixed with deployment names in
a list.

```json
{ "priority": 50, "kind": "budget", "quantity": "cost", "costObject": "IMF",
  "object": "@engineering", "per": ["subject"], "cost": { "month": 1000 } }
```

```json
"object": ["@engineering", "gpt-6-luna"]
```

Reads of the policy return `object` as written: a single package stays a string, a list is sorted. So do the
`budgets[].object` entries of `GET /v1/user/limits` and `GET /v1/user/usage`: they never list the deployments inside a
package. The policy field `packages` is reserved and still rejected; a package is named in `object` only.

# Which budgets cover a call

Budgets check and charge a call on the model, under the model's name, but a budget covers the call by any name it was
reached through. The **coverage chain** of a model call is the model and, read back from the call's execution path,
the aliases and routers before it, up to the first application, interceptor or toolset, which starts a call of its
own. A budget covers the call when its policy's `object` is `"*"` or names, directly or through a package, any name on
the chain.

| Call | Coverage chain | `@engineering` = `["weak", "medium", "strong"]` | `"*"` |
|---|---|---|---|
| `strong` → router `r1` decides `claude-opus-vertex` → model `m` | `strong`, `r1`, `claude-opus-vertex`, `m` | covered | covered |
| `m` called directly | `m` | not covered | covered |
| `hi-end` → model `m2` | `hi-end`, `m2` | not covered | covered |
| application `codemie` calls `strong` with its per-request key | `strong`, `r1`, `claude-opus-vertex`, `m` | covered | covered |

So a budget naming the tier aliases pays for routed calls, and direct model access needs a budget that names the
model or `"*"`. A model release retargets the routing-target alias; no package or policy changes.

When budgets of the caller's cost object cover a call at different positions of the chain, only those covering the
earliest position, nearest the head of the chain, are candidates. A budget naming `strong` takes a call made through
`strong` before a budget naming `m`, whatever their priorities, and when it has no money left the call is refused
with `budget_exhausted`; it does not fall through to the model's budget. Budgets at the same position are walked by
priority, as before. A budget with the object `"*"` counts as covering the call at the model, the last name of
the chain: it ties by priority with budgets that name the model, and yields to a budget that names an earlier name.

Two consequences to keep in mind:

* The chain follows the routing topology. Retargeting a router or an alias can change which budget pays.
* An interceptor in front of a model starts the chain again at the model, so budgets that name only the tier aliases
  do not cover that model. Add the model to the package when its calls should be covered.

# What a budget's amount is shared by: `per`

A budget policy's `per` sets what one counter is shared by, and so what its `cost` amount is the amount of:

| `per` | One counter for | Example |
|---|---|---|
| `["subject"]` | each user | "$100 per user" |
| `[]` | everyone the budget reaches: a pool | "$5,000 for the team" |
| `["object"]` | each matched object | "$300 per tier" |
| `["subject", "object"]` | each user and each matched object | "$50 per user per tier" |

Any other value, a different order or a repeated element, is refused with 422.

The **matched object** of a call is the name of its [coverage chain](#which-budgets-cover-a-call) that the budget's
`object` covers: for a budget naming tier aliases or a package of them, the alias the caller used (`strong`); for a
list of models, the model; for `"*"`, the model. Counting follows the matched object, not the model that answered, so
`$300 per tier` counts `strong` and `medium` apart whichever model the router picked. A pool, or a budget kept per
object, is drawn on by everyone who reaches it, including callers that indicate it with `X-DIAL-BUDGET`.

Counter rows live under `<costObject>/budgets/<id>/` and then, by `per`: `<user>` (as before), `_`,
`_/<object>` or `<user>/<object>`, and `<model>/costs`. `_` is reserved for "everyone"; a user whose id is `_` is
stored under another key and never shares the pool.

`budgets[]` of `GET /v1/user/limits` and `GET /v1/user/usage` reports the slice the caller draws on. A pool shows the
pot's `used`, the same for everyone. A budget kept per object has one entry per object, with the policy's `per` and
`slice` (the object) added: an entry for each deployment the policy names, a package replaced by its members, and for
`"*"` an entry for each object that has spent in the current windows.

Do not edit the `per` of a policy that has spend. The counters of the old shape are not read by the new one and the
new slices start at zero; create a new policy and assign it instead. Roll the new shapes out only after every instance
runs a version that supports them.

# Caps

A cap is a policy of `kind: "cap"`. A budget pays and a cap only refuses: when a cap has no room in a window, calls
it covers are refused, and it counts the calls a budget pays for. Both kinds spend `cost`, so a cap has
`quantity: "cost"`; `tokens` and `requests` stay refused on a policy, and token and request caps stay role limits. A cap has
the same `object`, `per` and `cost` as a budget, and no `priority`:

```json
{ "kind": "cap", "quantity": "cost", "object": ["claude-opus-vertex"], "per": [], "cost": { "month": 500 } }
```

The `kind` of a stored policy cannot change; write a new policy. The name `caps` is reserved, so it cannot be a cost
object or a folder of a policy or an assignment.

## Attached caps

"No more than $500 on opus within the project's budget." An assignment of a cap policy carries `attachedTo`, the id of
the budget it hangs on, `<costObject>/<id>`: an assignment of a budget policy, or a self-applying budget policy, in the
assignment's own cost object.

```json
{ "policy": "opus-500", "costObject": "IMF", "attachedTo": "IMF/imf-eng-1000",
  "subject": [ { "source": "title", "function": "EQUAL", "targets": ["Manager"] } ] }
```

The cap is effective for a call when its budget (the host) is the payer being checked, its subject matches the
caller, its `object` covers the call along the [coverage chain](#which-budgets-cover-a-call), and the assignment has
not expired. A cap with no room in a window makes its host used up for that call: an indicated or default host answers
429 `budget_exhausted`, and the walk goes on to the next candidate. A call the cap does not cover is still paid by the
host. The cap is charged with its host, in the same call. A host that has attached caps cannot be deleted (409); delete
the caps first. `attachedTo` is refused on a policy and on an assignment of a budget policy. In an admin manifest batch,
the host's assignment comes before the cap's, as the batch is checked in order.

## Standalone caps

A ceiling is a cap that hangs on no budget, with a `costObject` or without one.

- A cap policy that pins its `subject` applies by itself, like a self-applying budget. With a `costObject` it lives in
  that cost object's folder, `IMF/imf-ceiling`, and counts the calls whose cost object it is. Without one it lives
  outside any folder, counts every call, and is the company-wide cap.
- A cap policy that pins no subject is assigned like a budget, by an assignment without `attachedTo` that pins the subject
  and the cost object. A self-applying cap takes no assignment.
- A cap's subject rule `TRUE` reaches every call in its scope, however the cost object arrived, even by
  `X-DIAL-COST-OBJECT`, and an API key's calls too: a cap only refuses, so the rule about attesting a cost object does
  not apply to it, and a ceiling over a cost object counts users and keys alike. Other rules follow the caller: a key
  is reached by `roles` rules only. A key's bound budget is not stored, so no cap can be attached to it.

Every effective standalone cap must have room in every window, checked before the payer is resolved, whether the payer
is indicated, the default or found by the walk, and before a call with no budget gets its `no_budget`. A cap with no room
answers 429 `cap_exhausted` with `retry-after`: the time until every used-up window of the used-up caps has reset. The
message does not name the cap. In `shadow` mode the refusal is logged and counted in `dial_budget_rejections_total`
with `reason` `cap_exhausted`, and the call goes on; in `off` no cap is read or charged.

The order is: the 400s, the standalone caps, the payer (indication, default, walk), with the attached caps of each
payer checked while that payer is.

## What a cap counts

A cap counts a call only when a budget pays for it: the cost is added to the cap's slice after the call, in full, even
when it takes the cap over its amount. A call that no budget pays charges no cap. Core decides at the check which caps
are effective and charges exactly those. `per` and the matched object follow the rules of
[`per`](#what-a-budgets-amount-is-shared-by-per).

Cap rows, one per slice and with no model folder, live under `platform/limits`:

| Cap | Row |
|---|---|
| attached | `<costObject>/budgets/<host>/caps/<cap>/<per-key>[/<object>]/costs` |
| standalone, with a cost object | `<costObject>/caps/<cap>/<per-key>[/<object>]/costs` |
| standalone, without | `caps/<cap>/<per-key>[/<object>]/costs` |

`<per-key>` is as for a budget; a user whose id is `caps` is stored as `%63aps`, so that the rows of a budget and its caps
stay apart. The sweep removes a closed row when its cap, or the host of an attached cap, is no longer stored.

A cap costs one Redis read before the call and one update after it, for each cap that is effective for the call. Keep
the number of caps that can cover one call small.

Caps are not listed in `budgets[]` of `GET /v1/user/limits`, and a successful answer's spend headers report the
budget only. Write caps only after every instance runs a version that supports them: an older instance cannot read
`kind: "cap"`. Rename a cost object called `caps` before upgrading.

# Spending limits in the analytics log

The analytics log row of a model call whose limits Core checks, a JWT caller's or an API key's, carries a `spending_limits` object,
right after `project`:

```json
"project": { "id": "project-a" },
"spending_limits": { "mode": "enforce", "cost_object": "project-a", "outcome": "paid",
                     "package": "engineering", "policy": "engineering-pro", "assignment": "project-a/42" },
```

| Key           | Value                                                                                                  |
|---------------|--------------------------------------------------------------------------------------------------------|
| `mode`        | `spendingLimits.mode`: `off`, `shadow` or `enforce`. Always present; with `off` it is the only key       |
| `cost_object` | The cost object the call is charged to: the token's project claim, the cost object the request named where the identity provider sets no `costObjectPath`, or `spendingLimits.defaultCostObject` |
| `outcome`     | `paid`: a budget pays. `no_budget`: a 403 refusal: no budget covers the caller and the model, the indicated or default budget is not held or does not cover the call, or the walk is off. `exhausted`: the budget that would pay, or a cap, is used up; a standalone cap sets it only in `enforce`, as in `shadow` the call goes on and the cap is only logged and counted. Absent when a budget counter could not be read |
| `package`     | With `paid` or `exhausted`: the name, without `@`, of the package through which the budget that decided covers the call, the budget that pays or the budget or cap behind the refusal; absent when its `object` is `*`, lists the covered deployment by name, or has no package holding it. With several packages holding it, the first by name |
| `policy`      | With `paid`: the path of the budget's policy, as `budgets[].policy` of `GET /v1/user/limits` reports it |
| `assignment`  | With `paid`: the path of the policy assignment that grants the budget, `<costObject>/<id>`; absent for a policy that applies by itself |

The paying budget is the one the check before the call resolved: the indicated budget, the default budget, or the
first budget of the caller's cost object, by priority, that covers the model and has room. The call's cost is charged to it after the call, in `shadow` mode as in
`enforce` mode. `user.id` is the user's hash; `spending_limits` does not carry the user.

In `enforce` mode a call with `exhausted` is refused with 429, `retry-after` and error code `budget_exhausted`, and a
call with `no_budget` with 403 and error code `no_budget`, except on the Messages and Responses routes:

- On the Anthropic Messages route a client's own request gets a 402 with the Anthropic `billing_error` body, and on
  the Responses routes a 400 whose body is the message as `text/plain`, also through an alias. A background Responses
  request through an alias, and a call made with a per-request key, get a 429 with error code `no_budget`. Inside Core
  the refusal stays a 429 on these routes, so an alias candidate and a router still fall back on it.
- With an interceptor in front of the model, global interceptors included, the refusal is made on the interceptor's
  call, so the client gets what the interceptor answers (see [Codex spend limits](../codex-spend-limits.md)).

In `enforce` mode Core answers every refusal itself (`no_budget`, `budget_not_applicable`, `default_budget_not_applicable`,
`budget_exhausted`, `cap_exhausted`), so a row is written only when `analytics.collectFailedRequests` is on (the default):
an error row with `no_budget` or `exhausted` in `spending_limits`. The call to an interceptor writes no such row, see
[error rows](../tracing.md#error-rows-in-the-analytics-log). In `shadow` mode the call goes through and its row has them. The metric `dial_budget_rejections_total` counts refusals in both modes, with `reason` set to
the error code (`no_budget`, `budget_not_applicable`, `default_budget_not_applicable`, `budget_exhausted`, `cap_exhausted`, or one of the
400 codes) and `mode` to `spendingLimits.mode`.

A row has no `spending_limits` when:

- the caller is an API key, or an application whose call chain started with an API key, while the mode is `off`,
  or the key has no id;
- Core does not check the limits of the pass, as for the outer request of a translated interface;
- the row is not a model's: an application, interceptor or route row, or the router row of a decided request,
  whose `price` rolls up the model's;
- the row is the one the poller writes from the job record when a background Responses job ends. The poller
  charges no budget yet. A background job that its own stream ends is charged like any call, and its row has the
  object.

The spend charged to a budget is the sum of `token_usage.deployment_price` over the rows that name it. A call that
failed after the check, such as on an upstream error, has `outcome` `paid` with no or zero `deployment_price`.

`project.id` is the token's project claim, so it is empty when the token has none, while
`spending_limits.cost_object` then holds the default cost object.

# Cost object in the analytics log

Every row also carries a `cost_object` object: the cost object of the caller that started the call chain, and where it
came from. It follows `spending_limits`, or `project` when the row has none:

```json
"project": { "id": "project-a" },
"spending_limits": { "mode": "enforce", "cost_object": "project-a", "outcome": "paid", "package": "engineering", "policy": "engineering-pro" },
"cost_object": { "id": "project-a", "source": "claim" },
```

`source` is `claim` (the token's claim at `identityProviders.*.costObjectPath`), `key` (the cost object of the API
key's budget binding, else the key's project),
`header` (the cost object the user's request named with `X-DIAL-COST-OBJECT` or `X-DIAL-BUDGET`, where the identity
provider sets no `costObjectPath`) or `default` (`spendingLimits.defaultCostObject`). `project` stays in the row while consumers move to `cost_object`. The
row a background Responses job writes when it ends carries the cost object of the request that started the job; a job
started before an upgrade to this version has no `cost_object`.
