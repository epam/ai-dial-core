## ADDED Requirements

### Requirement: Rates in the analytics row
When Core prices a `Model` pass's call per token (`pricing.unit` `token`) at a positive cost, the row SHALL carry
`token_usage.rates` right after `deployment_price`: the rate per token the price applied to each kind of token, as JSON
numbers in plain notation. Its members are `prompt` (prompt tokens with no cache read or write), `completion`,
`cache_read`, `cache_write` (cache writes no TTL bucket covers) and `cache_write_by_ttl` (TTL to rate).

#### Scenario: Above a prompt-tokens threshold
- **WHEN** model `m` has `pricing` `{"unit": "token", "prompt": {"test": {"field": "promptTokens", "operator": ">",
  "value": 200000}, "ifTrue": "0.000006", "ifFalse": "0.000003"}, "completion": {"test": {"field": "promptTokens",
  "operator": ">", "value": 200000}, "ifTrue": "0.0000225", "ifFalse": "0.000015"}, "cacheRead": "0.0000003"}` and a
  chat completion to `m` answers 200 with `usage` `{"prompt_tokens": 250000, "completion_tokens": 1000,
  "total_tokens": 251000}`
- **THEN** the row has `token_usage.deployment_price` `1.5225`, followed by `rates` `{"prompt": 0.000006,
  "completion": 0.0000225, "cache_read": 0.0000003}`

#### Scenario: Below the threshold
- **WHEN** a chat completion to model `m` above answers 200 with `usage` `{"prompt_tokens": 1000,
  "completion_tokens": 100, "total_tokens": 1100}`
- **THEN** the row has `token_usage.deployment_price` `0.0045` and `rates` `{"prompt": 0.000003, "completion":
  0.000015, "cache_read": 0.0000003}`

#### Scenario: Cache writes per TTL
- **WHEN** model `c` has `pricing` `{"unit": "token", "prompt": "0.000003", "completion": "0.000015", "cacheRead":
  "0.0000003", "cacheWrite": {"test": {"field": "ttl", "operator": "==", "value": "1h"}, "ifTrue": "0.000006",
  "ifFalse": "0.00000375"}}` and a Messages call to `c` answers 200 with `usage` `{"input_tokens": 10,
  "output_tokens": 5, "cache_creation_input_tokens": 500, "cache_creation": {"ephemeral_5m_input_tokens": 200,
  "ephemeral_1h_input_tokens": 300}}`
- **THEN** the row has `rates` `{"prompt": 0.000003, "completion": 0.000015, "cache_read": 0.0000003,
  "cache_write_by_ttl": {"1h": 0.000006, "5m": 0.00000375}}`

#### Scenario: Cache writes no bucket covers
- **WHEN** a Messages call to model `c` above answers 200 with `usage` reporting `cache_creation_input_tokens: 400`
  and `cache_creation` `{"ephemeral_1h_input_tokens": 300}`
- **THEN** the row has `rates.cache_write_by_ttl` `{"1h": 0.000006}` and `rates.cache_write` `0.00000375`

#### Scenario: Background job
- **WHEN** a background Responses job on model `m` above ends with `usage` `{"input_tokens": 1000,
  "output_tokens": 100, "total_tokens": 1100}`
- **THEN** the row Core writes when the job ends has `rates` `{"prompt": 0.000003, "completion": 0.000015,
  "cache_read": 0.0000003}`

### Requirement: Which rates the row carries
`rates.prompt`, `rates.completion` and `rates.cache_read` SHALL be present whenever the pricing has a rate for them,
even for zero tokens. `rates.cache_write` and `rates.cache_write_by_ttl` SHALL be present only for tokens they priced.
Each rate SHALL be the one in effect: a cache rate is the prompt rate when `cacheRead` or `cacheWrite` is unset, or when
its decision tree ends at a branch left out.

#### Scenario: Cache rates default to the prompt rate
- **WHEN** model `m2` has `pricing` `{"unit": "token", "prompt": "0.000001", "completion": "0.000002"}` and a chat
  completion to `m2` answers 200 with `usage` `{"prompt_tokens": 100, "completion_tokens": 10, "total_tokens": 110,
  "prompt_tokens_details": {"cached_tokens": 40, "cache_write_tokens": 20}}`
- **THEN** the row has `token_usage.deployment_price` `0.00012` and `rates` `{"prompt": 0.000001, "completion":
  0.000002, "cache_read": 0.000001, "cache_write": 0.000001}`

#### Scenario: Cache-read tree without the branch taken
- **WHEN** model `m4` has `pricing` `{"unit": "token", "prompt": "0.000003", "cacheRead": {"test": {"field":
  "promptTokens", "operator": ">", "value": 200000}, "ifTrue": "0.0000006"}}` and a chat completion to `m4` answers 200
  with `usage` `{"prompt_tokens": 1000, "completion_tokens": 100, "total_tokens": 1100}`
- **THEN** the row has `rates` `{"prompt": 0.000003, "cache_read": 0.000003}`

#### Scenario: Every cache write in a TTL bucket
- **WHEN** the Messages call of scenario "Cache writes per TTL" answers
- **THEN** its `rates` has no `cache_write`

### Requirement: No rates without Core's price per token
A row that Core did not price per token at a positive cost SHALL carry no `token_usage.rates`: the row of a model
without `pricing`, of a model priced per character, of a call whose cost is zero, and of an application, alias or
router. `rates` in an upstream's `usage` SHALL be ignored. A client's `statistics.usage_per_model` SHALL carry no
`rates`.

#### Scenario: Model without pricing
- **WHEN** model `m3` has no `pricing` and a chat completion to `m3` answers 200 with `usage` `{"prompt_tokens": 10,
  "completion_tokens": 5, "total_tokens": 15}`
- **THEN** the row has no `token_usage.rates`

#### Scenario: Upstream reports a cost and rates
- **WHEN** a chat completion to model `m3` above answers 200 with `usage` `{"prompt_tokens": 10, "completion_tokens": 5,
  "total_tokens": 15, "cost": 0.5, "rates": {"prompt": 9}}`
- **THEN** the row has `token_usage.deployment_price` `0.5` and no `token_usage.rates`

#### Scenario: Zero cost
- **WHEN** a chat completion to model `m2` above answers 200 with `usage` `{"prompt_tokens": 0, "completion_tokens": 0,
  "total_tokens": 0}`
- **THEN** the row has no `token_usage.deployment_price` and no `token_usage.rates`

#### Scenario: Model priced per character
- **WHEN** model `pc` has `pricing` `{"unit": "char_without_whitespace", "prompt": "0.0001", "completion": "0.0002"}`
  and a chat completion to `pc` answers 200
- **THEN** the row has `token_usage.deployment_price` and no `token_usage.rates`

#### Scenario: Application row and the client's statistics
- **WHEN** application `app` calls model `m` above with a chat completion whose `usage` is `{"prompt_tokens": 1000,
  "completion_tokens": 100, "total_tokens": 1100}`, and `app` answers the client
- **THEN** the `m` row has `rates`, the `app` row has `token_usage.price` `0.0045` and no `rates`, and the client's
  `statistics.usage_per_model` entry for `m` has no `rates`
