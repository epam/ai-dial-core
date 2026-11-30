# Tasks

## 1. Tests first

- [ ] 1.1 Fixtures: `dial-config/router-decision.json` gets the alias `pinned` with target `routers/r1` and
  `overrideHeaders: {"X-DIAL-ROUTER-TIER": "strong"}` (`r1` has a default of the same header and serves embeddings);
  `dial-config/aliases.json` gets `team-alias` over `gpt-4-internal` with `defaultHeaders` and `overrideHeaders` of
  the same name, `featured-pinned` over `featured-model` (it has a tokenize endpoint) with `overrideHeaders`, and a
  toolset alias with `overrideHeaders`. The aliases `strong` and `assistant` keep their default headers cases.
- [ ] 1.2 `RouterDecisionApiTest`: `aliasOverrideHeaderReplacesTheClientValue` ("Client value replaced"),
  `aliasOverrideHeaderSetWhenTheClientSentNone` ("Header set when the client sent none"),
  `aliasOverrideHeaderOnACallOfAnApplication` ("Application calling the alias"),
  `aliasOverrideHeaderOnAResponsesRequest` ("Responses request"),
  `aliasOverrideHeaderOnAnEmbeddingsRequest` ("Embeddings request"),
  `aliasOverrideHeaderOnATokenCountRequest` ("Token count request"),
  `directCallAfterAnAliasCallKeepsTheClientValue` ("Direct call unaffected": calls `pinned`, then `r1`).
- [ ] 1.3 `AliasApiTest`: `overrideHeaderWinsOverTheDefaultOfTheSameName` ("Override wins over a default of the same
  name"), `featureRequestTakesNoOverrideHeader` ("Requests that take no override headers", on `featured-pinned`),
  `toolsetAliasOfTheConfigFileIgnoresOverrideHeaders` ("Toolset alias of the config file").
- [ ] 1.4 `AliasPublicApiTest`: `storedAliasKeepsItsOverrideHeaders` ("Stored alias keeps its override headers"),
  `overrideHeadersOnAToolsetAliasRefused` ("Override headers on a toolset alias"),
  `storedAliasEntryShowsNoOverrideHeaders` ("Stored alias with override headers listed"), and the malformed
  `overrideHeaders` body in the existing invalid bodies case ("Invalid bodies").
  `AliasPlatformApiTest.platformAliasSetsItsOverrideHeaders` ("Header of a platform alias"). `StoredAliasesTest`: the
  field is read in both spellings and left out when empty.
- [ ] 1.5 Run `./gradlew checkstyleMain checkstyleTest` and `RouterDecisionApiTest`, `AliasApiTest`,
  `AliasPublicApiTest`, `AliasPlatformApiTest`, `StoredAliasesTest` with `--tests`: the new cases fail, each for the
  missing field, until group 2.

## 2. Override headers

- [ ] 2.1 `Alias.overrideHeaders` (D1); `StoredAliases`: the field among the kept ones, refused on a toolset alias;
  the field lists in the OpenAPI annotations of `ConfigResourceController` (the `200` and `400` descriptions).
- [ ] 2.2 The alias pass applies them after the defaults (D2).
- [ ] 2.3 Run `./gradlew checkstyleMain checkstyleTest` and `RouterDecisionApiTest`, `AliasApiTest`,
  `AliasPublicApiTest`, `AliasPlatformApiTest`, `AliasInProcessApiTest`, `StoredAliasesTest` with `--tests`.

## 3. Docs

- [ ] 3.1 `docs/dynamic-settings/aliases.md`: the field, next to `defaultHeaders`, and in the "Body." paragraph of a
  stored alias: the requests it applies to, the note that the target must be closed to direct callers and that every
  alias over it must set the header, what an interceptor and a failed routing candidate can do to it, that it reaches
  every origin downstream and is no place for a credential, and the upgrade order.
- [ ] 3.2 Run `./gradlew checkstyleMain checkstyleTest`.
