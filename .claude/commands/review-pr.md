---
description: Review a pull request at a depth set by its size and risk, then post only the findings the reviewer confirms.
argument-hint: <pr-number> [low|medium|high|xhigh|max]
allowed-tools: Bash(gh pr view:*), Bash(gh pr diff:*), Bash(gh api user), Bash(gh api --method GET repos/epam/ai-dial-core/pulls/:*), Bash(git range-diff:*), Bash(git diff:*), Bash(git log:*), Bash(git fetch:*), Bash(git merge-base:*), Bash(git worktree:*), Bash(./gradlew:*), Bash(lsof -iTCP:16370:*), Bash(mkdir "${TMPDIR:-/tmp}/ai-dial-core-tests.lock"), Bash(rmdir "${TMPDIR:-/tmp}/ai-dial-core-tests.lock"), Skill(code-review), Agent
---

# Review a pull request

Arguments:
- `$1`: the PR number in `epam/ai-dial-core`.
- `$2` (optional): an effort level, one of `low`, `medium`, `high`, `xhigh`, `max`. It overrides the review depth that the tier would pick. Any other value: stop and say which values are accepted.

Nothing reaches the PR until the user confirms it.

## Steps

1. **Fetch** the PR:
   ```
   gh pr view $1 --json number,title,author,isDraft,additions,deletions,files,body,baseRefName,headRefName,headRefOid
   gh pr diff $1
   gh api --method GET repos/epam/ai-dial-core/pulls/$1/comments --paginate
   ```

   **Re-review.** If the PR already has review comments from the current user (`gh api user`), this is a re-review. The last reviewed head is the `original_commit_id` of the newest of those comments (by `created_at`). Don't use `commit_id`: GitHub moves it to the current head on every push while the comment isn't outdated. Before anything else, run a **fix check** on each earlier `Blocking:` comment:
   - read the author's reply and the code at the new head;
   - re-run the confirming test attached to the comment (in the step 7 worktree, under its lock);
   - mark it **fixed**, **not fixed**, or **disputed** (the author argues against it: show it to the user to decide).

   The review in steps 4 to 9 then covers only what the author changed since the last reviewed head, plus the files the fixes touched. Fetch the old head first (`git fetch origin <old head>`). Then:
   - if the old head is an ancestor of the new head (`git merge-base --is-ancestor <old head> <new head>`), use `git diff <old head>..<new head>`;
   - otherwise the branch was rebased (e.g. a stacked PR moved onto `development` after its parent merged), and a plain diff would pull in everything the base gained. Use `git range-diff <old merge-base>..<old head> <new merge-base>..<new head>`, where each merge-base is taken against `origin/<baseRefName>`.

   If the old head can't be fetched, say so and review the whole PR.

   **Rounds.** Steps 4 to 9 are round 1. Run round 2 only if round 1 had at least one confirmed finding: it gets round 1's list and looks only for what round 1 missed. At most two rounds per head; a new push starts again at round 1.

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

   The computed tier still decides the spec gate (step 3) and self-merge (step 8), so an override cannot skip either. Print both, e.g. `Tier: Low (98 lines). Effort: high (override)`.

3. **Spec gate** (Medium and High tier, whatever the effort). Read `openspec/config.yaml` "Size" for what makes a change small. The PR fails the gate when:
   - it changes behaviour at a boundary the specs describe (the HTTP API, the request Core sends to an origin, the records Core writes), and
   - it has no `openspec/changes/<id>/` folder (or no spec delta under `openspec/specs/` for an archived change).

   It also fails when the change is not small and neither the body nor the history links an approved stage-1 PR (a draft with `proposal.md` and the spec deltas).

   On a failure, stop here. Draft a comment asking for the spec-first PR, and show it to the user. Do not run the code review.

4. **Contract.** Before the review, write a short contract for the PR: 5 to 15 numbered rules, each one checkable against the code. Sources: the PR body, the spec delta, and the change's `design.md` if it has one. Cover:
   - the intended behaviour;
   - what must not change compared with the base;
   - the accepted trade-offs: the `design.md` Decisions (with their numbers, e.g. D10) and "Risks / Trade-offs";
   - what is out of scope.

   Show the contract to the user before the review runs. Later steps use it:
   - it goes into the agents' brief (step 5);
   - it is the reference for the spec-agreement check (step 6);
   - in step 9, a finding that contradicts an accepted decision or an out-of-scope item is marked **by design (Dn)** and set aside, not posted.

5. **Review.** Call the Skill tool with skill `code-review` and args `<level> $1`, where `<level>` is `$2` when given, otherwise the tier in lower case (`low`, `medium` or `high`). For example, a High PR 2446 gets args `high 2446`, and `/review-pr 2446 max` gets `max 2446`. Never pass `--comment` or `--fix`: findings are posted only after step 9.

   On High (or an effort of `high`, `xhigh` or `max`), also launch these two agents in parallel with the skill, in one message:
   - `pr-review-toolkit:silent-failure-hunter`
   - `pr-review-toolkit:pr-test-analyzer`

   Brief each agent the same way: review PR $1 in `epam/ai-dial-core` from `gh pr diff $1`, read only, with the contract from step 4, and return findings with file:line and a failure scenario. Findings that contradict the contract are not findings.

6. **Core checks** (Medium and High, or any effort but `low`). Run these yourself, after the review and separate from it: `code-review` does not take extra criteria. Read the diff together with `docs/CODE_STYLE.md` and the `openspec/specs/<capability>` files the PR touches (and the change's `design.md`, if it has one). Record each problem as a finding in the same form as the skill's.
   - **Event loop:** no blocking work on a Vert.x event-loop path. That means no synchronous blob or Redis call, no `.join()`/`.get()` on a future, no sleeps. Blocking work belongs on `AsyncTaskExecutor` virtual threads.
   - **Cross-cutting completeness** (`docs/CODE_STYLE.md` "Completing a cross-cutting change"): a new config field, error code or endpoint also updates the config JSON validation, the OpenAPI annotations and `docs/open_api_core.yaml`, `docs/error_codes.md`, the docs, and the spec.
   - **Per-request cost:** a new Redis or blob round trip, or new allocations in the request path, needs a stated reason.
   - **Spec agreement:** the code does what the contract (step 4) says, no more and no less.

   On a spec-gated PR, the human reads the `design.md` Decisions, the risky-path files and the findings, not every line.

7. **Confirm with tests** (Medium and High, or any effort but `low`). A failing test is the evidence for a correctness finding. Give every finding one of three statuses:
   - **confirmed:** a test shows it;
   - **refuted:** the test passes, so the finding is likely wrong;
   - **not test-confirmed:** the finding can't be shown by a test, with the reason.

   **Which findings get a test.** Correctness findings, from any source, with a repeatable trigger, e.g. a wrong status code, a missing access check, a wrong field in a stored record, a lost flag. These don't get a test:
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
   Compute the merge-base once: `git merge-base origin/<base> review/pr-$1`, where `<base>` is the PR's `baseRefName` (so stacked PRs work too). "Production changes reverted" always means `git checkout <merge-base> -- <changed main files>` inside the worktree, never `origin/<base>`, which may have moved since the PR branched.
   Use a JDK 25 as `JAVA_HOME` (see CLAUDE.md "Checks").

   **One test run at a time.** The API tests start embedded Redis on the fixed port 16370, so two Gradle test runs on one machine collide. Before every `./gradlew` test run:
   - if something listens on the port (`lsof -iTCP:16370 -sTCP:LISTEN`), don't run: tell the user another test run is active and wait until they say to go on;
   - otherwise take the lock with `mkdir "${TMPDIR:-/tmp}/ai-dial-core-tests.lock"`, and remove it with `rmdir` after the run, also when the run fails. If the lock already exists, treat it like a busy port.

   A test that fails with a bind or "address in use" error failed in setup: it never confirms a finding.

   **The PR's own tests first.** Find the test classes the PR adds or changes. Run them on the head, then at the merge-base with the PR's production changes reverted. Give each new or changed test method one result:
   - passes on the head, fails at the merge-base: **fail-before / pass-after**, good;
   - passes on both: **regression guard**. If the PR fixes a bug or adds behaviour, report it as a test-gap finding: the test doesn't show the change;
   - doesn't compile at the merge-base (it uses new API): **not applicable**;
   - fails on the head: a finding.

   **How.**
   1. Write one focused test per finding, next to the existing test class for that code. Follow that class's setup, e.g. the `ResourceBaseTest`-style integration tests for HTTP behaviour.
      For event-loop blocking, wrap the blocking call (a test subclass of the service, or a Mockito spy whose answer records `Thread.currentThread().getName()`), drive the request through the existing test setup, and assert that no recorded name starts with `vert.x-eventloop-thread`.
   2. Run only that class: `./gradlew :<module>:test --tests "<class>"`.
   3. The finding is **confirmed** only if all of these hold:
      - the test fails on the PR head, twice, with an assertion that states the finding (not a compile error or an unrelated failure);
      - either it passes with the PR's production changes reverted (at the merge-base, when the test still compiles), or the expected value comes straight from the spec or from today's documented behaviour.
   4. If the test passes on the PR head, the finding is **refuted**.
   5. Timebox: one attempt, plus one fix for the test's own compile or setup errors. After that, mark it not test-confirmed ("no reproducing test").

   **Clean up.** Never commit or push the tests. Keep each confirmed test's source for step 9, then run `git worktree remove --force` on the worktree and `git branch -D review/pr-$1`.

8. **Owner PR.** If the author is a code owner (`.github/CODEOWNERS`), say whether self-merge is allowed. It is allowed only on Low tier (the computed tier, not the effort), after this review. Otherwise the other owner approves.

9. **Vet and post.** Merge the findings from the skill, the agents and the Core checks, and drop duplicates. List them numbered, each with its source, its status from step 7, file:line, the failure scenario and a suggested comment. Put the confirmed findings first. List the refuted and by-design ones last, collapsed, and don't post them unless the user asks. Ask the user which to post, and let them edit.

   Give each finding a severity:
   - **Blocking**, only when it is one of these: a regression against the merge-base, a contract violation (step 4), a silently wrong result, a hang, leak or race, or blocking the event loop. It also needs evidence: **confirmed** by a test in step 7, or, for a race or leak, a concrete interleaving or code path that the user accepts while vetting.
   - **Nit**: everything else. Post it only when the user picks it.

   Start each posted comment with `Blocking:` or `Nit:`, and end the list with the number of blocking findings: those gate the merge.

   Right before posting or resolving anything, re-read the head SHA (`gh pr view $1 --json headRefOid`). If it differs from the one the review ran on, stop and tell the user: never post against an old commit.

   Post only the ones the user confirms, one inline comment each, with `gh api repos/epam/ai-dial-core/pulls/$1/comments` (fields `body`, `commit_id` (the head SHA just re-read), `path`, `line`, `side=RIGHT`). A test-confirmed comment includes the failing test, so the author can reuse it as a regression test. Do not use `code-review --comment` here: it would post every finding, vetted or not.

## Important

- Never post, approve or request changes without the user's explicit confirmation of the exact text.
- Do not check out the PR branch over uncommitted work. Prefer `gh pr diff`, and run code or tests only in the step 7 worktree.
