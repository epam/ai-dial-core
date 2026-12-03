# Design

## Context

Each pass writes one analytics row, and the row carries a flag saying whether its caller's key is secured. The log
writer checks the flag twice. When it queues the row, it drops the bodies, so they don't count toward the backlog
limit. When it writes the row, it leaves out `request.body`, `response.body` and `assembled_response`. The flag comes
from the original key, and that key travels with the per-request key, so every pass in a chain has the flag of the
request that started it. A JWT user's roles, email and full claim payload travel the same way. A Responses API
background job writes its row later, from a record stored in Redis when the job was submitted, and the record carries
the same flag. Policy assignments already pick users with a `subject`: OR'd rules on `roles`, `email` or a claim path,
matched by the rule matcher that admin access, publications and org units also use.

## Decisions

### D1. A list of the generic rule that admin access and publications use
A group may be named by a role, a custom claim or a user name, and nobody knows yet which. The generic `Rule`
(`{"source": "user_name", "function": "EQUAL", "targets": ["test-user"]}`) already covers all three, and the shared
matcher reads it. It moves from `server` to `config` so a config POJO can hold it; a policy assignment's
`PolicySubjectRule` has the same shape but carries policy rules (no `key` source), so it is not reused. A `roles` rule
also matches an API key's roles. Claim and `email` rules match JWT users only, since a key has no claims.
**Rejected: a `secured` flag on a role** - it fits only if the group is a role. The group may not have one.
**Rejected: a new expression syntax (`custom_claim==true OR user_name==test-user`)** - a parser and a second matcher for
what the rule list already says.

### D2. The list is a Global Settings field in dynamic config, not a static setting
An API key's `secured` flag lives in dynamic config, so the JWT side does too: hot-reloaded, and editable through
`/v1/settings/platform/global` next to `spendingLimits`. It goes under an `analytics` object, so later analytics
switches have a place.
**Rejected: `analytics.securedSubject` in `aidial.settings.json`** - smaller, but changes would need a restart, it
would be missing from the admin API, and it would live apart from the key flag.

### D3. Boolean and number claims don't match
The matcher reads only text claims and arrays of text, and this change leaves it as it is. Widening it would change
which callers match admin access, publications, budgets and org units. Doing it for analytics only would make one rule
mean different things in two places. A group flagged by a boolean claim needs the identity provider to send it as text.
**Rejected: read booleans and numbers as text in the shared matcher** - a behaviour change for four other features.
**Rejected: read them as text in the analytics check only** - the same rule would behave differently in a budget
assignment.

### D4. An empty list matches nobody, and is valid
The shared matcher treats no rules as "everybody", and a policy assignment rejects an empty subject for that reason.
Here empty is the default, so it must be valid and must mean "nobody". The check skips the matcher when the list is
empty. A `null` list is rejected.
**Rejected: rejecting an empty list, as policy assignments do** - the default config would be invalid.

### D5. The log store decides when it saves the row, against the current config
`GfLogStore.admit` matches the row's roles, email and claims against the config in force, so a settings change applies
from the next row saved. The row carries the caller's fields, not a verdict, and the decision stays with the writer that
acts on it.
**Rejected: deciding at request start and carrying it on the context** - a second moment of truth next to the one the
writer already has, and the background job's row would still need its own.
**Rejected: carrying the decision in the per-request key** - it would freeze the decision for the whole chain and add
a field to a stored record. The claims already travel with the per-request key.

### D6. A background job's row is decided when it is saved, as any other row
The job record keeps `securedApiKey` as the key flag and adds `userEmail`; its roles and claims are already stored. The
row built from it goes through the same `admit`, so the synchronous and the background paths cannot disagree. A record
an older Core wrote has no email, so an `email` rule does not match its row.
**Rejected: storing the submit-time decision** - the two paths would then follow different configs, and the record
field would mean two things.

## Differences from today

| What | Today | After | Requirement |
|------|-------|-------|-------------|
| JWT user matching `analytics.securedSubject` | Bodies written | No bodies | Secured callers |
| API key, not `secured`, whose role a `roles` rule matches | Bodies written | No bodies | Secured callers |
| Settings singleton | Four fields | Five fields; `400` on invalid `analytics` | Settings singleton URL |
| Rule matcher, admin access, publications, budgets, org units | - | Unchanged | - |

## Effect per request

| | Today | After |
|---|---|---|
| Analytics row, empty subject (default) | Key flag read | Key flag read, then one list-is-empty check |
| Analytics row, with rules | - | A JSON path read of the claims per claim rule (`roles`/`email` read fields), and a `Pattern.compile` per `REGEX` target, as the shared matcher does; the rules are matched as configured, with no conversion |
| Redis / blob calls, body copies | - | None added |

Not measured: the cost of a rule check is the cost the budget subject match already pays per model call.

## Risks / Trade-offs

- [An operator expects a claim with a JSON `true` to match `"true"`] → the README states that only text claims match, and a test pins it.
- [An app called by a secured user also loses its bodies] → documented. It is what a secured key does today.
- [A broad rule (`TRUE`, a loose `REGEX`) hides every body] → the setting is admin-only and visible in the settings GET.

## Migration Plan

None: the setting defaults to `[]`, which matches nobody. The job record's `securedApiKey` keeps its meaning, and its
new `userEmail` is optional, so records read the same across an upgrade both ways.

## Code map

- `config/src/main/java/com/epam/aidial/core/config/Rule.java` - moved from `server/.../data/Rule.java`, imports updated.
- `config/src/main/java/com/epam/aidial/core/config/AnalyticsConfig.java` - new, `securedSubject` (`List<Rule>`) with
  `@NotNull` and `@ValidSubject`; on `Config.java` and `GlobalSettings.java` (`@Valid`) as `analytics`, whose setters
  read `null` as the default.
- `config/src/main/java/com/epam/aidial/core/config/validation/ValidSubjectValidator.java` - new; empty is valid,
  otherwise source, function, targets and `REGEX` patterns are checked; the message goes as a Hibernate message
  parameter.
- `server/src/main/java/com/epam/aidial/core/server/log/GfLogStore.java:isSecured`, called by `admit`; the config
  supplier comes from `AiDial.java:createLogStore` (`mergedConfigStore::get`).
- `server/src/main/java/com/epam/aidial/core/server/log/AnalyticsLogContext.java:from` (both) and
  `data/BackgroundJobRecord.java:from` - `userEmail`, from `ProxyContext.java:getUserEmail`.
- Settings wiring, as for `spendingLimits`: `MergedConfigStore.java:applySettingsWrite`, `applySettingsDelete`, the
  overlay read and the base copies; `ConfigResourceController.java` and `FileConfigController.java` settings GET bodies;
  `ConfigFileMigrateController.java`; `service/config/ConfigManifestSupport.java` (live copy and manifest apply).
- Tests: `ResourceBaseTest.java` tokens `roles:<a>,<b>`, `claims:<json>` and `email:<address>`;
  `ResourceBaseTest.java:createLogStore` captures rows before the store drops bodies and keeps the store as
  `analyticsStore`, which the tests ask; `RouterDecisionApiTest.java` background-job harness; `ConfigSettingsTest.java`;
  `GfLogStoreTest.java`.
