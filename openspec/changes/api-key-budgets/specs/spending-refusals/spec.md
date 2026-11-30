# spending-refusals Specification Delta

## MODIFIED Requirements

### Requirement: No budget refused with 403
With `spendingLimits.mode` `enforce`, when no budget can pay for a JWT caller's call to a model that is not translated (none of the cost object covers it, the indicated one is not held, or nothing is indicated or defaulted and the walk is off), or for an API key caller's call whose bound budget is withdrawn, on any route but `POST /anthropic/v1/messages`, `POST /openai/v1/responses` and `POST /openai/responses`, Core SHALL refuse it before contacting the upstream with 403, `error.code` `no_budget` and no `retry-after`.

#### Scenario: No budget on chat completions
- **WHEN** a caller whose token carries project `projA` has a budget in `projA` only for another model and sends a
  chat completions request for `gpt-translated`
- **THEN** Core answers 403 without calling the upstream, with `error.code` `no_budget`, `error.message`
  `No DIAL spend limit is assigned for gpt-translated in project projA. Ask your DIAL admin to assign one.`, and no
  `retry-after` and no `x-should-retry`

#### Scenario: Indicated budget not held
- **WHEN** a caller whose token carries `projA` sends `X-DIAL-BUDGET: projA/b2`, an assignment of another subject,
  with a chat completions request
- **THEN** Core answers 403 without calling the upstream, with `error.code` `no_budget` and `error.message`
  `Budget projA/b2 is not available to you`, the same as for `projA/missing`

#### Scenario: Walk turned off
- **WHEN** `autoBudgetSelection` is `false` and a caller with no default sends a chat completions request for `m`
  without `X-DIAL-BUDGET`
- **THEN** Core answers 403 with `error.code` `no_budget` and `error.message`
  `No budget is indicated for m. Indicate a budget with the X-DIAL-BUDGET header or set a default budget.`

#### Scenario: Key's budget withdrawn
- **WHEN** key `keys/platform/imf-app` is bound to policy `projA/apps` in `projA`, the policy has been deleted, and
  the key sends a chat completions request for `m`
- **THEN** Core answers 403 without calling the upstream, with `error.code` `no_budget` and `error.message`
  `Budget projA/key:imf-app bound to this key is withdrawn`

### Requirement: Declared payer not covering refused with 403
With `spendingLimits.mode` `enforce`, on a route other than Messages and Responses, Core SHALL answer 403 with the DIAL error body: `budget_not_applicable` with `Budget <id> does not cover <name>` when the indicated budget, or a key's bound budget, does not cover the call, and `default_budget_not_applicable` with `Your default budget <id> does not cover <name>. Indicate a budget with the X-DIAL-BUDGET header.` for the default. `<name>` is the deployment at the head of the call's coverage chain.

#### Scenario: Indicated budget through a tier alias
- **WHEN** a caller indicates `projA/t1`, whose `object` is `["strong"]`, and sends a chat completions request for
  `hi-end`, an alias of model `m2`
- **THEN** Core answers 403 with `error.code` `budget_not_applicable` and `error.message`
  `Budget projA/t1 does not cover hi-end`, and no `retry-after`

#### Scenario: Default budget not covering
- **WHEN** a caller's default is `projA/t1`, whose `object` is `["strong"]`, and they send a chat completions request
  for `hi-end` without `X-DIAL-BUDGET`
- **THEN** Core answers 403 with `error.code` `default_budget_not_applicable` and `error.message`
  `Your default budget projA/t1 does not cover hi-end. Indicate a budget with the X-DIAL-BUDGET header.`

#### Scenario: Key's bound budget not covering
- **WHEN** key `keys/platform/imf-app` is bound in `projA` to a policy whose `object` is `["strong"]`, and sends a
  chat completions request for `hi-end`
- **THEN** Core answers 403 with `error.code` `budget_not_applicable` and `error.message`
  `Budget projA/key:imf-app does not cover hi-end`

### Requirement: Budget header refusals with 400
Core SHALL answer the 400 refusals of the budget-resolution capability with the DIAL error body on every route,
`error.code` set to the refusal's code and a message that says what to fix. The `cost_object_mismatch` message SHALL
name the indicated budget, its cost object, the effective cost object and its source. The `budget_mismatch` message
SHALL name the key's bound budget.

#### Scenario: Malformed indication message
- **WHEN** a caller sends `X-DIAL-BUDGET: x` with a chat completions request
- **THEN** Core answers 400 with `error.code` `invalid_budget_indication` and `error.message`
  `X-DIAL-BUDGET must be <costObject>/<id>`

#### Scenario: Malformed cost object message
- **WHEN** a caller sends `X-DIAL-COST-OBJECT: a/b` with a chat completions request
- **THEN** Core answers 400 with `error.code` `invalid_cost_object` and `error.message`
  `X-DIAL-COST-OBJECT must be one cost object name`

#### Scenario: Cost object mismatch message
- **WHEN** a caller whose token carries no claim, where the provider sets `costObjectPath`, sends
  `X-DIAL-BUDGET: IMF/TKT-1` with a Messages request
- **THEN** Core answers 400 with the DIAL error body, `error.code` `cost_object_mismatch` and `error.message`
  `Budget IMF/TKT-1 is on cost object IMF, but this call is charged to ORG (default)`

#### Scenario: Indication required on Responses
- **WHEN** `budgetMandatory` is `true` and a caller sends a Responses request without `X-DIAL-BUDGET`
- **THEN** Core answers 400 with the DIAL error body, `error.code` `budget_indication_required` and `error.message`
  `Indicate the budget that pays with the X-DIAL-BUDGET header`

#### Scenario: Budget mismatch message
- **WHEN** key `keys/platform/imf-app`, bound in `IMF`, sends `X-DIAL-BUDGET: IMF/TKT-1` with a Messages request
- **THEN** Core answers 400 with the DIAL error body, `error.code` `budget_mismatch` and `error.message`
  `This key is paid by its budget IMF/key:imf-app; do not send X-DIAL-BUDGET or send that budget`
