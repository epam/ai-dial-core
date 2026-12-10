# Proposal

## Why

The review of PR #2489 asked two things. Why is `spending_limits.package` written only for `exhausted` rows, when a
`paid` row could name the package of the budget that pays? And why is the API key inside `spending_limits`: it should
be a top-level property near `user` and `project`.

## What Changes

- `spending_limits.package` is also written with `outcome` `paid`: the package through which the paying budget covers
  the call, by the rule `exhausted` rows already follow. It stays after `outcome`, before `policy`.
- The key moves out of `spending_limits` to a top-level `keyId`, right after `user`. Its value stays what it was: the key's
  id as a string. It is written under the same conditions as before: a refusal by an API key's bound budget, with a `package`.

Out of scope:
- The key in spans or log lines, and the policy and assignment of a refusing budget in the row.
- A standalone cap used up in `shadow` mode, which still sets no outcome.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `analytics-log`: renames and modifies "Package of an exhausted budget in the analytics row" and "No package in the
  row of an exhausted budget"; modifies "Key of an exhausted bound budget in the analytics row".

## Impact

- Supersedes: `analytics-limit-package` (the place of the key, and the rule that a `paid` row has no `package`).
- Motivation: comments 1 and 2 of the review of PR #2489; this change covers both.
- Code: `server` module only. Records: optional fields in the analytics row; no stored record changes.
- Size: not small by `openspec/config.yaml`, because D1 to D3 are choices a reviewer could make differently. They come
  from the review of the same PR, whose comments stand for the stage-1 review.
