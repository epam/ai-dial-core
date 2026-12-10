# Review

Pre-review before the PR: three independent streams (DmytroZaichenkoDev and astsiapanay style, `/code-review high`),
merged in notes. Fixed: asking only for a key whose star is decided on use (an administrator's or a baked cover would not
see the consent); a fixed-id question republished while unanswered, an answer never reused; questions only from an
application's key that could ask; one askable check per listing; cheap checks first; one place for the asker conditions
and the id to consent to; audit `resource` on a refusal during the call and `resource_dependency_consent_asked` (removed later in 808e85eb5); the
interact header not required in OpenAPI; a decline period of 0 or less refused at start (removed later in 808e85eb5); the No cleared before a
decision; tests without sleeps or timeouts; access-level assertions instead of key-field ones.

Kept, with the reason: a failure of the askable check propagates as any rule read does (no swallow; reversed in review: it is logged and the refusal stays plain); the refusal body
turns JSON only where a consent fixes it; the decision path of `BaseDeploymentPostController` keeps its per-route
rendering.

Verification: checkstyle; the touched test classes; mutation checks of the pending requirement, the republish and the
application check; `validate --all --strict`.

Review of #2468 (astsiapanay, changes requested): the client channel must stay generic — the application asks with the
header it received and Core only relays. Removed: the channel field of the key, the Core-written question (id, params,
who may ask), and the No in Core (API, Redis store, setting); the No is the client's. Kept: the coded refusal (without
the channel and No conditions), every star no administrator covers decided on use, the audit of the refusal.
