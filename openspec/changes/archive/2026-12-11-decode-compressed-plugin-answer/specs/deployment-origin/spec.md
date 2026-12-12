# Spec Delta

## ADDED Requirements

### Requirement: Embedded origin answer encoding
Core SHALL decode a plugin's answer whose one `Content-Encoding` value is `gzip`, `x-gzip`, `deflate`, `x-deflate`
(zlib or raw deflate) or `snappy`, in any case, and read it without `Content-Encoding` and `Content-Length`, under
every requirement of this capability. A gzip or deflate body cut short or followed by more data, such as a second
gzip member, and a snappy body cut within a data frame SHALL fail as a broken body. Any other encoding SHALL be relayed as is.

#### Scenario: Compressed streamed answer from a plugin
- **WHEN** the `test-origin` plugin serving model `m` answers a streamed chat completion `200` gzip-compressed, with
  `Content-Encoding: gzip`, two content events and a last event with `usage.total_tokens: 15`, to a client that sends
  no `Accept-Encoding`
- **THEN** the client gets the events uncompressed and without `Content-Encoding`, and the caller's token limit record
  for `m` grows by `15`, as `GET /v1/deployments/m/limits` reports in `minuteTokenStats.used`

#### Scenario: Compressed answer from a plugin
- **WHEN** the plugin serving model `m` answers a chat completion `200` with `Content-Encoding: deflate`, a
  zlib-compressed JSON body with `usage.total_tokens: 15`, to a client that sends no `Accept-Encoding`
- **THEN** the client gets the JSON body uncompressed, and the caller's token limit record for `m` grows by `15`

#### Scenario: Encoding Core does not decode
- **WHEN** the plugin serving model `m` answers a chat completion `200` with `Content-Encoding: br`
- **THEN** the client gets `Content-Encoding: br` and the body bytes the plugin sent

#### Scenario: Compressed stream cut short
- **WHEN** the plugin serving model `m` answers a streamed chat completion `200` with `Content-Encoding: gzip`, and
  its body ends before the end of the gzip stream
- **THEN** the client's response ends without the end of its chunked body, and the plugin's answer is cancelled

#### Scenario: Second gzip member
- **WHEN** the plugin serving model `m` answers a streamed chat completion `200` with `Content-Encoding: gzip`, and its
  body is two whole gzip streams one after the other
- **THEN** the client's response ends without the end of its chunked body, and the plugin's answer is cancelled
