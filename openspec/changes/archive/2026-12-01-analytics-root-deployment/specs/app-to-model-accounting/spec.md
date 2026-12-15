## ADDED Requirements

### Requirement: Root deployment in the key
Every key Core mints SHALL carry `rootDeployment`. On a root request it SHALL be the deployment or route the client
called: the router after a router's decision, and never an interceptor Core forwards to. On a child request it SHALL be
the incoming key's value. A key without a root SHALL leave the field out.

#### Scenario: Root key
- **WHEN** a client calls `POST /openai/deployments/app/chat/completions`
- **THEN** the key Core sends to `app`'s origin has `rootDeployment: "app"`

#### Scenario: Root key after a decision
- **WHEN** a user calls router `r1` and its decision chooses `gpt-4`
- **THEN** the key Core sends to `gpt-4` has `rootDeployment: "r1"`

#### Scenario: Child key
- **WHEN** `app` calls `POST /openai/deployments/gpt-4/chat/completions` with a key whose `rootDeployment` is `app`
- **THEN** the key Core sends to `gpt-4`'s origin has `rootDeployment: "app"`

#### Scenario: Interceptor key
- **WHEN** the config declares `globalInterceptors: ["i1"]` and a client calls model `m`
- **THEN** the key Core sends to `i1` has `rootDeployment: "m"`
