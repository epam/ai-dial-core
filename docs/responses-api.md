# Stored Responses

DIAL Core stores a record for a Responses API answer when the create request has `store` absent or `true`. A client
reads, cancels or deletes the answer later with `/openai/v1/responses/{response_id}`.

## Response id

The id Core hands out is `dialenc_<payload>`. The payload is the unpadded base64url of the JSON object
`{"u":<upstream id>,"o":<origin response id>,"d":<deployment name>}`:

- `u` is the `id` of the configured upstream that served the create request, so an item operation goes to the same
  upstream. Only a model with configured `upstreams` gets `u`: any other deployment (an application, a toolset, a model
  with only `endpoint`) has one upstream made from its endpoint, and the id does not carry that address. When the
  deployment no longer has configured upstreams, an item operation ignores `u`;
- `n` takes the place of `u` in an id without it: 32 random hex digits, so each create on such a deployment gets an id
  of its own, and no create fails because its origin gave an id that another response already has;
- `o` is the response id the origin gave, which Core sends to the origin on an item operation;
- `d` is the deployment that served the create request.

Treat the id as opaque. An interceptor may hand out an id of its own (see "Interceptors"), so Core looks up the
metadata of any id made of `A-Z`, `a-z`, `0-9`, `.`, `_`, `~`, `=` and `-`, other than `.` and `..`, and builds no
storage path from any other id. An id without metadata, an id from before the upgrade (`dial_<deployment>_<uuid>`)
among them, answers `404` and calls no interceptor and no origin.
A `store: false` create returns an id of the same form, but no record is written, so a later item operation answers
`404`.

## Metadata record

A stored response has the blob `response_metadata/<response id>/metadata.json`:

```json
{
  "deploymentName": "model-1",
  "initiatorBucket": "Users/user-1/"
}
```

- `deploymentName` is the deployment that served the create request.
- `initiatorBucket` is the caller: `Users/<sub>/` for a JWT user or `Keys/<project>/` for an API key.
- The optional `router` holds the router or alias name that a stored answer shows in its `model` when it is read back.

Core writes the record once and never replaces it, so a caller cannot take over the owner record of another response.
An id without `u` has a random part, so it never has a record yet. An id with `u` comes from a model with configured
upstreams: when its origin answers two stored creates with the same response id, the second create fails.

## Access checks and item operations

GET, cancel and delete decode the id, read the record and compare `initiatorBucket` with the caller **before** they
invoke an interceptor or the origin. The same check applies when an interceptor calls Core back with its per-request key.
A different caller gets `403` (`Access denied`); an id without a record gets `404`. A deployment that was removed answers
`400` for the upstream and `503` when it no longer serves the Responses API.

Item operations keep the DIAL id through the interceptor chain. The origin receives its own response id on the recorded
upstream. A successful origin delete removes the record; a refused delete keeps it. Core refuses to delete a response
while its background job exists.

## Interceptors

On a stored create through interceptors, the client gets the id the first interceptor hands out, which may be its own
rather than one of Core. Core writes the record of that id as for any other response, with the deployment the client
called as `deploymentName`, before the answer ends, and for a stream before the first event that names the response
reaches the client. When the id already has a record of the same owner and deployment, as when the interceptor relays
the id of the hop behind it, Core keeps that record. When the id has the record of another owner or deployment, cannot
name a record, or the write fails, Core drops the client's connection before the answer ends.

An item operation on such an id reads its record and checks the owner before the first interceptor is called; the
interceptor gets the id the client sent. The id that finally reaches the deployment must be one of Core: an
interceptor's own id answers `404` there. When an interceptor answers a delete with `200`, Core deletes the record of
the id it sent to that interceptor, since an interceptor that maps ids calls back with another one.

## Background jobs

A background job keeps the initiator bucket and the deployment name in its own record, so its poller reads no response
metadata. A job whose create used `store: false` has no response record: its poll answers `404`, and Core gives the job
up and finishes it without usage.

## Expiry

A record expires 30 days after its creation time, or its last-modified time when the storage gives no creation time.
Housekeeping runs every 24 hours, after a random delay of up to four hours, and lists `response_metadata` recursively,
which covers every deployment, custom applications included.

## Upgrade

Core no longer reads `response_mappings`. After the upgrade a response created before it cannot be retrieved, cancelled
or deleted, and a background job left from before is given up on its first poll. Let background jobs finish before the
upgrade. The `response_mappings` bucket stays in storage untouched and can be deleted by the operator. Responses created
by the new Core cannot be read by the earlier one, so roll back only when those responses may be lost.
