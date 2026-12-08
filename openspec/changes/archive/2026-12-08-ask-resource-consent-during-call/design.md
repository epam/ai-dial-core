# Design

## Context

A user's call gives the application a per-request key. Its star is covered when the key is issued, or, for an
application without a list, decided on each request with the key. When the key reads, writes or lists a resource the
star would give but nothing covers, the Resource API answers a plain `403`, and nothing asks the user. The client
channel (`/v1/ops/client-channel/*`) already lets an application ask the user: the chat subscribes, the application
sends `interact`, the chat reports the answer. The channel is found by the `X-DIAL-CLIENT-CHANNEL-ID` header of the
`interact` request; the root application gets it only because Core copies the client's headers to it, and a called
application only if its caller passes it on. Nothing about a missing star reaches the channel, and nothing records a No.

```mermaid
sequenceDiagram
    participant U as User (Chat)
    participant Core
    participant A as Application (key)
    U->>Core: message (user token, channel c1)
    Core->>A: call (key carries c1)
    A->>Core: read files/<user>/a.txt
    Core-->>A: 403 resource_consent_required
    A->>Core: interact resource/consent
    Core-->>U: question {application, path} on c1
    U->>Core: POST /v1/consent/{application} (Allow or No), report
    Core-->>A: answer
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
The checks run on the refusal path only, cheapest first: the initiator, the channel, a star decided on use (D3: a star
covered by an administrator at issue would not see a new consent), the declared `access` and the
type cap, the call right, the No, and last the user's own reach (`lookupInitiatorPermissions` on the star's candidates).
The question (D5) is accepted from the same keys.
**Rejected: the code on every refusal of a key with a star** - the application would ask in vain and the retry would
fail the same way.

### D3. Every star no administrator covers is decided on use
Without this, a consent given during the call never reaches the running key of an application with a list: the key
holds neither a covered star nor `pendingStar`. The same holds for a star the user's consent covers with fewer rights
than it could have: its baked rights cap what a wider consent gives. So every star the user's consent covers is decided
on use, which also checks the user's right to call the application on each request (the follow-up of #2446 D3); a star
an administrator's approval covers stays baked. The pending star already reads the current list.
Such a key now writes both the grant line at issue and `resource_dependency_star_use` on use.
**Rejected: write the star into the key when the consent is given** - Core does not know the live keys of a user.

### D4. The channel is a field of the key, set at the root and inherited
Like the trace id and the initiator, the root key takes it from the request and each child takes it from its parent;
a child's header never counts. The question goes to the chat of the call, as an MCP elicitation goes to the session that
made the request.
**Rejected: `HTTP_HEADERS_TO_STORE`** - a child whose parent has none takes its own header, so an application chooses
where its children ask.
**Rejected: the field for every `interact`** - other methods would change for the applications that use them today.

### D5. Core writes the question
Core sets the id under the key's application and the params `{application, path}`; the application's id and params
are dropped. The platform says who asks, not the application. A question asked while one of the application waits in
the channel takes its id and publishes it again, so parallel refusals make one dialog and a reloaded chat gets it; a
later question gets a new id, because a client remembers answered ids (Chat ignores an id it has resolved for the life
of the channel) and an old answer must not serve a new need. The No (D6) is what stops repeated questions. Only a key a
consent could still widen may ask (D2).
**Rejected: the application's id and params** - several dialogs for one need, and text that can imitate another
application.

### D6. The No is the user's own call, kept in Redis with a TTL
`POST /v1/consent/{id}` with `{"resourceDecline": true}` and the user's token, next to the Allow; a Redis key per
(user, application) expires after `applications.resourceConsentDeclinePeriod`. A consent deletes it.
**Rejected: the time of the No in the consent record** - a short-lived state in the durable record, shown in the list
of consents, a blob write per No.
**Rejected: the No read from the chat's `denied` report** - any key of the user can report, so it is not the user's
decision.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| A key's refused read, write or listing that a consent would fix | plain `403` | coded `403` with `applications` | Consent asked during the call |
| A key of a call with a client channel | no channel | the root request's channel | The root call's client channel |
| `interact` `resource/consent` with a key | forwarded as sent, to the header's channel | to the key's channel, id and params set by Core | Asking through the client channel |
| The star of an application with a list, not covered at issue | none for the whole call | decided on each request | A star no administrator covers is decided on use |
| A star the user's consent covers | baked at issue (record and creation time re-read; call right only at issue) | decided on each request: a lost call right or a narrowed list reaches the next request; a `star_use` audit line per request | A star no administrator covers is decided on use |
| Audit | — | `resource_dependency_consent_required` with `resource` for a refusal during the call; `resource_dependency_consent_asked` (`ASKED`, `DENIED`) | Asking through the client channel |

## Effect per request

| Path | Today | After |
|---|---|---|
| A key's access that succeeds | as today | as today |
| A key's refusal that may ask | the star's read (once per request) | plus: the decline key (1 Redis read), the user's reach (the initiator rules), the call right (a stored alias or application read when not cached) |
| A key of an application with a list, star not covered | no star read | the pending star's record read, once per request, only on a resource it could add to |
| Issuing a key | as today | one header read |

Measured with a spy on `ResourceService` and Redis `INFO commandstats` around one warmed request (a user's application
declaring the star reads the user's file): a refusal that asks costs 9 Redis commands against 5 for one that does not;
the difference is the application read (`hmget`) and the decline key (`exists`). A refusal of a key without a channel
returns before any read. The pending star of an application with a list adds its record read (one `hmget`), once per
request; a successful read with a covered star is unchanged (5 commands). A star the user's consent covers, now
decided on use, also checks the call right on each request: no extra command for a direct call, one `hmget` (the
alias) for a call through a stored alias (5 → 6).

## Risks / Trade-offs

- A key of a user's call can ask through the user's channel: any application the user calls can show a question. The
  dialog shows who asks from Core's data, and a No stops it for the period.
- A Core release before this one ignores the channel field and `resourceDecline` is unknown there: during a rolling
  upgrade an old pod answers the plain `403`.
- The coded refusal tells the application, before any consent, that the user holds the right: an application can probe
  public folders, review copies and public content and learn the user's org-unit roles, review or administrator
  status (never the data). In the user's own bucket the owner holds every right, so nothing is learnt there. Accepted:
  a No turns the refusal plain again.
- The No lives only in Redis: every pod sees it, and a Redis loss forgets it, so the user is asked again.

## Migration Plan

None.

## Code map

- Refusal: `AccessControlBaseController.java:handle`, `ComplexResourceMetadataController.java:handle`;
  `ResourceConsentRequiredException.java` (body, `applications`).
- Star: `AccessService.java:getStarAccess`, `filterStarCandidates`, `resolveStarRights`, `lookupInitiatorPermissions`;
  `ResourceDependencyValidator.java:starRightsOn`, `firstStar`, `requestsOf`;
  `UserResourceConsentService.java:findPendingStar`, `coversCall`, `readForInitiator`;
  `DeploymentService.java:findAlias`, `mayInitiatorCall`.
- Pending star at issue: `ResolveResourceDependenciesFn.java:apply`, `resolveCovered`; `ApiKeyData.java:pendingStar`.
- Channel: `ApiKeyData.java:initFromContext` (root/child pattern of `traceId`), `Proxy.java:HEADER_CLIENT_CHANNEL_ID`;
  `ClientChannelController.java:interact`, `getRequestIdPrefix`; `ClientChannelService.java:interact`, `ask`, `report`.
- No: `ConsentController.java:acceptConsent`, `isUser`; `AcceptConsentRequest.java`; TTL pattern
  `ClientChannelService.java:createChannel` (RBucket + expire), `ApiKeyStore.java:assignPerRequestApiKey`.
- Settings: `aidial.settings.json` `applications`; `AiDial.java` (where the `applications` settings are read).
- Audit: `ResourceDependencyAuditLog.java:consentRequired`, `userConsent`.
