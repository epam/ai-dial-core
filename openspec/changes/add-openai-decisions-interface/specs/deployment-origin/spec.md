# Spec Delta

## ADDED Requirements

### Requirement: Upstream endpoint of a Decisions request
For a Decisions request to a `Model` with `upstreams`, Core SHALL send as `X-UPSTREAM-ENDPOINT` the `endpoint` of the
chosen upstream's `interfaces.openaiDecisions` entry, else the upstream's `baseUrl` with one trailing slash removed plus
`/v1/decisions`, with no `/openai` segment. An upstream with no `openaiDecisions` entry SHALL get no
`X-UPSTREAM-ENDPOINT`, whatever its `endpoint` and `responsesEndpoint` say.

#### Scenario: Base url completes the entry
- **WHEN** a model has one upstream `{id: az, baseUrl: https://res.openai.azure.com/openai/, interfaces:
  {"openaiDecisions": {}}}`
- **THEN** the origin request carries `X-UPSTREAM-ENDPOINT: https://res.openai.azure.com/openai/v1/decisions`

#### Scenario: Entry endpoint wins
- **WHEN** the entry is `{"endpoint": "https://other/decide"}`
- **THEN** the origin request carries `X-UPSTREAM-ENDPOINT: https://other/decide`

#### Scenario: Legacy fields serve nothing
- **WHEN** a model's upstream declares `endpoint`, `responsesEndpoint` and `interfaces: {"openaiResponses": {}}` and the model
  declares `interfaces.openaiDecisions`
- **THEN** a Decisions request carries no `X-UPSTREAM-ENDPOINT`

### Requirement: Upstream credentials of a Decisions request
For a Decisions request Core SHALL send as `X-UPSTREAM-KEY` and `X-UPSTREAM-EXTRA-DATA` those of the chosen upstream's
`interfaces.openaiDecisions` entry, each falling back to the upstream's own value when the entry declares none, as it
does for every other interface.

#### Scenario: Entry key overrides, extra data inherited
- **WHEN** an upstream has `key: k1`, `extraData: {"a": 1}` and `interfaces.openaiDecisions: {"key": "k2"}`
- **THEN** the origin request carries `X-UPSTREAM-KEY: k2` and `X-UPSTREAM-EXTRA-DATA` with `{"a": 1}`

#### Scenario: Upstream key inherited
- **WHEN** the entry is `{}`
- **THEN** the origin request carries `X-UPSTREAM-KEY: k1`
