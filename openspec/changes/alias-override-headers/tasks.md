# Tasks

## 1. The field and the tests

- [ ] 1.1 `Alias.overrideHeaders` (D1): the field only, so that the fixtures of 1.2 load. A config file with a field
  the entity does not know fails to load, and every test class of that fixture with it. Nothing applies the field
  yet.
- [ ] 1.2 Fixtures: `dial-config/router-decision.json` gets the alias `pinned` with target `routers/r1` and
  `overrideHeaders: {"X-DIAL-ROUTER-TIER": "strong"}` (`r1` has a default of the same header and serves embeddings),
  and `pinned-r3` with the same headers over `routers/r3`, which serves Responses; `dial-config/aliases.json` gets
  `team-alias` over `gpt-4-internal` with `defaultHeaders` and `overrideHeaders` of the same name, `featured-pinned`
  over `featured-model` (it has a tokenize endpoint) with `overrideHeaders`, and a toolset alias with
  `overrideHeaders`. The aliases `strong` and `assistant` keep their default headers cases.
- [ ] 1.3 `RouterDecisionApiTest`: `aliasOverrideHeaderReplacesTheClientValue` ("Client value replaced": the client
  header in lower case, sent twice), `aliasOverrideHeaderSetWhenTheClientSentNone` ("Header set when the client sent
  none"), `aliasOverrideHeaderOnACallOfAnApplication` ("Application calling the alias"),
  `aliasOverrideHeaderOnAResponsesRequest` ("Responses request"),
  `aliasOverrideHeaderOnAnEmbeddingsRequest` ("Embeddings request"),
  `aliasOverrideHeaderOnATokenCountRequest` ("Token count request"),
  `directCallAfterAnAliasCallKeepsTheClientValue` ("Direct call unaffected by an override": calls `pinned`, then
  `r1`).
- [ ] 1.4 `AliasApiTest`: `overrideHeaderWinsOverTheDefaultOfTheSameName` ("Override wins over a default of the same
  name"), `featureRequestTakesNoOverrideHeader` ("Requests that take no override headers", on `featured-pinned`),
  `toolsetAliasOfTheConfigFileIgnoresOverrideHeaders` ("Toolset alias of the config file").
- [ ] 1.5 `AliasPublicApiTest`: `storedAliasKeepsItsOverrideHeaders` ("Stored alias keeps its override headers"),
  `overrideHeadersOnAToolsetAliasRefused` ("Override headers on a toolset alias"),
  `storedAliasEntryShowsNoOverrideHeaders` ("Stored alias with override headers listed"), and the malformed
  `overrideHeaders` body in the existing invalid bodies case ("Invalid bodies").
  `AliasPlatformApiTest.platformAliasSetsItsOverrideHeaders` ("Override of a platform alias"). `StoredAliasesTest`:
  the field is read in both spellings and left out when empty.
- [ ] 1.6 Run `./gradlew checkstyleMain checkstyleTest` and `RouterDecisionApiTest`, `AliasApiTest`,
  `AliasPublicApiTest`, `AliasPlatformApiTest`, `StoredAliasesTest` with `--tests`: the existing cases pass, and the
  new ones fail because nothing applies or stores the field, until group 2.

## 2. Override headers

- [ ] 2.1 `StoredAliases`: the field among the kept ones, refused on a toolset alias; the field lists in the OpenAPI
  annotations of `ConfigResourceController` (the `200` and `400` descriptions).
- [ ] 2.2 The alias pass applies them after the defaults (D2).
- [ ] 2.3 Run `./gradlew checkstyleMain checkstyleTest` and `RouterDecisionApiTest`, `AliasApiTest`,
  `AliasPublicApiTest`, `AliasPlatformApiTest`, `AliasInProcessApiTest`, `StoredAliasesTest` with `--tests`.

## 3. Docs

- [ ] 3.1 `docs/dynamic-settings/aliases.md`: the field, next to `defaultHeaders`, and in the "Body." paragraph of a
  stored alias: the requests it applies to, the note that the target must be closed to direct callers and that every
  alias over it must set the header, what an interceptor and a failed routing candidate can do to it, that it reaches
  every origin downstream and is no place for a credential, and the upgrade order.
- [ ] 3.2 Run `./gradlew checkstyleMain checkstyleTest`.
