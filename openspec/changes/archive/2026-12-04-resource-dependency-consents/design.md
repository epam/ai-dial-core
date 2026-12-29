# Design

## Context

An application declares `resource_dependencies`. When Core mints the per-request key for a call of that application, it
checks that an administrator approved the exact list and adds each entry the initiator can reach to the key's
`perRequestSharedResources`, where later accesses find them. The consent document (`GET /v1/consent/{id}`) shows the
list but grants nothing, and a stored deployment consent is compared together with the list. A per-request key never
reads or writes the user's own space outside its `appdata` folder and the schema-declared resources, and never acts
with admin or global-reader rights: those require a request without a
per-request key. Explicit entries are resolved against "The initiator's reach", which `initiator-reach-full-rights`
widens before this change. After this change the cover is decided at mint, and the key carries a covered star whose
record is re-read once per request the key's own grants do not decide:

```mermaid
sequenceDiagram
    participant U as User
    participant C as Core
    participant R as Redis
    participant A as Application
    U->>C: chat completion (user token)
    C->>R: admin approval and the user's consent
    C->>A: call with a key carrying initiatorAccess
    A->>C: read files/<user bucket>/a.txt (key)
    C->>R: the record that covered the star
    C-->>A: 200, or 403 when it no longer covers
```

## Decisions

### D1. The star is an entry of the list, not a field of the application

The list already has its whole lifecycle in Core: the admin approval bound to the exact list, inheritance on writes
that omit it, the approval dropped on non-admin edits and copies, the consent document, the status and the audit. A
star entry joins all of them unchanged; only the shape check and the resolver learn the new target.

**Rejected: a separate field (`access_scope: all`)** - every place that handles the list would need a twin for the
field, plus the config schema, OpenAPI, export and import.

**Rejected: an absent list means the star** - every application without a list would start carrying the star.

**Rejected: `/*` or `/**`** - resource URLs in Core never start with `/`, and Core has no path patterns; `*` stands for
"all" as `PolicyObjectSet.ALL` does.

### D2. The star may be consented to for any application

Existing applications have no star in their stored lists, and adding one to each would be a migration. A user may
therefore consent to the star of any application; the star in a list is what an administrator can approve for all users
and what `required` can mark. An administrator's approval of a list without the star stays intact when a user consents
to the star, so an approved entry and a user's star live side by side. Other entries must be declared. The price is one
read of the user's consent record per application call (cached in Redis; a missing record is cached as missing), which
Core skips when the initiator is an API key.

**Rejected: consent only to a declared star** - existing applications could never reach the user's projects without a
rewrite of their stored lists.

**Rejected: a switch for undeclared stars, off by default** - existing applications would not work with projects by
default.

### D3. The cover is decided at mint; only the covering record is re-read on access

At mint Core decides the cover in the user's own context: the admin approval of the exact list, the user's consent, the
creation time, the user's right to call the application. A covered star becomes `initiatorAccess` with its rights and
the record that covered it (`coveredBy: user | admin`). On each access the key's own grants do not decide, a rule in
`AccessService` re-reads only that record, once per request made with the key, through the `UserResourceConsentService`
the proxy holds (its own constructor does not change), intersects its rights with the key's, and evaluates the initiator's rights at that moment. A user's record counts there only while it holds the application's current creation time,
read without an access check. A revocation, a narrowed consent, a withdrawn approval and a deleted or re-created
application reach the next request. The price: losing the right to call the application and an administrator's edit of
the approved list (the record stays, stale) reach a key already issued only from the next call, and a running background
job keeps the star until then.

**Rejected: re-decide the whole cover on every access** - two consent reads, a read and a parse of the application and
the call-right check per access; the call right for a stored application is itself an access check that would re-enter
the star rule, and `AccessService` would depend on the services built after it.

**Rejected: decide the cover only at mint** - a revocation would not reach a running background job.

**Rejected: a `*` entry in `perRequestSharedResources`** - the map holds grants decided at mint and matched by URL or
folder prefix; no prefix covers every type and bucket, and an exact `READ` on a deployment's url there is the right to
call it.

### D4. Explicit entries stay granted at key issue

`perRequestSharedResources` mixes dependency grants with alias, router, link and per-request permission grants and does
not record which is which. Explicit entries therefore stay as today: covered and reachable at mint, valid for the key's
life; a revocation reaches them from the next call.

**Rejected: re-check explicit entries per access** - it needs a second store and changes what `isGrantedByKey` sees,
which #2421 relies on.

### D5. The star is the initiator's reach, never writing applications and toolsets

The star's rights are "The initiator's reach", which `initiator-reach-full-rights` defines once for the star and for
explicit entries: admin rights count as `READ` only and only with non-empty rules, global-reader rights do not count.
The star adds one exception of its own: `applications` and `toolsets` are read only, because with consents surviving
edits (D7) an application that rewrote the user's application T would send the keys of every other user who consented
to T to its own endpoint, and toolset credentials would follow. The administrative gates do not change:
`hasAdminAccess`, and `OrgUnitSubjects.isRoleHolder` / `heldRoles`, which gate org-unit approvals, review and role
management and keep unit access read-only for keys; the star rule evaluates unit roles with writes on its own. An
admin's star key lists the public bucket as the folder rules show it, since listing follows `hasAdminAccess`. A key
with the star never signs the user in to or out of a toolset: the star reaches the user's own toolsets, whose
credentials stay with the user's own token.

**Rejected: exactly the initiator's rights** - a user's consent would let one application re-point what other users
run, an admin's consent would let an application rewrite the public bucket, and a global reader's would read every
user's data.

**Rejected: lift the `isOriginalRequest` gate in `hasAdminAccess` for star keys** - every administrative action would
open to an application, including approving its own list for all users.

### D6. The user's consent is its own record of consented entries

`USER_RESOURCE_CONSENT` at `user_resource_consent/<initiator bucket>/<application name>`, the name encoded as
`AdminConsentService` encodes its record's, holds the consented entries and the application's creation time, with the
cache expiry of `ADMIN_CONSENT`. A decision sets the rights of each URL it names and keeps the others, so one POST can
narrow; it replaces the record when the record holds another creation time. It is not `USER_CONSENT`: that record
answers "may this chain be called" and is accepted as a whole document. The star and explicit entries share the record,
so a later client that offers explicit entries needs no change of it. The record is keyed by the application's name, so
a move or a copy leaves it behind; the administrator's approval follows a move (`moveAdminConsent`) because it reviews
the application, while a user's consent is the user's own and is asked again under the new name.
`UserResourceConsentService` owns the user's consent as `AdminConsentService` owns the approval: it resolves the
application, checks and stores a decision, lists and revokes records, and decides when a consent covers a call
(`findCoveringConsent`), for the resolver and the consent document alike.

**Rejected: store the entries in `USER_CONSENT`** - the equality on the whole document would ask the deployment consent
again on every list change.

**Rejected: the cache expiry of `USER_CONSENT` (5 minutes)** - every per-access re-read past it would read the blob.

**Rejected: move the user's consent with the application** - the record lives in the user's bucket, and a move by
another editor would rewrite records of every user who consented.

### D7. A user's consent survives edits of the application

A consent is trust in the application and in everyone who can edit it, as an authorization of a Google Apps Script
project survives its editors' code changes and is asked again only for new services. An edit therefore keeps the
consent; a new or widened entry is not covered until consented. The administrator's approval is different: it reviews
what the application is, so a non-admin change ends it ("Non-admin writes keep the approval only when display fields
changed"). Overwriting an application keeps its creation time, so it is an edit too. Sharing an application for writing
is sharing that trust.

**Rejected: bind the consent to the approval-bound view** - every edit, the author's own included, would ask every user
again.

### D8. A consent is given only with the user's own token, never inferred from a write

`POST /v1/consent/{id}` with `resourceConsent` is the only way a consent is recorded. Core records nothing when the
owner writes the application: it sees the whole list on every write and cannot tell which entries the user saw; Chat's
editor posts the author's consent on save. A project API key has no user, so a resource decision is refused for it. A
body with `consent` too is validated in full before either record is written; the two writes are separate, so a failed
second write leaves the first and answers `500`, and repeating is safe. A decision binds to the application at `{id}`
when the POST arrives. The decision is `resourceConsent` in the request, the status `resourceConsentStatus` in the
answer, and fields of the body Core does not know are ignored, so a client that posts the answer back gives no resource
consent: what a client writes and what Core reports never share a name, as with Kubernetes' `spec` and `status`.

**Rejected: record the owner's consent on the owner's own writes** - an editor's or a key's additions would be recorded
as the owner's on the owner's next save, and imports and copies look like the owner's creation.

**Rejected: reuse the `consent` document for resources** - it lists every declared entry, so accepting it would consent
to explicit entries the user was not asked about, and today's clients posting it would start granting data.

### D9. A consent covers only while the user may call the application along the path of the call

The right is the caller's own, counted along the path of the call by one check (`DeploymentService.mayInitiatorCall`)
when the decision is posted, when the consent document reports `covered` and when a key is issued: through the alias the client called when there is one, else the application itself. An alias whose
`userRoles` admit the user thus opens consent to its target even when the target's own `userRoles` do not. A grant of
a delegated link never counts, nor global-reader rights, so an application reachable only through a link, or only
through a global reader's rights, is covered by an administrator's approval only. Revoking does not check the right: a user can always withdraw a record, by the name `GET /v1/consent`
lists. `stale` there marks what holds for every path (the application gone or re-created); the call right is decided per
call.

**Rejected: let a stored consent cover regardless** - a user who lost the right to call an application would keep
granting it data through a link.

**Rejected: count only the application's own right** - a decision through an alias would be stored and never cover.

**Rejected: resolve aliases on DELETE** - an alias retargeted or closed since the decision would remove another record
or fail; the record name is what `GET /v1/consent` lists.

### D10. Deployment consent ignores the list

The rule "a declaring application is never accepted automatically" and the comparison of `resources` belong to the
list's consent, which `USER_RESOURCE_CONSENT` now owns. Acceptance follows `features.consentRequired` alone, and a
stored document is compared without `resources`, so no stored consent is asked again. The answer always carries the
document, so a client sees `resourceConsent` also when the deployment consent is accepted; `adminConsented` there tells
Chat to show "covered by administrator approval" and not to ask.

**Rejected: keep comparing `resources`** - every stored consent of a `consentRequired` application with a list would be
asked again once.

**Rejected: a separate URL for resource consents** - the document and the decision belong to the same application and
are posted together; `GET /v1/consent` lists only resource consents and `DELETE` keeps the deployment consent, because
the deployment consent has its own lifecycle and no withdrawal in this change.

### D11. Consent decisions are audited on the resource-dependency logger

Each recorded decision and revocation writes a line on `ResourceDependencyAuditLog` with the user, the application and
the entries, as admin consent decisions do.

**Rejected: no audit** - grants of a user's data would have no trail next to the administrator's.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| A user's consent covers entries | shown, never granted | covers what the approval does not, with the rights both declared and consented | Cover of an entry |
| The star `*` | refused | accepted, one per list; consentable for any application | The star entry, The user's consent |
| A per-request key reads the user's own space, with a covered star | `403` | `200` | What the star grants |
| A per-request key of an admin, with a covered star | no admin rights | `READ` where admin rights reach, review copies included | The initiator's rights under the star, Review bucket access |
| A per-request key of a global reader, with a covered star | no global-reader rights | no global-reader rights | Global reader access |
| A key with a covered star writes through a unit editor role | `403` | `200` | What applications do through unit roles |
| `GET /v1/consent/{id}` of a declaring application without `consentRequired` | not accepted | accepted | User consent document of a declaring application |
| An accepted `GET /v1/consent/{id}` | no document | the document and `resourceConsent` | same |
| A stored deployment consent after the list changes | not accepted | accepted | same |
| A resource decision from a project API key | — | `403` | Who may give a resource consent |
| `GET /v1/consent`, `DELETE /v1/consent/{id}` | not routed | served | List the user's consents, Revoke the user's consent |
| An application without a list | behaves as before | a user may consent to its star | Resource dependencies in an application |
| `consented` of the admin consent status | the request-time condition | the condition at key issue; a live key follows its record | Admin consent status |

## Effect per request

| Request | Today | After |
|---|---|---|
| Call of an application, user initiator | 1 `ADMIN_CONSENT` read when it declares entries | + 1 `USER_RESOURCE_CONSENT` read; when a star or entry is consented, the call-right check (in memory for a config application, a share lookup for a stored one) |
| Call of an application, API-key initiator | as today | no change |
| Access by a key without `initiatorAccess` | — | no change |
| Request by a star key that the key's own grants do not decide | — | 1 read of the covering record per request, and the initiator's rules (shares: 1 read per type) |
| `GET /v1/consent/{id}` | the deployment consent, the admin consent of a declaring application | + 1 `USER_RESOURCE_CONSENT` read |
| `GET /v1/consent` | — | a listing of the caller's records and a read of each record's application for `stale` |

Each read is one Redis round trip while cached; a missing record is cached as missing for the cache expiry of
`ADMIN_CONSENT`, after which one blob read refills it. Measured by counting resource-service calls for a star key
reading 100 files, for a key with an approved explicit entry, and for a call of an application without a list
(task 6.2).

## Risks / Trade-offs

Accepted; each item names the decision it follows from.

- **The widest grant** (D5). An application with the star reads and writes the user's data with the user's rights,
  other applications' `appdata` and code-app sources in `files` included (the owner's next deploy ships them; deploying
  is the owner's action), and reads what an admin reads. An admin should not run an untrusted application. The operator
  docs say so.
- **Edits keep the consent** (D7). An editor of a shared application, or an overwrite of it, can change what it does
  and where its endpoint points, with the consent of its users. The operator docs warn that sharing for writing shares
  that trust.
- **Toolset credentials.** Under the star, the user's own stored credentials of a toolset are attached when the
  application calls that toolset with its key; no API returns them.
- **Pass-on** (D3, D4). A star key can grant what it reaches to the keys it sends on, through the per-request
  permission API or attachments; those grants last until that call ends and do not follow a revocation.
- **Changes reaching the next call** (D3, D4). Losing the right to call the application and an administrator's edit of
  the approved list reach a key already issued only from the next call; a running background job keeps the star until
  it ends; an explicit entry stays granted on a live key after a revocation or a re-creation of the application.
  Re-checking the call right on access would re-enter the star rule; it is a follow-up.
- **Removing a declared star** (Cover of an entry). After an author narrowed the declared star, removing it from the
  list gives back the rights the user consented to.
- **Same creation time** (D6). An application restored from a backup with its old creation time is covered by the
  consents given before.
- **One read per call** (D2). Every application call by a user reads one consent record; a missing one is cached as
  missing for the cache expiry of `ADMIN_CONSENT`, one Redis entry per user and application called.
- **Binding at POST** (D8). A decision binds to the application at `{id}` when the POST arrives.

## Migration Plan

None. The new record type starts empty, `initiatorAccess` is written only when set. During a rolling upgrade a node of
the previous release ignores `initiatorAccess`, so a key it serves gets no star there, which fails closed.

## Code map

- Shape: `ResourceDependencyValidator.java:collectShapeIssues`, `collectUrlIssues`, `checkTarget`, `rejectWildcards`,
  `requestsOf`, `validateShape`.
- Resolution: `ResolveResourceDependenciesFn.java:apply`, `resolve`, `resolveConsented`, `resolveEntry`,
  `bakeReachableGrants`, `bakeGrant`; `AdminConsentService.java:isAdminConsented`, `adminConsentDescriptor`;
  `ApiKeyData.java:grant` and its `@JsonInclude(NON_NULL)` fields (`rootDeployment`).
- Access: `AccessService.java:lookupPermissions` (a path inside a skill or project also looked up as its root, #2405), `getSharedAccess`, `getUnitRoleAccess`, `getAdminAccess`,
  `getGlobalReaderAccess`, `getReviewAccess`, `getInitiatorResourcesAccess`, `hasAdminAccess`; `RuleMatcher.java:match`;
  `OrgUnitGrants.java:access`; `OrgUnitSubjects.java:isRoleHolder`; `OrgUnitApprovals.java:mayReadReviewCopy`;
  `PublicationService.java:hasReviewAccess`; `ProxyContext.java:initExtractedClaims`, `isOriginalRequest`.
- Call right: `DeploymentService.java:findDeployment`; `AliasService.java:findTarget`; the initiator's rights as
  `AccessService.java:lookupInitiatorPermissions` evaluates them (never the key's context).
- Consent: `ConsentController.java:requestConsent`, `acceptConsent`; `ConsentService.java:buildConsent`,
  `acceptConsent`, `getResourceDescription`; `Consent.java`, `AcceptConsentRequest.java`, `ReviewConsentResponse.java`;
  `storage` `ResourceTypes.java` (`USER_CONSENT`, `ADMIN_CONSENT`); `storage` `ResourceService.java:getResource`,
  `putResource`, `computeResource`; `BucketBuilder.java:buildInitiatorBucket`; `AiDial.java:getResourceSettings`.
- Record path limit: as `AdminConsentService` checks its record ("Id too long for a record").
- User's consent: `UserResourceConsentService.java:checkDecision`, `applyDecision`, `revokeConsent`, `listConsents`,
  `findCoveringConsent`, `findCurrentConsent`, `coversCall`, `readForInitiator`; `DeploymentService.java:findApplication`.
- Response attachments: `CollectResponseAttachmentsFn.java:apply` (the access checks, which may read the star's record,
  run on the task executor).
- Routes: `RouteTemplate.java` (`USER_CONSENT`), `ControllerSelector.java`.
- Audit: `ResourceDependencyAuditLog.java`.
