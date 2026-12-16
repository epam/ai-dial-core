# Proposal

## Why

Some clients estimate what a call will cost from the `pricing` that listings show for a model. A router shows no
price, even when every model behind it is the same model at the same price, so those clients cannot estimate a call
through it. An admin who builds such a router knows the price and should be able to state it.

## What Changes

- A router accepts an optional `pricing`, with the shape and validation rules of a model's `pricing` (`unit`,
  `prompt`, `completion`, `cacheRead`, `cacheWrite`). Today Core rejects a router that has `pricing`.
- `GET /v1/routers`, `GET /v1/routers/{id}`, `GET /v1/deployments` and `GET /v1/deployments/{id}` show the router's
  `pricing` in its entry, in the shape a model entry has.
- An alias over a router shows the router's `pricing`, both as a model (`/openai/models`) and as a router
  (`/v1/routers`), as an alias over a model shows the model's.
- The router's `pricing` is for display only. Core never charges by it: the cost of a call through a router stays the
  cost of the deployment that served it, as today.

Out of scope:

- Core does not work the price out from the models a router links to, and does not check that the stated price
  matches them.
- Charging, budgets, limits and the analytics rows (`token_usage.price`, `deployment_price`) are unchanged.
- An alias shown as an application gets no price: application entries carry no `pricing`.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `router-deployment`: "Router config entry" stops rejecting `pricing`; new requirements "Router pricing", "Router
  price in the listings" and "Router pricing not charged".
- `deployment-aliases`: new requirement "Pricing of a router target".

## Impact

- Motivated by clients that estimate a call's cost from the listed price (no issue filed). The change covers
  routers and the aliases over them; it does not cover price estimates for applications.
- Config: `Router` gets a `pricing` field. A Core version without it rejects a router that sets it.
- API: router entries in `/v1/routers` and `/v1/deployments`, and alias entries over a router, may carry `pricing`.
  `docs/open_api_core.yaml` is regenerated.
- Code: `config` (`Router`) and `server` (`ConfigPostProcessor`, `RouterData`, `AliasPasses`).
- Docs: `docs/dynamic-settings/routers.md`, `docs/dynamic-settings/aliases.md`.
