## Context

A resource dependency describes access an application asks for. Each application call resolves the explicit entries:
an entry that neither an administrator's approval nor the user's consent covers, or that the caller cannot reach, is
left out of the per-request key. The star entry (`/*`) is decided on each use of the key: it gives what the user can
reach, within the star's limit, and only after the user's consent or an administrator's approval. On `development` an
ungranted entry marked `required`, and a `required` star, stop the call before the application starts; a refusal that
a consent would fix is also coded during the call, on the Resource API, so a client has two ways to learn of it. The
application and the client, not Core, ask the user: Chat sends a channel id with every completion and Core relays the
question and the answer.

## Decisions

### D1. One way to ask: the client channel during the call

Nothing is refused before the start. A client handles the one interruption it already has for sign-in. When a single
Resource API access is refused and the user's consent to the star would give every missing right, the refusal carries
the code `resource_consent_required` and the application asks. A star consent can cover resources outside an explicit
entry; it never grants more than the user can reach. Refusals that no consent can fix, calls without a user and
failed askability checks stay a plain `403`. The OpenAI-shaped body stays for the Resource API only; chat completions,
Responses, Messages, MCP and the deployment routes answer no consent code.

**Rejected: keep both ways** - two client paths for one decision.
**Rejected: Core asks before the start** - Core would write questions and hold the call open; a client without a
channel would still need the `403`.

### D2. Remove `required`, and keep old inputs readable

`required` leaves the dependency model, validation, resolution and the consent status. Reading an old application
record, a config file or an incoming application or router declaration accepts the property and discards it, whatever
its JSON value type; syntactically invalid JSON stays invalid and every other property is still validated. It has no
effect on a star, an explicit entry or a delegated link. It is not serialized through the model and not returned by
application or consent API output; a later model-based rewrite omits it. Raw system export and import copy the original
bytes of application blobs, including the property; no migration or backup rewrite.

**Rejected: reject the old property** - records and config files written before must stay readable.
**Rejected: accept it with no effect but keep it in the model** - the field would be returned and saved though it does
nothing.

### D3. Legacy delegated links with `required: true` grant READ

A delegated link that was rejected only because it had `required: true` is valid once the property is ignored. It
grants `read` on its one deployment by the holder's authority, without user resource consent or an administrator's
approval. This is a deliberate authorization change, not only the removal of a refusal; it adds no target, access type
or holder.

**Rejected: keep rejecting those links** - the removed property would keep an effect.
**Rejected: require resource consent for those links** - links use the holder's authority, not the initiator's.

### D4. Config-file application duplicate ids stay as they are

Validated application writes and router config validation keep rejecting duplicate `link_id`s. A config-file
application is not shape-validated; its link checks look at the one matching link, so a duplicate id alone does not
deny an otherwise valid exact-target `read`. This is kept as it is, with no new guard.

**Rejected: reject duplicate ids at config-file runtime** - a new authorization guard needs its own scope.

### D5. Without an identity, skip only the two identity-bound contributions

When a per-request key has neither `userId` nor `project`, the OWN app-data contribution and the SHARED contribution
are empty; other rules keep their order and checks, so public and key-held rights still count. The guards apply to
every lookup that reaches those rules, with or without dependency entries, and to attachment checks. A path that failed
there before can now reach the existing downstream reads and conditional key updates.

**Rejected: return an empty whole lookup** - it would drop rights from the other rules.

### D6. The chain's status stays; the chain walk on the call goes

`dependencyResourceConsentStatus` in the consent document costs nothing on the call and is the only way to consent in
advance where nobody can be asked, such as a scheduled task. Core no longer walks the declared chain of the called
application on each user's call.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| User's call, uncovered `required` star (also of a declared dependency) | `403 resource_consent_required` before the start | call goes on; star decided on use | Calls with ungranted entries; User star decided on use |
| Ungranted explicit entry marked `required` | plain `403` before the origin | call goes on; entry left out of the key | Calls with ungranted entries |
| Coded refusal on chat completions, Responses, Messages, MCP, deployment routes | yes | no; Resource API only | When a refusal asks |
| Write with `required` on a star, link or entry | rejected or saved and returned | accepted; property discarded | Shape rules for resource dependency writes |
| `required` in consent status | can be present | absent | Resource consent status entries |
| Legacy link rejected only for `required: true` | no link grant | grants `read` by holder authority | Delegated links of a router; Delegated links of an application |
| MCP without key forwarding, ungranted entry | stops the call | call goes on, no per-request key | MCP delivery of dependency grants |
| Chain walk on each user's call | yes | no | Resolving the callee's dependencies |
| Lookup without user and project | app-data or share lookup can fail | those two contributions empty | The initiator's reach |

## Effect per request

A user's call of an application with `dependencies` no longer walks the chain (a deployment lookup per node, and for a
stored dependency an access check and a read). Resolution no longer checks an ungranted entry to decide whether to
fail the call; it still records the denial. The D5 guards skip bucket work only when both identities are absent. These
are source-path comparisons, not measured timings or round-trip counts.

## Risks / Trade-offs

- An application that relied on the refusal before the start now runs without the ungranted data and must handle the
  refusal: ask, or answer without it. A called application can ask only if its caller passes the channel header on;
  an application with no client channel, or an API-key call without a user, cannot ask.
- A consent to the star is broader than an explicit entry, within the user's rights and the star's limit.
- Security impact: the change is security-relevant. An origin can run without an ungranted dependency, and D3 makes a
  class of links grant `read`. No new endpoint, credential, consent store or grant source is added.
- Kept as they are, not fixed and not declared safe: duplicate link ids in config-file applications (D4); an alias
  retarget or delete-and-recreate between a refusal, the consent and the retry (alias existence is no proof it still
  points to the application of a running key; the application's alias name stays in the coded refusal); a dependency
  with `access: [null]`; a raw backup restoring the old property.
- D5 is not a full no-subject fix. It is reached only through a per-request key. A concrete-initiator OWN bucket
  failure in `getInitiatorResourcesAccess` for a covered dependency target remains, and a direct no-subject call
  without a key still fails with `500` in `getOwnResourcesAccess`.

### Protections that stay

| Boundary | What stays |
|---|---|
| Explicit or star grant above the initiator's reach | Approval or consent coverage and the initiator's own rights are both needed; no `share`; applications and toolsets at most `read`; star grants stay in the declared and consented limit. |
| Approval and a changed declaration | Approval binds to the ordered URL and access list; only the discarded property can change without losing it. Links are outside this list. |
| Consent for another application or call | Consent binds to the application and its creation time; call rights, revocation and the star are rechecked on use. |
| Refusal as an oracle | The code appears only for one single-resource access that the star consent can fully fix. |
| Invalid link | Kind, link id, delegate, target grammar, encoded URL and `read`-only checks stay; a target is one platform deployment or public alias, never a star, folder or user bucket. |
| Holder impersonation | Holders come from config applications and proxy routers; decision routers and stored applications cannot hold links; route and name collisions are rejected. |
| Chain, alias, MCP | Each application's own declaration decides at its pass; nothing propagates from a denied entry; MCP without forwarding gets no key. |

## Migration Plan

None. Read-only access leaves old bytes unchanged. Operator docs change: the field no longer promises a refusal.

## Code map

- `ResourceDependency`: read the old property without a model field; do not write it.
- `ResourceDependencyValidator.collectShapeIssues`, `collectLinkIssues`, `isValidLink`: list checks on validated
  writes and router config validation; individual link checks; no uniqueness check at runtime.
- `ResolveResourceDependenciesFn.resolve`: leave out ungranted entries without failing the call; `bakeReachableGrants`
  checks the initiator's reach before a covered entry is baked.
- `DeploymentGrants.linkGrant`, `holderLinks`, `isGrantedByLink`; `DeploymentService.holderLinkGrant`: exact-target
  `read`, holder selection, collision and alias-toolset exclusions.
- `ConsentService.resourceConsentStatus`, `coverOf`, `starEntry`, `ResourceCover.coverEntry`, `coverStar`: status of
  coverage, no `required`; the chain walk stays only for `dependencyResourceConsentStatus` (`DependencyChainWalker`).
- `AccessService.getAppResourceAccess`, `getSharedAccess` (D5 guards), `isConsentAskable`;
  `getInitiatorResourcesAccess` is not guarded.
- `UserResourceConsentService.findStarLimit`, `findCurrentConsent`, `findCoveringConsent`, `findPendingStar`,
  `coversCall`; `AdminConsentService.matches`: consent-on-use and approval snapshot checks.
- `ResourceConsentRequiredException` and the Resource API error writer: the coded refusal; error writers of the
  deployment, MCP and Messages controllers carry no consent code.
- `AliasService.targetDependencies`: one-target `read` entry, no `required`.
- `CollectRequestAttachmentsFn.shareAttachment`, `CollectResponseAttachmentsFn.processAttachedFile`, `apply`.
- `ResourceDependencyAuditLog.grant`, `denial`: kept; the start-failure event is gone.
- `ConfigEntityCodec`, `FileConfigStore`, `ApplicationService.writeApplication`; `AdminSystemExportService`,
  `AdminSystemImportService`: raw application payloads unchanged.
