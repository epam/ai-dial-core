## ADDED Requirements

### Requirement: Upstream endpoint of a decision API request
For a decision API request to a `Model` with `upstreams`, Core SHALL send as `X-UPSTREAM-ENDPOINT` the `endpoint` of the
chosen upstream's `interfaces.<type>` entry, else its `baseUrl` (one trailing slash removed) plus the API's path:
`/v1/decisions`, `/v1beta/decisions` or `/v1/systemone`. An upstream with no entry for the type SHALL get none, whatever
its `endpoint` and `responsesEndpoint` say.

#### Scenario: Base url completes the entry
- **WHEN** a model serving `openaiDecisions` has one upstream `{id: az, baseUrl: https://res.openai.azure.com/openai/,
  interfaces: {"openaiDecisions": {}}}`
- **THEN** the origin request carries `X-UPSTREAM-ENDPOINT: https://res.openai.azure.com/openai/v1/decisions`

#### Scenario: Gemini upstream
- **WHEN** a model serving `geminiDecisions` has one upstream `{id: google, baseUrl: https://generativelanguage.googleapis.com,
  key: google-key, interfaces: {"geminiDecisions": {}}}`
- **THEN** the origin request carries `X-UPSTREAM-ENDPOINT: https://generativelanguage.googleapis.com/v1beta/decisions` and
  `X-UPSTREAM-KEY: google-key`

#### Scenario: TypeSafe System One on Microsoft Foundry
- **WHEN** a model serving `typesafeSystemOne` has one upstream `{id: foundry, baseUrl:
  https://my-resource.services.ai.azure.com/providers/microsoft, interfaces: {"typesafeSystemOne": {}}}`
- **THEN** the origin request carries `X-UPSTREAM-ENDPOINT: https://my-resource.services.ai.azure.com/providers/microsoft/v1/systemone`

#### Scenario: Entry endpoint wins
- **WHEN** the `openaiDecisions` entry is `{"endpoint": "https://other/decide"}`
- **THEN** the origin request carries `X-UPSTREAM-ENDPOINT: https://other/decide`

#### Scenario: Legacy fields serve nothing
- **WHEN** a model's upstream declares `endpoint` and `responsesEndpoint` and the model declares
  `interfaces.openaiDecisions`
- **THEN** a Decisions request carries no `X-UPSTREAM-ENDPOINT`

### Requirement: Upstream credentials of a decision API request
For a decision API request Core SHALL send as `X-UPSTREAM-KEY` and `X-UPSTREAM-EXTRA-DATA` those of the chosen upstream's
`interfaces.<type>` entry, each falling back to the upstream's own value when the entry declares none, as it does for
every other interface.

#### Scenario: Entry key overrides, extra data inherited
- **WHEN** an upstream has `key: k1`, `extraData: {"a": 1}` and `interfaces.openaiDecisions: {"key": "k2"}`
- **THEN** the origin request carries `X-UPSTREAM-KEY: k2` and `X-UPSTREAM-EXTRA-DATA` with `{"a": 1}`

#### Scenario: Upstream key inherited
- **WHEN** the entry is `{}`
- **THEN** the origin request carries `X-UPSTREAM-KEY: k1`
