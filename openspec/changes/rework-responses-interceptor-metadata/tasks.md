## 1. Implementation and verification
- [x] Encode IDs and replace mappings with metadata; test ResponseIdUtilTest and ResponseMetadataServiceTest.
- [x] Preserve one ID and one metadata record through interceptors; test ResponsesInterceptorsApiTest.
- [x] Check metadata permissions before interceptors; test ResponseItemControllerTest.
- [x] Preserve alias/router read-back; test AliasApiTest and RouterDecisionApiTest stored-response scenarios.
- [x] Keep buffered registration outcomes local and set the streamed flag only after a successful job save; wait for
  the existing SSE processing chain on errors. Test success/failure in ResponsesControllerTest,
  BaseDeploymentResponseProcessingTest and BufferingReadStreamTest.
- [x] Update responses-api OpenSpec, docs/dynamic-settings/models.md and OpenAPI response descriptions.
- [x] Run server checkstyleMain/checkstyleTest and touched tests with --tests; regenerate OpenAPI.
- [x] Validate OpenSpec in strict mode.
