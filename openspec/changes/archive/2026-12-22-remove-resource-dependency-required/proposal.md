## Why

An application needs to handle a resource refusal during its call and ask for consent when that can give it access.
Stopping the call before the application starts prevents it from doing so.

## What changes

- Remove the `required` field and its effect from resource dependencies, including delegated links and routers.
- Keep old inputs and stored records readable; discard the field on model serialization and API output.
- Preserve raw system-export/import payloads and existing config-file application duplicate-id runtime behavior;
  retain duplicate-id rejection on validated writes and router config validation. No migration or new hardening.
- Keep access checks, explicit grants, star consent and the existing coded refusal during the call.

## Scope and impact

- Capabilities: `resource-dependencies`, `router-deployment`.
- Covers direct/nested declared-folder reads and project-file reads outside/without the list, as the delta scenarios describe; project files use `/files/`.
- Part of EPIC #1930.
- The application and client interaction that asks the user stays outside Core and outside this change.
- Supersedes: `ask-only-during-the-call` D2; the explicit-entry refusal in earlier resource-dependency changes.
