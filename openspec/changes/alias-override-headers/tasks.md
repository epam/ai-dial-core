# Tasks

## 1. Tests first

- [ ] 1.1 `RouterDecisionApiTest`: `aliasOverrideHeaderReplacesTheClientValue` ("Client value replaced"),
  `aliasOverrideHeaderSetWhenTheClientSentNone` ("Header set when the client sent none"),
  `aliasOverrideHeaderOnACallOfAnApplication` ("Application calling the alias"),
  `aliasOverrideHeaderOnATokenCountRequest` ("Token count request"); the existing direct-call case of the
  default headers keeps "Direct call unaffected". Fixture `dial-config/router-decision.json`: an alias over `r1` with
  `overrideHeaders`.
- [ ] 1.2 `AliasApiTest.overrideHeaderWinsOverTheDefaultOfTheSameName` ("Override wins over a default of the same
  name"); fixture `dial-config/aliases.json`.
- [ ] 1.3 `AliasPublicApiTest`: `storedAliasKeepsItsOverrideHeaders` ("Stored alias keeps its override headers"),
  `overrideHeadersOnAToolsetAliasRefused` ("Override headers on a toolset alias"). `StoredAliasesTest`: the field is
  read in both spellings and left out when empty.
- [ ] 1.4 Run `./gradlew checkstyleMain checkstyleTest` and the classes of 1.1 to 1.3 with `--tests`.

## 2. Override headers

- [ ] 2.1 `Alias.overrideHeaders` (D1); `StoredAliases`: the field among the kept ones, refused on a toolset alias.
- [ ] 2.2 The alias pass applies them after the defaults (D2).
- [ ] 2.3 Run `./gradlew checkstyleMain checkstyleTest` and `RouterDecisionApiTest`, `AliasApiTest`,
  `AliasPublicApiTest`, `AliasPlatformApiTest`, `AliasInProcessApiTest`, `StoredAliasesTest` with `--tests`.

## 3. Docs

- [ ] 3.1 `docs/dynamic-settings/aliases.md`: the field, next to `defaultHeaders`, with the note that the target must
  be closed to direct callers for the header to be trusted, and the upgrade order. `docs/open_api_core.yaml`: the field.
- [ ] 3.2 Run `./gradlew checkstyleMain checkstyleTest`.
