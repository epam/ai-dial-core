# Design

## Context

A router picks the deployment that serves a request. In proxy mode the router service calls the chosen model back
through Core. In decision mode Core asks the router which deployment to use and serves that deployment itself. Core
charges each call at the price of the model that served it, and the router's analytics row adds up the cost of the
calls below it. A router declares no `pricing` today, so the config mapper rejects a router that has one, and
router listing entries carry no price. A model entry carries the model's `pricing`, and an alias over a model
carries the model's. An alias over a router, shown as a model or as a router, carries none, because only a model
target has a price. Core cannot know ahead of time which deployment a router will choose.

## Decisions

### D1. The admin states the router's price; Core does not work it out

An admin who puts copies of one model behind a router knows their price. A stated price works for every router,
whatever mode it is in and whether or not it has delegated links.

**Rejected: derive the price from the router's delegated links when every linked model has the same `pricing`** -
only routers that grant their candidates have links, so a router that picks from models the caller may call anyway
would still show nothing, and each listing entry would have to look up the linked models.
**Rejected: a stated price, else a derived one** - the most code and spec, for routers that D1 already covers.

### D2. The price is shown, never charged

The client asked for a price to estimate cost. The deployment that served is known once the call is made, and its
price is the cost Core already records. Charging by the router's price would make the router row, budgets and cost
limits disagree with the serving row, and would make a stale router price cost money.

**Rejected: charge by the router's price when it has one** - cost would no longer follow the model that did the work.

### D3. The same `pricing` shape and the same validation as a model

Clients already read a model's `pricing` (`unit`, `prompt`, `completion`, `cache_read`, `cache_write`; each rate
flat or a decision tree). The router field reuses the config class, the listing shape and the rule that cache rates
and decision-tree rates require `unit: token`.

**Rejected: one flat price per token** - clients would need a second shape, and a router over models with cache or
tiered prices could not state them.

### D4. No check that the price matches the models behind the router

Core does not know a router's candidates in general. A check over the delegated links would also go stale, since
each config entity is validated alone and a model write would not re-check the routers that link to it.

**Rejected: a warning when the price differs from the linked models' prices** - it only covers routers with links,
and it holds only until the next model write.

### D5. An alias over a router shows the router's price

A router reaches `/openai/models` only through an alias with `presentAs: model`, and an alias entry already
carries its target's pricing. Without this, clients that read `/openai/models` would still see no price.

**Rejected: show the price on the router's own entries only** - the clients that read the model listing get nothing.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| A router with `pricing` | Rejected on load and on write | Accepted, validated as a model's | Router config entry, Router pricing |
| A router entry in `/v1/routers` and `/v1/deployments` | No `pricing` | `pricing` when the router declares it | Router price in the listings |
| An alias entry over a router (`model` or `router`) | No `pricing` | The router's `pricing` | Pricing of a router target |
| Cost of a call through a router | The serving deployment's | Unchanged | Router pricing not charged |

## Effect per request

None: Core reads the price from the in-memory config when it builds a listing entry. No request path reads it, and
no Redis or blob call is added.

## Risks / Trade-offs

- [A model's price changes and the router's does not, so the router shows a stale price] → The docs say that the
  admin keeps the two in step, and that the router's price is shown and never charged.
- [A client takes the shown price for the billed price] → The docs say the bill follows the deployment that served.
- [A Core version without the field rejects a router that sets it] → See Migration Plan.

## Migration Plan

Existing configs need nothing: the field is optional. Set `pricing` on a router only after every node runs this
version, and remove it before a downgrade, as for `editorUrl`.

## Code map

- `config/src/main/java/com/epam/aidial/core/config/Router.java` - add `pricing` (`Pricing`), left out of the JSON
  when null, as `editorUrl` is; update the class Javadoc, which lists `pricing` as rejected.
- `config/src/main/java/com/epam/aidial/core/config/Pricing.java`, `PricingRate.java`,
  `databind/PricingRateDeserializer.java` - reused as they are.
- `server/src/main/java/com/epam/aidial/core/server/config/ConfigPostProcessor.java:validatePricing` - takes the
  entity label, its name and the `Pricing` instead of a `Model`, so that the message names a router as `Router '<name>'`.
- `ConfigPostProcessor.java:validateModelInvariants` - calls it as before.
- `ConfigPostProcessor.java:validateRouterInvariants` - calls it. This covers the file load, a Configuration API
  write, a validate or apply manifest and a replica event (`ApplicationSchemaService.java:validateRouter`,
  `ConfigApplyService`, `ConfigValidationService`, `ConfigPostProcessor.java:validateSingleRouter`).
- `server/src/main/java/com/epam/aidial/core/server/controller/ModelController.java:createPricing` - the
  `Pricing` to `PricingData` mapping; move it to `server/.../data/PricingData.java` so that `RouterData` uses it too.
- `server/src/main/java/com/epam/aidial/core/server/data/RouterData.java:toData` - sets `pricing`. Every router
  entry goes through it: `RouterController.java:getRouter`, `getRouters`, `getRouterAlias` and
  `DeploymentController.java:toDeploymentData`, `getRouters`.
- `server/src/main/java/com/epam/aidial/core/server/alias/AliasPasses.java:modelView` - copies a `Router`
  target's pricing; `AliasPasses.java:view` - the `ROUTER` case copies it onto the new `Router` view.
- `server/src/main/java/com/epam/aidial/core/server/util/ModelCostCalculator.java:calculate` and
  `BaseDeploymentPostController.java:collectTokenUsage` - read the price of a `Model` only; unchanged, and the reason
  a router's price is never charged.
- Tests: `config/ConfigPostProcessorTest` (file router accepted and rejected), `ConfigRouterTest` (write, read back,
  `422`, stored without the key), `RouterApiTest` (listings, proxied cost), `RouterDecisionApiTest` (decided cost,
  alias entries), with the fixtures
  `server/src/test/resources/dial-config/routers.json` and `router-decision.json`.
- Docs: `docs/dynamic-settings/routers.md` (field, listing, rejected-fields sentence, downgrade note),
  `docs/dynamic-settings/aliases.md` (pricing of a router target), and `docs/open_api_core.yaml`, regenerated by
  `./gradlew :openapi-generator:replaceSpec`.
