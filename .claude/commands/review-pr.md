---
description: Review a pull request at a depth set by its size and risk, then post only the findings the reviewer confirms.
argument-hint: <pr-number> [low|medium|high|xhigh|max]
allowed-tools: Bash(gh pr view:*), Bash(gh pr diff:*), Bash(git diff:*), Bash(git log:*), Bash(git fetch:*), Bash(git worktree:*), Bash(./gradlew:*), Skill(code-review), Agent
---

# Review a pull request

Arguments:
- `$1`: the PR number in `epam/ai-dial-core`.
- `$2` (optional): an effort level, one of `low`, `medium`, `high`, `xhigh`, `max`. It overrides the review depth that the tier would pick. Any other value: stop and say which values are accepted.

Nothing reaches the PR until the user confirms it.

## Steps

1. **Fetch** the PR:
   ```
   gh pr view $1 --json number,title,author,isDraft,additions,deletions,files,body,baseRefName,headRefName
   gh pr diff $1
   ```

2. **Pick the tier.** Count the changed lines (additions + deletions) per file, leaving out:
   - `openspec/changes/**/tasks.md` and `openspec/changes/**/review.md` (records),
   - lockfiles,
   - `docs/open_api_core.yaml` when only the generator changed it.

   A file is on a **risky path** when it is under one of these:
   - `server/src/main/java/com/epam/aidial/core/server/security/`, `credentials/`
   - `server/.../limiter/`, `server/.../upstream/`, `server/.../Proxy.java`
   - `storage/` (locking, the resource service)
   - `aidial-core-plugin-api/`

   | Tier   | When                                     | Review                                                                                       |
   | ------ | ---------------------------------------- | -------------------------------------------------------------------------------------------- |
   | Low    | under 300 counted lines, no risky path   | `code-review` at `low`; skim the diff                                                        |
   | Medium | anything that is neither Low nor High    | `code-review` at `medium`, then the Core checks; read the spec delta                         |
   | High   | a risky path, or over 3000 counted lines | `code-review` at `high` and the two pr-review-toolkit agents, then the Core checks          |

   Print the tier with its reason, e.g. `High: touches credentials/`.

   **Effort override.** When `$2` is given, it sets the review depth instead of the tier:
   - the `code-review` level is `$2`;
   - the two pr-review-toolkit agents run when `$2` is `high`, `xhigh` or `max`;
   - the Core checks run when `$2` is anything but `low`.

   The computed tier still decides the spec gate (step 3) and self-merge (step 7), so an override cannot skip either. Print both, e.g. `Tier: Low (98 lines). Effort: high (override)`.

3. **Spec gate** (Medium and High tier, whatever the effort). Read `openspec/config.yaml` "Size" for what makes a change small. The PR fails the gate when:
   - it changes behaviour at a boundary the specs describe (the HTTP API, the request Core sends to an origin, the records Core writes), and
   - it has no `openspec/changes/<id>/` folder (or no spec delta under `openspec/specs/` for an archived change).

   It also fails when the change is not small and neither the body nor the history links an approved stage-1 PR (a draft with `proposal.md` and the spec deltas).

   On a failure, stop here. Draft a comment asking for the spec-first PR, and show it to the user. Do not run the code review.

4. **Review.** Call the Skill tool with skill `code-review` and args `<level> $1`, where `<level>` is `$2` when given, otherwise the tier in lower case (`low`, `medium` or `high`). For example, a High PR 2446 gets args `high 2446`, and `/review-pr 2446 max` gets `max 2446`. Never pass `--comment` or `--fix`: findings are posted only after step 8.

   On High (or an effort of `high`, `xhigh` or `max`), also launch these two agents in parallel with the skill, in one message:
   - `pr-review-toolkit:silent-failure-hunter`
   - `pr-review-toolkit:pr-test-analyzer`

   Brief each agent the same way: review PR $1 in `epam/ai-dial-core` from `gh pr diff $1`, read only, and return findings with file:line and a failure scenario.

5. **Core checks** (Medium and High, or any effort but `low`). Run these yourself, after the review and separate from it: `code-review` does not take extra criteria. Read the diff together with `docs/CODE_STYLE.md` and the `openspec/specs/<capability>` files the PR touches (and the change's `design.md`, if it has one). Record each problem as a finding in the same form as the skill's.
   - **Event loop:** no blocking work on a Vert.x event-loop path. That means no synchronous blob or Redis call, no `.join()`/`.get()` on a future, no sleeps. Blocking work belongs on `AsyncTaskExecutor` virtual threads.
   - **Cross-cutting completeness** (`docs/CODE_STYLE.md` "Completing a cross-cutting change"): a new config field, error code or endpoint also updates the config JSON validation, the OpenAPI annotations and `docs/open_api_core.yaml`, `docs/error_codes.md`, the docs, and the spec.
   - **Per-request cost:** a new Redis or blob round trip, or new allocations in the request path, needs a stated reason.
   - **Spec agreement:** the code does what the spec delta and the `design.md` Decisions say, no more and no less.

   On a spec-gated PR, the human reads the `design.md` Decisions, the risky-path files and the findings, not every line.

6. **Confirm with tests** (Medium and High, or any effort but `low`). A failing test is the evidence for a correctness finding. Give every finding one of three statuses:
   - **confirmed:** a test shows it;
   - **refuted:** the test passes, so the finding is likely wrong;
   - **not test-confirmed:** the finding can't be shown by a test, with the reason.

   **Which findings get a test.** Correctness findings, from any source, with a repeatable trigger, e.g. a wrong status code, a missing access check, a wrong field in a stored record, a lost flag. These don't get a test:
   - event-loop blocking (shows only under load);
   - races and lock bugs (a passing run proves nothing);
   - per-request cost;
   - cross-cutting completeness (checked by reading);
   - security issues that need a dedicated harness.

   Mark those not test-confirmed, and give the evidence: the code path, the spec line.

   **Where.** Work in a separate worktree, never in the user's checkout:
   ```
   git fetch origin pull/$1/head:review/pr-$1
   git worktree add "${TMPDIR:-/tmp}/ai-dial-core-review-$1" review/pr-$1
   ```
   Use a JDK 25 as `JAVA_HOME` (see CLAUDE.md "Checks").

   **How.**
   1. Write one focused test per finding, next to the existing test class for that code. Follow that class's setup, e.g. the `ResourceBaseTest`-style integration tests for HTTP behaviour.
   2. Run only that class: `./gradlew :<module>:test --tests "<class>"`.
   3. The finding is **confirmed** only if all of these hold:
      - the test fails on the PR head, twice, with an assertion that states the finding (not a compile error or an unrelated failure);
      - either it passes with the PR's production changes reverted (`git checkout origin/<base> -- <changed main files>`, when the test still compiles), or the expected value comes straight from the spec or from today's documented behaviour.
   4. If the test passes on the PR head, the finding is **refuted**.
   5. Timebox: one attempt, plus one fix for the test's own compile or setup errors. After that, mark it not test-confirmed ("no reproducing test").

   **Clean up.** Never commit or push the tests. Keep each confirmed test's source for step 8, then run `git worktree remove --force` on the worktree and `git branch -D review/pr-$1`.

7. **Owner PR.** If the author is a code owner (`.github/CODEOWNERS`), say whether self-merge is allowed. It is allowed only on Low tier (the computed tier, not the effort), after this review. Otherwise the other owner approves.

8. **Vet and post.** Merge the findings from the skill, the agents and the Core checks, and drop duplicates. List them numbered, each with its source, its status from step 6, file:line, the failure scenario and a suggested comment. Put the confirmed findings first. List the refuted ones last, collapsed, and don't post them unless the user asks. Ask the user which to post, and let them edit.

   Post only the ones the user confirms, one inline comment each, with `gh api repos/epam/ai-dial-core/pulls/$1/comments` (fields `body`, `commit_id` (the PR head SHA), `path`, `line`, `side=RIGHT`). A test-confirmed comment includes the failing test, so the author can reuse it as a regression test. Do not use `code-review --comment` here: it would post every finding, vetted or not.

## Important

- Never post, approve or request changes without the user's explicit confirmation of the exact text.
- Do not check out the PR branch over uncommitted work. Prefer `gh pr diff`, and run code or tests only in the step 6 worktree.
