# analytics-log Specification Delta

## MODIFIED Requirements

### Requirement: Spending limits in the analytics row
When Core checks the limits of a JWT caller's call to a model, or of an API key caller's call to a model that budgets
check, it SHALL write, in that model's row, right after
`project`, a `spending_limits` object with `mode` (`off`, `shadow` or `enforce`). In `shadow` and `enforce` it SHALL
also carry `cost_object` (the effective cost object the call is charged to) and `outcome`: `paid` when a budget pays,
`no_budget` when the budget check refuses with a 403 code, or `exhausted` when the budget that would pay is used up.

#### Scenario: Enforce mode
- **WHEN** `spendingLimits.mode` is `enforce`, a caller whose token carries project `projA` has one budget, policy
  `projA-a1` assigned at `projA/a1`, and sends a Messages request to model `claude-spend`
- **THEN** the model's row has `spending_limits` with `mode` `enforce`, `cost_object` `projA` and `outcome` `paid`

#### Scenario: Shadow mode
- **WHEN** `spendingLimits.mode` is `shadow` and the same caller sends the same request
- **THEN** the model's row has `spending_limits` with `mode` `shadow`, `cost_object` `projA` and `outcome` `paid`

#### Scenario: Spending limits off
- **WHEN** `spendingLimits.mode` is `off` and a caller with a budget assignment calls the model
- **THEN** the row has `spending_limits` with `mode` `off` and no other key

#### Scenario: No budget in shadow mode
- **WHEN** `spendingLimits.mode` is `shadow` and a caller whose token has no project claim has no budget
- **THEN** the call succeeds and its row has `spending_limits` with `cost_object` `ORG` and `outcome` `no_budget`,
  while `project.id` is empty

#### Scenario: Indicated budget not covering in shadow mode
- **WHEN** `spendingLimits.mode` is `shadow` and a caller indicates a budget that does not cover the model they call
- **THEN** the call succeeds and its row has `spending_limits` with `outcome` `no_budget`

#### Scenario: Every budget used up in shadow mode
- **WHEN** `spendingLimits.mode` is `shadow` and the caller's only budget is used up
- **THEN** the call succeeds and its row has `spending_limits` with `outcome` `exhausted`

#### Scenario: Every budget used up in enforce mode
- **WHEN** `spendingLimits.mode` is `enforce` and the caller's only budget is used up
- **THEN** Core refuses the call with 429, and the model's row has `spending_limits` with `outcome` `exhausted`

#### Scenario: Key paid by its bound budget
- **WHEN** `spendingLimits.mode` is `enforce` and key `keys/platform/imf-app`, bound to policy `IMF/apps` in `IMF`,
  calls the model
- **THEN** the model's row has `spending_limits` with `cost_object` `IMF`, `outcome` `paid`, `policy` `IMF/apps` and
  `assignment` `IMF/key:imf-app`, and `cost_object` with `source` `key`

### Requirement: Rows without spending limits
Core SHALL NOT write `spending_limits` in the row of an API key caller whose call budgets do not check, of a pass
whose limits Core does not check, of a deployment that is not a model (including the router row of a decided
request), or that Core writes from a background Responses job's record when the job ends.

#### Scenario: API key caller
- **WHEN** `spendingLimits.mode` is `off` and an API key calls the model
- **THEN** the row has no `spending_limits`

#### Scenario: Application calling a model
- **WHEN** a caller with budget `projA/a1` calls application `app-chain`, which calls model `gpt-spend` with its
  per-request key
- **THEN** the model's row has `spending_limits` with `outcome` `paid` and `assignment` `projA/a1`, and the
  application's row has no `spending_limits`

#### Scenario: Router row
- **WHEN** the serving row of a decided request has `spending_limits` and Core builds the router's row from it
- **THEN** the router's row has no `spending_limits`

#### Scenario: Candidate after a failed model
- **WHEN** a token caller's decided request goes to model `m1`, whose limits Core checks, `m1` fails, and the
  router's next candidate, application `app`, serves the request
- **THEN** `app`'s row has no `spending_limits`

#### Scenario: Background job row
- **WHEN** a background Responses job ends and Core writes its row from the job record
- **THEN** the row has no `spending_limits`
