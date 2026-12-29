# spend-limit-reporting Specification Delta

## ADDED Requirements

### Requirement: Cap refusal in the client's format
On the Messages and Responses routes, in `enforce` mode, a call refused for a used-up standalone cap, or whose payer is
used up by an attached cap, SHALL be answered with the route's spend-cap 429 as an exhausted budget is: `billing_error`
on Messages, `usage_limit_reached` on Responses. It SHALL name the window and reset of the cap that is used up, and win
over a token or request limit. A cap SHALL NOT be reported in a successful answer's headers.

#### Scenario: Standalone cap on Messages
- **WHEN** a used-up standalone day cap applies to a caller who sends a Messages request
- **THEN** Core answers `429` without calling the upstream, with `error.type` `billing_error`,
  `anthropic-ratelimit-unified-overage-period: daily` and a `retry-after` that counts down to the day reset

#### Scenario: Attached cap on Responses
- **WHEN** a caller's only budget is used up by an attached month cap and the caller sends a Responses request
- **THEN** Core answers `429` with `error.type` `usage_limit_reached` and `error.limit_window_minutes` `43200`

#### Scenario: Cap with room
- **WHEN** a standalone cap has room and the budget is at 82% of its day amount
- **THEN** the headers of a successful answer report the budget only
