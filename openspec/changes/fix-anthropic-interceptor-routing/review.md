## What shipped
Anthropic callbacks match both target and ordered chain; mismatches start the route's own chain.
Targets are stored decoded; only pass-through Anthropic interceptor entries with a configured URL run.
The Anthropic interceptor hop forwards the client's `Authorization` only with `forwardAuthToken`.
The spec states that the other routes skip an Anthropic interceptor without their URL, Responses included.
The interceptor docs, the Messages 402 OpenAPI text and the follow-up spec delta describe these rules.

## Verification
Checkstyle main/test passed. `MessagesInterceptorApiTest`, `MessagesApiTest`, `RouterDecisionApiTest`
and `DeploymentServiceTest` passed; touched classes were checked again after test-name corrections.
OpenSpec change validation and full strict validation passed. `git diff --check` passed.

## Drift from design.md
None.

## Not done
Repeated interception across translation and chat callbacks remains, documented. `Authorization` on the chat
completions and Responses interceptor hops is a separate change. Configuration rejection and archive are not performed.
