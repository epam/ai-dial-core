# Tasks

## 1. Size rejection

- [ ] 1.1 Compare `design.md` with the code on `development`; on a drift, correct the decision or the Code map entry in
      place
- [ ] 1.2 Tests first. "Oversized Messages request" (`testMaxContentSizeOnAnthropicRoute`), "Oversized request on
      another route" and "Oversized JSON body" (`testMaxContentSize`, unchanged), "Rejection leaves a log line"
      (`testMaxContentSizeIsLogged`)
- [ ] 1.3 D1, D2: one private method in `Proxy` for both `413` branches: the WARN line and the body
- [ ] 1.4 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests "*ResourceApiTest"`, then
      `npx -y @fission-ai/openspec@1.14.3 validate explain-early-size-rejection --strict`
