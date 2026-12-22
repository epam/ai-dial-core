## Context

A resource dependency describes access the application requests. Core resolves explicit entries at each call and
omits entries that neither approval nor user consent covers, or that the caller cannot reach. Today an ungranted
entry marked `required` stops the call before the application can handle a refusal. A star not covered by an
administrator is decided on each use of the application's key; a refusal the user's consent to that star can fix
is reported to the application. The application and client, not Core, ask the user.

## Decisions

### D1. Remove the flag without breaking old inputs

Remove `required` from the dependency model, consent status, validation and call resolution. Accept and discard that
property when reading old application records, config files and incoming application or router declarations; do not
serialize it through the model or return it in application/consent API output. Raw system-export/import preserves
original blob payloads, including this property; those paths do not serialize the dependency model.
It has no effect for a star, an explicit entry or a delegated link, whatever its old value.
Discard this property regardless of its JSON value type; this does not make syntactically invalid JSON valid or
disable validation of any other property. Legacy compatibility belongs in this design and the test plan, not in
normative flag semantics.

**Rejected: reject the old property** - records and config files written before this change must remain readable.
**Rejected: keep it in the model** - the field would be returned or saved despite having no effect.

### D2. Ask only during resource use

An ungranted explicit entry never stops the call. When a single-resource Resource API access is refused and user
consent to the star would give the missing right, the existing coded refusal lets the application ask. A star consent
can cover resources outside an explicit entry; it does not grant more than the user can reach.

**Rejected: ask before starting for explicit entries** - the application would not get to use the client channel.

### D3. Allow otherwise-valid legacy delegated links to grant READ

Owner ruling (approved 2026-12-15): a legacy delegated link rejected only because it contained `required: true`
becomes valid when that property is ignored. It can grant the permitted READ on its one deployment by the holder's
authority, without user resource consent or admin resource-dependency approval. This is a deliberate authorization
delta, not merely removal of a pre-start refusal. It does not authorize any additional target, access type or holder.

**Rejected: keep rejecting those links** - that would retain the retired property's effect and break D1 parity.
**Rejected: require resource consent for those links** - links use holder authority, not the initiator-resource model.

### D4. Preserve config-file application duplicate-id runtime behavior

Owner ruling (approved 2026-12-21): do not add duplicate-id runtime hardening. Validated application writes and router
config validation retain list-level uniqueness checks. Config-file applications do not receive full shape validation;
`isValidLink` and `linkGrant` check the matching individual link, not uniqueness across its list. A duplicate id alone
therefore does not deny its otherwise-valid exact-target READ. Preserve that absent-property baseline across all eight
legacy variants. This is not a new authorization delta or a claim that duplicate lists are safe.

**Rejected: reject duplicate ids at config-file application runtime** - a new authorization guard needs separate scope
and approval; it is not preservation and is not part of this removal.

### D5. Skip only identity-bound app-data and share contributions without an identity

When `userId` and `project` are both null, OWN app-data and SHARED return an empty contribution, not an empty whole
lookup. All other rules retain their order and checks. Without an identity, these two contributions have no bucket
to use. The guards apply independently of a resource-dependency declaration, including ordinary permission lookups
without entries and attachment checks that reach these rules.

**Rejected: return an empty whole lookup** - that would suppress rights from other rules, including public and
key-held rights, rather than skip only the two identity-bound contributions.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| Ungranted explicit entry marked `required` | Call answers plain `403` before the origin | Call goes on; resource access follows the existing consent-on-use rules | Calls with ungranted entries |
| Write with the old property on a star or link | Rejected on shape validation | Accepted if the entry otherwise has a valid shape; property discarded | Resource dependencies in an application; Delegated links of a router |
| Legacy link rejected only for the old property true | No link grant | Valid link grants only permitted READ by holder authority, without resource consent | Delegated links of a router; design D3 compatibility ruling |
| Write with the old property on an explicit entry | Property saved and returned | Property discarded | Resource dependencies in an application |
| Consent status | An explicit entry can include the property | The property is absent | Resource consent status entries |
| MCP without key forwarding | An ungranted entry marked `required` stops the call | Call goes on without a per-request key | MCP delivery of dependency grants |
| Ordinary permission lookup without user or project, including calls without entries | App-data or share bucket lookup can fail when reached | Only these two contributions are empty; other rules and caller checks remain | D5 justified guard |
| Attachment checks without user or project | Checks reaching app-data or SHARED can fail on bucket construction | Those contributions are empty; existing attachment authorization and conditional key updates remain | D5 justified guard |

## Effect per request

No new mandatory Redis or blob reads on existing valid user/project paths. Resolution no longer checks ungranted
entries to decide whether to fail the call; it still records their denial. The two guards skip identity-bound bucket
work and the share lookup only when both identities are absent. A path that previously failed there can now execute
existing downstream reads and conditional per-request-key updates, including response attachment updates; this is
not zero additional work on previously failing paths. These costs are identified by source-path comparison, not
measured timings or round-trip counts. The coverage wording adds no lookup or reach check.

## Risks / Trade-offs

- An application that relied on a pre-start refusal now runs without the ungranted entry and must handle access failures.
- A consent to the star is broader than an explicit entry, within the user's rights and the star's access limit.
- An application with no client channel, or an API-key call without a user, cannot ask the user during the call.
- Config-file applications retain the existing list-uniqueness gap: an otherwise-valid matching link can grant READ
  despite another entry sharing its id. D4 preserves, but does not resolve or declare safe, this pre-existing risk.
- D5 is not a complete no-subject fix or a promise of a particular response or attachment success. Other blockers
  remain, including the separate OWN initiator bucket construction for a covered concrete dependency target.

### Security impact analysis and rulings

**Impact: security-relevant, not "no security impact".** Removing the explicit-entry start gate lets an origin run
without an ungranted dependency; D3 also makes a previously invalid class of links grant READ. Assets are user and
project resources, deployment invocation rights, per-request keys and consent records. The affected trust boundaries
are declaration-to-validation, holder-to-linked-deployment, initiator-to-application grants and running-key-to-resource
authorization. No new endpoint, credential, consent store or grant source is introduced.

The following are preservation requirements for implementation, not verified outcomes. Planned tests in `tasks.md`
check expected rights and refusals independently of parity, since three equally wrong variants could pass parity.

| Boundary / threat | Ruling and retained protection | Planned checks |
|---|---|---|
| Origin runs without an explicit grant | Accepted availability/control-flow change. Do not bake the denied entry; ordinary Resource API authorization still refuses it. Keep grant/denial audit records; remove only the obsolete pre-start runtime-failure event. | Resolution matrix; denied-resource tests |
| Legacy link starts granting | Accept exactly D3. A valid link is distinct from a user-resource request and conveys only READ to its matching deployment. No link can supply WRITE, SHARE or user-file access. | L1–L4 |
| Invalid individual link | Keep kind, nonblank link id, delegate, target grammar, encoded URL matching and READ-only checks. Targets remain one `models/applications/routers/aliases` platform deployment or one public alias, never star, folder, descendant path or user bucket. | L2, L3 |
| Duplicate link ids | Retain list-level rejection on validated writes and router config validation. Config-file application runtime checks individual matching links only; preserve its exact-target READ baseline without adding a uniqueness guard (D4). This existing gap is not declared safe. | L2 write rejection and separate config-file runtime parity |
| Untrusted holder impersonates a platform holder | Keep holder selection from config applications/proxy routers, decision-router exclusion from this holder-key path and config-route/name-collision protection. Decision-router candidate links remain separate. Stored user/public applications cannot hold links. An unrelated target cannot use the link. | L3, L4 |
| Explicit or star access exceeds initiator reach | Ordinary explicit grants still need approval/consent coverage and the initiator's own rights. Star grants remain within declared/consented limits and current initiator rights: no SHARE; applications/toolsets at most READ. D3 does not widen this resource scope. | S1, S2; covered matrix |
| Missing user/project identity becomes authority | D5 gives nothing from OWN app-data or SHARED without either identity. It does not replace the whole lookup or bypass other authorization and attachment checks. | Existing app-data and SHARED guard tests; entry-free public/attachment effects remain source-only |
| Approval survives a material declaration change | Admin approval stays bound to the ordered URL/access snapshot. Only changing the discarded property preserves that snapshot; URL/access/order changes invalidate coverage. Links remain outside this resource-approval list. | S3 |
| Consent reused for another application or call | Keep application identity/creation-time binding and initiator call-right checks. Consent to one application does not cover another. Pending-star use rechecks consent, revocation and call rights on the same running key; no new promise of revoking already baked explicit/admin grants. | S4 |
| Refusal becomes an authorization oracle | Keep coded refusal only for single-resource access where the user's star consent can supply all missing rights. Unreachable resources, unsupported rights, no-user callers and failed askability checks retain plain 403 without the consent code; deployment-consent checks remain separate. | S1, S2, S5 |
| Chain, alias or MCP bypass | Keep each application's own declaration/authorization at its target pass; no grant from a denied entry propagates by removing the start gate. MCP without forwarding gets no fabricated key. Alias target READ and existing alias authorization remain unchanged. | S5, S6; L4 |

**Alias boundary ruling:** remove the obsolete setter from `AliasService.targetDependencies`, preserving its one-target
READ entry. Retain existing alias names in coded refusals and existing deletion/call-right checks. The reported
retarget/delete-recreate identity risk between refusal, consent and retry is pre-existing and outside this change;
it is not fixed or accepted as safe here. In particular, alias existence/callability is not proof that it still points
to the application of a running key. No new target-binding guarantee is claimed; route it separately on the owner's
word. Stable-alias regression tests do not close that risk.

**Review ruling:** D3 and D4 are approved, but those rulings are not approval to implement the complete package. The revised
analysis and planned tests still need fresh independent specification/security review and the complete owner pause.

## Migration Plan

No migration or backup rewrite. Ignore the old property on model read and drop it on the next model serialization;
read-only access leaves old bytes unchanged. Raw system export/import preserves/restores original application blob
payloads, including the property, under existing backup rules. A later model-based rewrite omits it.
Update operator documentation: the field no longer promises a refusal before the call. Release notes are waived.

## Code map

- `ResourceDependency`: deserialize the legacy property without a model field; do not serialize it.
- `ResourceDependencyValidator.collectShapeIssues`: retain list checks on validated writes/router config validation.
  `collectLinkIssues` and `isValidLink`: retain individual link checks except the retired property; do not add uniqueness.
- `DeploymentGrants.linkGrant`, `holderLinks`, `isGrantedByLink` and `DeploymentService.holderLinkGrant`: preserve
  exact-target READ, allowed holder selection, route/name-collision and alias-toolset exclusions.
- `ResolveResourceDependenciesFn.resolve`: omit ungranted entries without failing the call.
  `bakeReachableGrants`: check initiator reach separately before baking a covered explicit entry.
- `AliasService.targetDependencies`: remove the retired setter; preserve the target's READ entry and authorization.
- `ConsentService.resourceConsentStatus`, `coverOf`, `starEntry`, `ResourceCover.coverEntry` and `coverStar`:
  report approval/user-resource-consent coverage, not effective grants; omit the retired field from status.
  For declared entries, `mayCall` masks USER coverage, not ADMIN coverage; the undeclared-star status branch uses
  `userOnly`. Do not turn this into a blanket caller-may-call guarantee or add target-reach reads to status.
- `AccessService.getAppResourceAccess` and `getSharedAccess`: the D5 guards affect only OWN app-data and SHARED.
  `lookupPermissions`, `lookupPermissionsAndAskable`, `hasReadAccessToContentOf` and `populatePermissions`:
  retain ordinary lookup, content and metadata checks, including callers without dependency entries.
  `getInitiatorResourcesAccess` retains its separate bucket construction; D5 does not guard it.
- `CollectRequestAttachmentsFn.shareAttachment` and `CollectResponseAttachmentsFn.processAttachedFile`:
  retain content-read checks and the interceptor's explicit app-data check.
  `CollectResponseAttachmentsFn.apply`: retain off-event-loop checks and conditional stored/in-memory key updates.
- `AccessService.isConsentAskable` and `UserResourceConsentService.findStarLimit`: retain the consent-on-use checks.
- `AdminConsentService.matches`, `UserResourceConsentService.findCurrentConsent`, `findCoveringConsent`,
  `findPendingStar` and `coversCall`:
  retain ordered approval snapshots, user/application identity binding and running pending-star consent/call checks.
- `ResourceDependencyAuditLog.grant`, `denial` and `runtimeFail`: retain grant/denial logging; retire only the start-failure event.
- `ConfigEntityCodec`, `FileConfigStore` and `ApplicationService.writeApplication`: exercise all read/write paths.
- `AdminSystemExportService.exportBlob/writeBlobContent` and `AdminSystemImportService.stageArchive/promoteStagedBlobs`:
  leave raw application payload export/restoration unchanged; no dependency-model sanitization or migration.
