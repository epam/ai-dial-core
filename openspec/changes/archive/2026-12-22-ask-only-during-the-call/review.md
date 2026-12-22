## What shipped

Nothing is refused before the start: a `required` star that nothing covers is decided on use, and an ungranted explicit
entry is left out of the key. The coded `403` `resource_consent_required` appears only on a single-resource Resource API
refusal that a star consent can fix; chat completions, Responses, Messages, MCP and the deployment routes carry no
consent code. The old `required` input is ignored for every JSON value type and omitted from model, write and status
output, including an MCP application with `forwardPerRequestKey` false. The chain walk on the call is gone; the chain
status stays in the consent document. Legacy delegated links with `required: true` grant exact-target `read` by holder
authority. Config-file link checks and validated uniqueness checks are unchanged. Raw backup paths are unchanged.
Operator docs and OpenAPI no longer mention the flag; `covered` is described as coverage, not guaranteed access.

## Verification

Config and server compilation and Checkstyle passed. `ResourceDependencyTest` and the targeted server classes passed
on the current head, including the authored `IgnoredRequiredPropertyApiTest`, `IgnoredRequiredPropertyCallApiTest`,
`DelegatedLinkWithRequiredApiTest`, `DuringCallConsentSecurityApiTest` and `SubjectLessReadApiTest`. Two negative
controls failed as intended (the no-subject guards, the first-migration comparison). OpenAPI generation, lint and diff
passed on the current head. Strict OpenSpec validation passed. No full-suite run.
Per-class counts and limits are in verification.md.

## Drift from design.md

None.

## Not done

Optional permutations and a legacy-specific backup test. The risks in design "Risks" remain separate, unfixed and not
declared safe. Full-suite CI for the published head is pending. Release notes are waived.
