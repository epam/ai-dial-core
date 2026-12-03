# Dynamic Setting for Analytics

The `analytics` object of the dynamic settings (`aidial.config.json`, or `PUT /v1/settings/platform/global`) controls what
the analytics log writes for whom.

> **Note**: this is a dynamic setting and is hot-reloaded. It is not one of the static `analytics.*` settings of
> `aidial.settings.json` (`analytics.collectClaims`, `analytics.maxPendingBodyHeapPercent` and others, see the
> [README](../../README.md)). `securedSubject` placed among the static settings, or set as the environment variable
> `aidial.analytics.securedSubject`, has no effect.

## analytics.securedSubject

The callers whose analytics log rows carry no request body, response body or assembled streamed response, as the rows of a
[secured key](keys.md#keyscore_key) (`keys.<key>.secured`) do. All other fields of the rows are still written.

`securedSubject` is a list of rules in the format of the admin and publication rules. The rules are OR-composed: a
caller is secured when it matches any of them. Each rule has:

* `source`: `roles`, `email`, or a claim path such as `user_name` or `org.dept`.
* `function`: `EQUAL` and `CONTAIN` (both ignore case), `REGEX`, `TRUE` or `FALSE`.
* `targets`: the values the `function` compares the source with.

Default `[]`, which matches nobody; `"analytics": null` reads as the default. A `PUT /v1/settings/platform/global` with an invalid rule (no `source` or `function`,
a `REGEX` target that does not compile) or with `securedSubject: null` answers `400`.

### Matching

* Only text claims and arrays of text match: a claim whose value is a JSON boolean or number (`true`, `3`) never matches.
* A `roles` rule also matches an API key's roles; claim and `email` rules match JWT users only.
* A caller is secured when its key is `secured` or it matches a rule.

### The call chain

The decision follows the call chain: an application called by a secured user writes its own calls without bodies too.

Core decides when it saves a row, against the settings in force at that moment, so a change applies from the next row
saved. A background Responses API job's row is decided when the job completes, not when it was submitted.

**Example**:

```json
"analytics": {
  "securedSubject": [
    {"source": "roles", "function": "EQUAL", "targets": ["legal"]},
    {"source": "user_name", "function": "EQUAL", "targets": ["one"]}
  ]
}
```
