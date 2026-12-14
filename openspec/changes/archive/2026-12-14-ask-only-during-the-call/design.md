# Design

## Context

#2454 refuses the user's own call before the start when a `required` star of the called application, or of an
application it declares in `dependencies`, is not covered and a consent would fix it: `403 resource_consent_required`
on chat completions, Responses, Messages, MCP and the deployment routes, after a walk of the declared chain on each
call. #2468 adds the second way: during the call an application whose access a consent would fix gets the coded `403`
on the Resource API and asks the user through the client channel; Core relays the question and the answer. Chat sends
the channel id with every completion and already shows toolset and external-service sign-in through the channel.

## Decisions

### D1. One way to ask: the client channel during the call
A client handles one interruption, the one it already has for sign-in. The application, which knows when it needs the
data, asks; Core only relays (review of #2468).
**Rejected: keep both ways** - two client paths for one decision; Chat would build a completion-error path used by
nothing else.
**Rejected: Core asks over the channel before the start** - Core would write questions and hold the call open, which
the review of #2468 ruled out; a client without a channel would still need the `403`.

### D2. No `required` on the star
The star of a user's call is decided on use, at every hop, so a consent given during the call always reaches the key;
a refusal before the start would only bring the second way back. A write of an application whose star has `required` is
answered `400`, so the flag cannot promise what Core does not do. Where it is still stored, in a
config-file application (whose shape is not checked on load) or a record written before, it is ignored: the call goes on
for every initiator, and the status shows no `required` on the star.
**Rejected: accept and ignore on a write** - a flag that can be set and does nothing.
**Rejected: keep the plain `403` before the start for an API key or a token without a user id** - a second meaning of
the flag for one kind of caller; the application handles a refusal of the data anyway.

### D3. The chain's status stays in the consent document
`dependencyResourceConsentStatus` costs nothing on the call and is the only way to consent in advance for a call where
nobody can be asked (a scheduled task). The walk on each call goes: it was the main cost #2454 added to every user's
call of an application with `dependencies`, including applications that use no new feature.

### D4. The coded refusal only on the Resource API
Without the refusal before the start, nothing on the deployment, MCP and Messages routes answers the code, so their
error writers and the Messages shape go. The OpenAI-shaped body stays for the Resource API.

## Differences from today

| What | Today (#2454 + #2468) | After |
|---|---|---|
| User's call, `required` star not covered, a consent would fix it | `403 resource_consent_required` before the start | the call goes on; the star is decided on use and the application may ask |
| User's call, `required` star of a declared dependency | same, naming the dependency | the call goes on; the dependency asks when it needs the data |
| API key or token without a user id, `required` star not covered | plain `403` | the call goes on; the star gives nothing |
| Write of an application whose star has `required` | saved | `400` |
| `required` on the star in `resourceConsentStatus` | `true` | absent |
| Chain walk on each user's call of an application with `dependencies` | yes | no |
| `dependencyResourceConsentStatus` in `GET /v1/consent/{id}` | yes | yes |
| Coded refusal on a key's single-resource access | yes | yes |

## Effect per request

A user's call of an application with `dependencies` no longer walks the chain (per node: a deployment lookup, and for a
stored dependency an access check and a read). Nothing is added.

## Risks / Trade-offs

- A star marked `required` in a config file no longer stops a call that lacks it; a stored application with such a star
  cannot be saved again until the flag is removed (only test environments: #2446 is not released).
- A `required` star no longer stops a user's call that lacks it: an application that needs the data must handle the
  refusal (ask, or answer without the data). Its key never gets more than before.
- A called application can ask only if its caller passes the channel header on; before, the root's chain was asked
  about at once.

## Migration Plan

None. #2454 is not released.
