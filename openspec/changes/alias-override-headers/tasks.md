# Tasks

## 1. Tests first

- [ ] 1.1 Fixtures: `dial-config/router-decision.json` gets the alias `pinned` over a decision router with
  `overrideHeaders: {"X-DIAL-ROUTER-TIER": "strong"}`; `dial-config/aliases.json` gets `team-alias` over
  `gpt-4-internal` with `defaultHeaders` and `overrideHeaders` of the same name, and a toolset alias with
  `overrideHeaders`. The aliases `strong` and `assistant` keep their default headers cases.
- [ ] 1.2 `RouterDecisionApiTest`: `aliasOverrideHeaderReplacesTheClientValue` ("Client value replaced"),
  `aliasOverrideHeaderSetWhenTheClientSentNone` ("Header set when the client sent none"),
  `aliasOverrideHeaderOnACallOfAnApplication` ("Application calling the alias"),
  `aliasOverrideHeaderOnATokenCountRequest` ("Token count request"); the existing direct-call case of the default
  headers keeps "Direct call unaffected".
- [ ] 1.3 `AliasApiTest`: `overrideHeaderWinsOverTheDefaultOfTheSameName` ("Override wins over a default of the same
  name"), `featureRequestTakesNoOverrideHeader` ("Requests that take no default headers"),
  `toolsetAliasOfTheConfigFileIgnoresOverrideHeaders` ("Toolset alias of the config file").
- [ ] 1.4 `AliasPublicApiTest`: `storedAliasKeepsItsOverrideHeaders` ("Stored alias keeps its override headers"),
  `overrideHeadersOnAToolsetAliasRefused` ("Override headers on a toolset alias").
  `AliasPlatformApiTest.platformAliasSetsItsOverrideHeaders` ("Header of a platform alias"). `StoredAliasesTest`: the
  field is read in both spellings and left out when empty.
- [ ] 1.5 Run `./gradlew checkstyleMain checkstyleTest`; the new cases fail until group 2.

## 2. Override headers

- [ ] 2.1 `Alias.overrideHeaders` (D1); `StoredAliases`: the field among the kept ones, refused on a toolset alias.
- [ ] 2.2 The alias pass applies them after the defaults (D2).
- [ ] 2.3 Run `./gradlew checkstyleMain checkstyleTest` and `RouterDecisionApiTest`, `AliasApiTest`,
  `AliasPublicApiTest`, `AliasPlatformApiTest`, `AliasInProcessApiTest`, `StoredAliasesTest` with `--tests`.

## 3. Docs

- [ ] 3.1 `docs/dynamic-settings/aliases.md`: the field, next to `defaultHeaders`: the requests it applies to, the
  note that the target must be closed to direct callers and that every alias over it must set the header, what an
  interceptor can do to it, and the upgrade order. `docs/open_api_core.yaml`: the field.
- [ ] 3.2 Run `./gradlew checkstyleMain checkstyleTest`.
