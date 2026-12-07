# key-budget-binding Specification Delta

## Purpose

How an API key is bound to the one budget that pays its calls: the key's `budget` field, its checks on every write
path, the assignment Core derives from it, the mode rules and boot guard, and the counter copy for migration.

## ADDED Requirements

### Requirement: Budget field on the key
A key record SHALL accept `budget`, `{"policy": "<policy path>", "costObject": "<cost object>"}`, on `PUT
/v1/keys/platform/<name>` and in a `Key` manifest, and key reads SHALL return it as written. Core SHALL answer `400`
when it is not an object with those two non-blank strings, or `costObject` is not one path element.

#### Scenario: Key written with a binding
- **WHEN** an admin sends `PUT /v1/keys/platform/imf-app` with a valid key and
  `"budget": {"policy": "IMF/apps", "costObject": "IMF"}`
- **THEN** Core answers `200`, and `GET /v1/keys/platform/imf-app` returns that `budget`

#### Scenario: Malformed binding
- **WHEN** an admin sends the key with `"budget": "IMF/apps"` or `"budget": {"policy": "IMF/apps", "costObject": "a/b"}`
- **THEN** Core answers `400` and writes nothing

### Requirement: Binding names a bindable policy
Core SHALL answer `422` and write nothing to a key write whose `budget` names a policy that is not stored, is not a
`cost` budget, pins a `subject`, pins a `costObject` other than the binding's, or is a project policy of another cost
object.

#### Scenario: Missing policy
- **WHEN** an admin writes a key with `"budget": {"policy": "IMF/nope", "costObject": "IMF"}` and no policy
  `IMF/nope` exists
- **THEN** Core answers `422` with a message naming `IMF/nope`

#### Scenario: Policy with its own subject
- **WHEN** the policy `IMF/users` pins `subject`, and an admin writes a key bound to it
- **THEN** Core answers `422`

#### Scenario: Policy of another cost object
- **WHEN** an admin writes a key with `"budget": {"policy": "EDU/apps", "costObject": "IMF"}`
- **THEN** Core answers `422`

#### Scenario: Global policy
- **WHEN** the global policy `apps` pins neither `subject` nor `costObject`, and an admin writes a key with
  `"budget": {"policy": "apps", "costObject": "IMF"}`
- **THEN** Core answers `200`

### Requirement: The binding is the key's assignment
A bound key SHALL hold one budget instance, `<costObject>/key:<name>`, of the bound policy, with the subject `key`
`EQUAL` the key id. It SHALL take effect when the key write returns, follow a rebind, and end with the key's
deletion. It SHALL NOT be readable at `/v1/policy_assignments/<costObject>/key:<name>`.

#### Scenario: Rebind
- **WHEN** key `keys/platform/imf-app` is bound to `IMF/apps`, and an admin re-`PUT`s it bound to `IMF/apps-gold`
- **THEN** the key's next call is paid by `IMF/key:imf-app` under the amounts of `IMF/apps-gold`

#### Scenario: Not an assignment record
- **WHEN** key `keys/platform/imf-app` is bound in `IMF`
- **THEN** `GET /v1/policy_assignments/IMF/key:imf-app` answers `404`

#### Scenario: Key deleted
- **WHEN** an admin deletes the bound key `keys/platform/imf-app`
- **THEN** no budget instance `IMF/key:imf-app` exists, and the key's secret answers `401`

### Requirement: File key binding
A file-config key SHALL accept `budget` as a blob key does. The file load SHALL fail when a key has `budget` and no
`id`, or a malformed `budget`. A file key whose binding names a policy that is missing or not bindable SHALL be bound
to a withdrawn budget, with a warning naming the key, and SHALL NOT fail the load.

#### Scenario: File key with a binding
- **WHEN** a config file declares a key with `"id": "keys/platform/imf-app"` and
  `"budget": {"policy": "IMF/apps", "costObject": "IMF"}`
- **THEN** the key's calls are paid by `IMF/key:imf-app`

#### Scenario: Binding without an id
- **WHEN** a config file declares a key with `budget` and no `id`
- **THEN** the load fails with an error naming the key's project

### Requirement: Budget required by mode
When `spendingLimits.mode` is `shadow` or `enforce`, a key write without `budget`, by `PUT` or manifest, SHALL be
answered `400` and write nothing. In `off`, `budget` SHALL be optional; when present it SHALL be checked and stored.
A file migration moves a key as it is and SHALL NOT need a `budget`.

#### Scenario: Key without a budget in enforce
- **WHEN** `spendingLimits.mode` is `enforce` and an admin sends `PUT /v1/keys/platform/new-app` without `budget`
- **THEN** Core answers `400` and writes nothing

#### Scenario: Dormant binding in off
- **WHEN** `spendingLimits.mode` is `off` and an admin writes a key bound to `IMF/nope`, which does not exist
- **THEN** Core answers `422`

#### Scenario: Migration of an unbound key in shadow
- **WHEN** `spendingLimits.mode` is `shadow` and an admin migrates `{"types": ["keys"]}` with a file key without
  `budget`
- **THEN** the key's result is `migrated`

#### Scenario: No binding in off
- **WHEN** `spendingLimits.mode` is `off` and an admin writes a key without `budget`
- **THEN** Core answers `200`

### Requirement: Unbound keys at boot and reload
A key is unbound when it has no `budget` or no id; a file key whose secret a blob key also holds, as after its
migration, is not counted. In `shadow`, each rebuild SHALL log a warning listing the unbound keys. In `enforce`, Core SHALL NOT start while a key is unbound; a reload or settings write that would make the mode
`enforce` with an unbound key SHALL keep the last good config, a settings `PUT` answering `409` naming a key.

#### Scenario: Shadow lists unbound keys
- **WHEN** `spendingLimits.mode` is `shadow` and blob key `keys/platform/edu-app` has no `budget`
- **THEN** a warning after each rebuild names `keys/platform/edu-app`

#### Scenario: Enforce at startup
- **WHEN** the config sets `spendingLimits.mode` `enforce` and a file key has no `budget`
- **THEN** Core does not start, and the error names the key's id or project

#### Scenario: Migrated file key
- **WHEN** `spendingLimits.mode` is `enforce`, file key `proxyKey1` with `"id": "keys/platform/imf-app"` has been
  migrated to the bound blob key `keys/platform/imf-app`, and stays in the file
- **THEN** a reload is taken, and no warning names `proxyKey1`

#### Scenario: Switching to enforce
- **WHEN** `spendingLimits.mode` is `shadow`, key `keys/platform/edu-app` has no `budget`, and an admin sends
  `PUT /v1/settings/platform/global` with `{"spendingLimits": {"mode": "enforce"}}`
- **THEN** Core answers `409` naming `keys/platform/edu-app`, and the mode stays `shadow`

### Requirement: Withdrawn budget refuses and keeps the key
A policy delete SHALL NOT be refused because keys are bound to it. While a key's binding names a policy that is
missing or no longer bindable, its calls SHALL be refused in `enforce` with 403 `no_budget`, and the key SHALL keep
authenticating and stay readable.

#### Scenario: Policy deleted under a bound key
- **WHEN** key `keys/platform/imf-app` is bound to `IMF/apps`, no assignment references `IMF/apps`, and an admin
  deletes the policy
- **THEN** the delete answers `204`, the key's next call to `m` gets 403 with `error.code` `no_budget` and
  `error.message` `Budget IMF/key:imf-app bound to this key is withdrawn`, and `GET /v1/keys/platform/imf-app`
  answers `200`

#### Scenario: Policy given a subject
- **WHEN** an admin updates the bound policy `IMF/apps` to pin a `subject`
- **THEN** the key's next call gets 403 with `error.code` `no_budget`

### Requirement: Counter copy on a key write
`PUT /v1/keys/platform/<name>?copyCounters=true` with a `budget` SHALL, after the write, copy the spend of the
current day and month windows in the key's role cost records, per deployment, into the slice the key draws on in the
bound budget, one row per deployment, raising each window to at least the copied amount and never lowering it.

#### Scenario: This period's spend kept
- **WHEN** key `keys/platform/imf-app` of project `IMF` has spent $40 on `m` this month and $5 today by its role cost
  records, and an admin binds it to a `["subject"]` budget of `IMF` with `copyCounters=true`
- **THEN** the key's row for `m` in `IMF/key:imf-app` has month `used` $40 and day `used` $5

#### Scenario: Copy repeated
- **WHEN** the admin sends the same `PUT` with `copyCounters=true` again
- **THEN** the row still has month `used` $40

#### Scenario: Budget kept per object
- **WHEN** the bound policy's `per` has `object` and the `PUT` has `copyCounters=true`
- **THEN** Core answers `400` and writes nothing

#### Scenario: Without the flag
- **WHEN** the admin binds the key without `copyCounters`
- **THEN** the key's rows in the bound budget start from zero
