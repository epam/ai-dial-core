# Spec Delta

## MODIFIED Requirements

### Requirement: Budgets in the user stats
`GET /v1/user/limits` and `GET /v1/user/usage` SHALL return `budgets[]`, one entry per budget that matches the caller,
each with its `costObject`, `policy`, `displayName`, `priority`, `object` (as the policy API returns it: `"*"`, a
package reference, or a sorted list of names and package references), `packages` (the same terms as a sorted list,
never the deployments inside a package), and `day` and `month` as `{total, used, resetsAt}`,
and SHALL list only budgets whose subject matches the caller's claims. The `deployments` and `*CostStats` fields SHALL
NOT change.

#### Scenario: Several budgets in one cost object
- **WHEN** a caller matches two budgets in one project
- **THEN** `budgets` has two entries with that `costObject`, ordered by priority, each with its own `policy` and totals

#### Scenario: Entries of every cost object of the caller
- **WHEN** a caller has matching budgets in two projects and in the default cost object
- **THEN** `budgets` has three entries with the totals of those budgets, ordered by cost object

#### Scenario: Budget of another subject
- **WHEN** a budget's subject does not match the caller
- **THEN** it is not listed

#### Scenario: No budgets for an API key
- **WHEN** an API key calls the endpoint
- **THEN** `budgets` is empty, there is no `costObject`, and the other fields are as before

#### Scenario: Budget for every model
- **WHEN** the caller matches a budget whose policy has `object` `"*"`
- **THEN** its entry has `object` `"*"`

#### Scenario: Budget for listed models
- **WHEN** the caller matches a budget whose policy has `object` `["gpt-4o", "claude-opus"]`
- **THEN** its entry has `object` `["claude-opus", "gpt-4o"]`

#### Scenario: Budget for a package
- **WHEN** the caller matches a budget whose policy has `object` `["gpt-6-luna", "@engineering"]`
- **THEN** its entry has `object` `["@engineering", "gpt-6-luna"]`, not the members of `engineering`

#### Scenario: Packages never expand
- **WHEN** the caller matches a budget whose policy has `object` `["gpt-6-luna", "@engineering"]` and package
  `engineering` holds `weak` and `strong`
- **THEN** its entry has `packages` `["@engineering", "gpt-6-luna"]` and `weak` and `strong` are not in the answer

### Requirement: Budget display name
Each budget's `displayName` SHALL be its assignment's non-blank display name, else its policy's non-blank display
name, each unchanged, else the budget value `<costObject>/<id>` that `GET /v1/user/budgets` returns as `budget`. A name
that is absent, null, empty or whitespace-only counts as not set. The same rule SHALL apply to assigned and
self-applying policies on both user stats endpoints.

#### Scenario: Named assigned budgets
- **WHEN** a caller has two assigned budgets with configured policy names in one cost object
- **THEN** both endpoints return each configured name with its corresponding policy and preserve priority order

#### Scenario: Named self-applying budget
- **WHEN** a caller matches a self-applying policy with a configured name
- **THEN** both endpoints return that name for the budget

#### Scenario: Missing or blank policy name
- **WHEN** a matching policy has an absent, null, empty or whitespace-only display name and its assignment has none
- **THEN** both endpoints return the budget value as `displayName`, not the policy path

#### Scenario: Assignment name wins
- **WHEN** an assignment has `displayName` "Alice's budget" and its policy has `displayName` "Engineering Pro"
- **THEN** both endpoints return "Alice's budget"

#### Scenario: Blank assignment name
- **WHEN** an assignment's `displayName` is whitespace-only and its policy is named "Engineering Pro"
- **THEN** both endpoints return "Engineering Pro"

#### Scenario: Neither is named
- **WHEN** neither the assignment nor the policy has a non-blank display name
- **THEN** both endpoints return the budget value, `projA/eng-alice` for assignment `projA/eng-alice`
