## What shipped
Anthropic callbacks match both target and ordered chain; mismatches start the route's own chain.
Targets are stored decoded; only pass-through Anthropic interceptor entries with a configured URL run.
The interceptor docs and follow-up spec delta describe these rules.

## Verification
Checkstyle main/test passed. `MessagesInterceptorApiTest`, `MessagesApiTest`, `RouterDecisionApiTest`
and `DeploymentServiceTest` passed; touched classes were checked again after test-name corrections.
OpenSpec change validation and full strict validation passed. `git diff --check` passed.

## Drift from design.md
None.

## Not done
Other-API skip policy, repeated interception across translation and chat callbacks remain unchanged.
Configuration rejection and archive are not performed.
