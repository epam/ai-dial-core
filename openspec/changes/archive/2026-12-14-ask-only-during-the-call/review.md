# Review

Pre-review before the PR: three independent streams (DmytroZaichenkoDev and astsiapanay style, `/code-review high`),
merged in notes. Fixed: the route test of the required star runs against an open upstream on chat completions, Responses,
Messages and MCP and asserts the call and the upstream hit; the user's call, the declared dependency and the explicit
`required` entry tests read a file with the key and assert the coded `403` naming the application; the write-time shape
names config apply, validate and file migrate (the entity is FAILED), with a test for each; a stored application whose star
has `required` is covered end to end (a resubmitted list is `400`, a write without the list keeps the flag); unused
imports; `ProxyContext.isChainContinuation` has one overload; `ResourceConsentRequiredException` lost its unused reason and
second constructor; the `required` javadoc and OpenAPI say it is not allowed on the star; dead mocks and stubs of the
resolution test; a redundant null and empty check in the resolution; duplicate comments; the walk sentence in the docs; the
fixture of unused entries.

Kept, with the reason: `required` on the star is ignored everywhere, an MCP application with `forwardPerRequestKey` false
included (one meaning of the flag for every caller); a second `required` star in a config file is ignored for the same
reason; a stored application with a `required` star answers `400` on a resubmitted list (the previous change is not
released, so no stored record exists outside tests; the fix is to remove `required` from the star, and the administrator's
approval stays, as `Consent.toResourceEntries` carries no `required`); `DependencyChainWalker` stays, a unit-tested
utility; `resolveMcp` and `coverOf` with one caller are outside this diff.

Verification: checkstyle; the touched test classes; `validate --all --strict`.
