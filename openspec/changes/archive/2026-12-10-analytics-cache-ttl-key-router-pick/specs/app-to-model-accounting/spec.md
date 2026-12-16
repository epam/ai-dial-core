## ADDED Requirements

### Requirement: Cache writes per TTL in the analytics row
When the usage of a `Model` pass that answered 200 splits its cache writes by TTL (Anthropic Messages
`usage.cache_creation`, native or in `custom_fields.upstream_usage`), the row SHALL carry
`token_usage.prompt_tokens_details.cache_write_tokens_by_ttl`, an object of TTL to tokens, after `cache_write_tokens`.
It SHALL be the split pricing applies to `cacheWrite`: longest TTL first, each bucket cut to what is left of
`cache_write_tokens`, empty buckets left out.

#### Scenario: Two TTLs
- **WHEN** a Messages call to model `m` answers 200 with `usage` `{"input_tokens": 10, "output_tokens": 5,
  "cache_creation_input_tokens": 500, "cache_creation": {"ephemeral_5m_input_tokens": 200,
  "ephemeral_1h_input_tokens": 300}}`
- **THEN** the row has `token_usage.prompt_tokens_details` `{"cached_tokens": 0, "cache_write_tokens": 500,
  "cache_write_tokens_by_ttl": {"1h": 300, "5m": 200}}`

#### Scenario: Streamed call
- **WHEN** a streamed Messages call to model `m` reports `cache_creation_input_tokens: 200` and
  `cache_creation: {"ephemeral_5m_input_tokens": 200}` in `message_start`
- **THEN** the row has `cache_write_tokens_by_ttl` `{"5m": 200}`

#### Scenario: Buckets above the total
- **WHEN** a Messages call reports `cache_creation_input_tokens: 400` and `cache_creation` with
  `ephemeral_1h_input_tokens: 300` and `ephemeral_5m_input_tokens: 300`
- **THEN** the row has `cache_write_tokens_by_ttl` `{"1h": 300, "5m": 100}`

#### Scenario: Model without pricing
- **WHEN** model `m` has no `pricing` and a Messages call to it reports `cache_creation_input_tokens: 200` and
  `cache_creation: {"ephemeral_1h_input_tokens": 200}`
- **THEN** the row has `cache_write_tokens_by_ttl` `{"1h": 200}`

#### Scenario: No split reported
- **WHEN** a chat completion to model `m` answers 200 with `usage.prompt_tokens_details` `{"cached_tokens": 0,
  "cache_write_tokens": 100}` and no `custom_fields.upstream_usage`
- **THEN** the row has `cache_write_tokens: 100` and no `cache_write_tokens_by_ttl`

### Requirement: Cache writes per TTL stay out of the client's statistics
A client's `statistics.usage_per_model` SHALL carry no `cache_write_tokens_by_ttl`.

#### Scenario: Not in the client's statistics
- **WHEN** application `app` calls model `m` with a Messages request that reports `cache_creation` with
  `ephemeral_5m_input_tokens: 200`, and `app` answers the client
- **THEN** the client's `statistics.usage_per_model` entry for `m` has no `cache_write_tokens_by_ttl`
