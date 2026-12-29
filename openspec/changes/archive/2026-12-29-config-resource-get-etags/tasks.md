## 1. Config GET conditions

- [x] 1.1 Implement ETag return and conditional failure handling without additional storage calls.
- [x] 1.2 Cover plain GET, stale If-None-Match, matching If-None-Match, matching If-Match, stale If-Match and
  conditional precedence in `ConfigResourceConditionalHeaderTest.testGet200IncludesEtagHeader`,
  `testGet200OnStaleIfNoneMatch`, `testGet304OnMatchingIfNoneMatch`, `testGet200OnMatchingIfMatch`,
  `testGet412OnStaleIfMatch` and `testGetIfMatchEvaluatedBeforeIfNoneMatch` respectively.
- [x] 1.3 Keep dynamic-setting docs and GET annotations unchanged; correct the 412 documentation.
- [x] 1.4 Restore the existing `config-store` capability from development as the baseline for archiving this delta.
- [x] 1.5 Validate the merged OpenSpec specifications with `--strict`; run `checkstyleMain checkstyleTest` and the
  touched test classes with `--tests` using the merged branch's Gradle 9 wrapper and JDK 25.
