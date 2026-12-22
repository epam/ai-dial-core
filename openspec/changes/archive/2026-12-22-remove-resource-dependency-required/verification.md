# Verification

The original-scope requirements and all 78 delta scenarios have implemented selectors and recorded passing classes.
Selective ignoring makes parsed models identical across legacy values; actual input-path and independent
authorization tests provide compositional coverage, not an exhaustive Cartesian matrix.

- Config/server compile and main/test Checkstyle passed. ResourceDependencyTest:51passed.
- Full targeted server checkpoint:25class filters,1385tests,0failures/errors/skips.
- Later LegacySecurity:19passed; latest strengthened LegacyWrite:13passed. These overlap the base tier and are not summed.
- First-migration wrong-expectation control reached its intended failure, then the normal method and full class passed.
  A mixed-class teardown failure was preserved in local evidence; unchanged retry and full Security class passed.
- Independent specification, security, general/profile and original-scope reviews found no missing original requirement;
  first-migration and documentation corrections received fresh independent rechecks. These are AI source reviews.
- Normal OpenAPI generation/replacement/lint/diff passed. Latest docs compile/main Checkstyle/OpenAPI gates:exit0/1m50s,
  lint warnings/no errors. Both retired properties are absent; other parsed values changed only at covered.description.
- Post-archive strict specs validation:35passed/0failed. All21resource/1router delta blocks exactly match merged specs;
  removed requirement headers and retired-field semantics are absent. Other canonical specs remain unchanged.
- Runtime Java/fixtures remained unchanged during prose/archive/record work, normalizing only the covered Javadoc.

## Remaining limits

No full-suite CI result is claimed for the new head. Optional permutations/backup/cosmetic tests were not added.
Existing unrelated risks are not fixed or declared safe. Detailed local work logs are retained outside the PR;
the published archive contains the final proposal, design, tasks, review, deltas and this verification summary.
