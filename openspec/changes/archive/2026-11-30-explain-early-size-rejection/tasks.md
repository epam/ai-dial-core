# Tasks

## 1. Size rejection

- [x] 1.1 Compare `design.md` with the code on `development`; on a drift, correct the decision or the Code map entry in
      place
- [x] 1.2 Tests first, in `ProxyTest`. "Oversized Messages request" (`testHandle_ContentBodyIsTooLarge_AnthropicRoute`),
      "Oversized request on another route" (`testHandle_ContentBodyIsTooLarge_OtherRoute`), "Rejection leaves a log
      line" (`testHandle_ContentBodyIsTooLarge_Logged`); "Oversized JSON body" stays `ResourceApiTest.testMaxContentSize`
- [x] 1.3 D1, D2: one private method in `Proxy` for both `413` branches: the WARN line and the body
- [x] 1.4 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests "com.epam.aidial.core.server.ProxyTest" --tests "*ResourceApiTest"`, then
      `npx -y @fission-ai/openspec@1.14.3 validate explain-early-size-rejection --strict`
