## What shipped
Encoded response IDs, one caller metadata record outside interceptor hops, item authorization before interceptors,
and asynchronous background completion ownership. OpenSpec and operator/OpenAPI documentation reflect the behavior.

## Verification
Server checkstyleMain/checkstyleTest and OpenAPI regeneration passed. Strict OpenSpec validation passed.
Focused tests passed: ResponsesControllerTest, BaseDeploymentResponseProcessingTest, ResponsesInterceptorsApiTest,
BackgroundJobServiceTest, ProxyContextTest, ResponseIdUtilTest, ResponseMetadataServiceTest, ResponseItemControllerTest,
SaveResponseMetadataFnTest, and stored-response scenarios in AliasApiTest and RouterDecisionApiTest.

## Drift from design.md
None.

## Not done
Full project tests were deliberately not run, as requested. Legacy ID compatibility and request-body forwarding are out of scope.
