# Design

## Context

A non-admin write that omits the list keeps the stored one; while the static setting
`applications.allowUserAuthoredDependencies` is `false` (the default is `true`), a non-admin change to the list is refused.
The list grants nothing by itself.

## Decisions

### D1. Remove the setting instead of keeping it

A user's list is a request: it needs the administrator's approval or the user's own consent and is resolved within the
user's reach. Turning the setting off makes clients create applications without a list, which is not stricter: a user
may consent to the star of an application without a list too (`resource-dependency-consents` D2), so the switch
protects nothing. A value still configured is ignored with a warning in the log at startup.

**Rejected: keep the setting** - an operator who sets it `false` expects more protection and gets less.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| A user's list write with the setting `false` | `403` | `200` | Inheritance of the section |

## Effect per request

None: the write path loses one check.

## Risks / Trade-offs

- Operators lose a switch; a configured value is ignored.

## Migration Plan

None; the setting is ignored where it is still configured, with a warning at startup.

## Code map

- `ApplicationService.java:inheritOrGuardDependencies` (renamed `inheritDependencies`), `sameDeclaration` (deleted) and
  its constructor;
  `aidial.settings.json` (built-in and sample); `ResourceDependencyValidator.java` class javadoc (the "user-authored
  ceiling" sentence).
