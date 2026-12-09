# Design

## Context

A user's call gives the application a per-request key. Its star is covered when the key is issued, or, for an
application without a list, decided on each request with the key. When the key reads, writes or lists a resource the
star would give but nothing covers, the Resource API answers a plain `403`, and the application cannot tell that one
consent of the user would fix it. The client channel (`/v1/ops/client-channel/*`) already lets an application ask the
user: the chat sends its channel id with `X-DIAL-CLIENT-CHANNEL-ID`, Core copies the client's headers to the
application, the application sends `interact` with that header, Core relays it to the chat (prefixing the request id
with the asking application) and relays the chat's report back. A called application has the header only if its
caller passes it on.

```mermaid
sequenceDiagram
    participant U as User (Chat)
    participant Core
    participant A as Application (key)
    U->>Core: message (user token, X-DIAL-CLIENT-CHANNEL-ID)
    Core->>A: call (key, the header)
    A->>Core: read files/<user>/a.txt
    Core-->>A: 403 resource_consent_required, applications [A]
    A->>Core: interact (the header), its own question
    Core-->>U: the question, id prefixed with A
    U->>Core: POST /v1/consent/A (Allow), report
    Core-->>A: the report
    A->>Core: read again → 200
```

## Decisions

### D1. Only a single-resource access asks
The Resource API's read, write and listing of one resource (and the listing inside a skill or project) is where an
application first needs the user's data; asking there is asking in context. The answer carries the code on the failed
operation, as MCP's `-32042` and OpenAI's `insufficient_scope` do.
**Rejected: also attachments and skills in the application's requests** - another route and error shape; the
application can read the file itself first and ask there.
**Rejected: every refusal the star would fix** - copy and move check two resources with different rights, and each
route answers in its own shape.

### D2. The code only when a consent would fix the access
The checks run on the refusal path only, cheapest first: the initiator, a star decided on use (D3: a star covered by
an administrator at issue would not see a new consent), the type cap (no read), the star rights already held, the declared `access`, the call right, and last the user's own reach (`lookupInitiatorPermissions` on the star's candidates).
**Rejected: the code on every refusal of a key with a star** - the application would ask in vain and the retry would
fail the same way.

### D3. Every star no administrator covers is decided on use
Without this, a consent given during the call never reaches the running key of an application with a list: the key
holds neither a covered star nor `pendingStar`. The same holds for a star the user's consent covers with fewer rights
than it could have: its baked rights cap what a wider consent gives. So every star the user's consent covers is decided
on use, which also checks the user's right to call the application on each request (a follow-up of #2446); a star
an administrator's approval covers stays baked. The pending star already reads the current list.
Such a key now writes both the grant line at issue and `resource_dependency_star_use` on use.
**Rejected: write the star into the key when the consent is given** - Core does not know the live keys of a user.

### D4. The application asks through the client channel as it is; Core only relays
Core's part is to tell the application that a consent would fix the access (D1, D2) and to let the consent reach the
running key (D3). The question is the application's: it sends `interact` with the header it received, its own id and
params (the id to consent to from `applications`), as for any other method. Core already prefixes the id with the
asking application, so a client knows who asks without trusting the params, and a client already ignores an id it has
answered, so an application uses a new id per question.
**Rejected: the channel as a field of the key, and the question's id and params set by Core** - the channel would
behave differently for one method, and Core would carry consent logic in a generic channel (review of #2468).

### D5. The No is the client's
A client that the user answered No remembers it for the application (a short period, e.g. 10 minutes) and answers the
application's next question `denied` itself; MCP leaves rate-limiting of questions to the client the same way. The
coded refusal does not change after a No: the application learns the user's answer from the report.
**Rejected: the No in Core (an API call kept in Redis with a TTL)** - consent logic around the channel, and a store,
an API and a setting for what a client keeps better.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| A key's refused read, write or listing that a consent would fix | plain `403` | coded `403` with `applications` | Consent asked during the call |
| The star of an application with a list, not covered at issue | none for the whole call | decided on each request | A star no administrator covers is decided on use |
| A star the user's consent covers | baked at issue (record and creation time re-read; call right only at issue) | decided on each request: a lost call right or a narrowed list reaches the next request; a `star_use` audit line per request | A star no administrator covers is decided on use |
| Audit | — | `resource_dependency_consent_required` with `resource` for a refusal during the call | Consent asked during the call |
| The client channel | — | unchanged | — |

## Effect per request

| Path | Today | After |
|---|---|---|
| A key's access that succeeds | as today | as today |
| A key's refusal that may ask | the star's read (once per request) | plus: the application read (and the alias read for a call through a stored alias), the user's reach (the initiator rules), the call right; when the user's record holds `*`, the application and the alias are read twice (for the star's rights and for the limit) |
| A key whose star no administrator covers | a covered star: record and application per request; none otherwise | the pending star: record per request, only on a resource it could add to; application and call right when the record holds `*` |

Measured with a spy on `ResourceService` and Redis `INFO commandstats` around one warmed request: a refusal that asks
adds the application read (one `hmget`) to the 5 commands of a plain refusal; a successful read with a star the user's
consent covers costs 5 commands for a direct call and 6 through a stored alias (the alias read for the call right).

## Risks / Trade-offs

- The coded refusal tells the application, before any consent, that the user holds the right: an application can probe
  public folders, review copies and public content and learn the user's org-unit roles, review or administrator
  status (never the data). In the user's own bucket the owner holds every right, so nothing is learnt there. Accepted.
- A called application can ask only if its caller passes the channel header on, as for every `interact` method.
- The question's text and params are the application's; a client takes the asker from Core's id prefix and shows what
  `GET /v1/consent/{id}` returns.
- A client without the No keeps being asked by an application that retries.

## Migration Plan

None.

## Code map

- Refusal: `AccessControlBaseController.java:handle`, `ComplexResourceMetadataController.java:handle`;
  `AccessService.java:lookupPermissionsAndAskable`, `isConsentAskable`; `ResourceConsentRequiredException.java`.
- Star: `AccessService.java:getStarAccess`, `filterStarCandidates`, `resolveStarRights`, `lookupInitiatorPermissions`;
  `ResourceDependencyValidator.java:starRightsOn`, `starLimit`, `firstStar`, `requestsOf`;
  `UserResourceConsentService.java:findPendingStar`, `findStarLimit`, `coversCall`, `readForInitiator`;
  `DeploymentService.java:findAlias`, `mayInitiatorCall`.
- Pending star at issue: `ResolveResourceDependenciesFn.java:apply`, `resolveCovered`; `ApiKeyData.java:pendingStar`.
- Client channel (unchanged, relied on): `ClientChannelController.java:interact`, `getRequestIdPrefix`.
- Audit: `ResourceDependencyAuditLog.java:consentRequired`, `consentRequiredDuringCall`.
