# Review

## What shipped

- Attaching a public folder, granting `READ` on one with `per-request-permissions/grant`, and a resource dependency on
  one need the caller to pass the read rules of the folder and of every folder below it that no org unit owns, by rule
  key; admins, global readers, a folder the key holds and write-only grants are unchanged. The same check covers a
  schema-rich application's folder file property on `PUT` and a folder attached in a deployment's response.
- A dependency target keeps #2445's unit rule (the rights the roles give in every spanned unit, admin adds `READ`); a
  non-admin initiator whom the rules below refuse gets nothing on the folder.
- Docs: `docs/org-units.md`, `docs/dynamic-settings/applications.md`.

## Verification

- `./gradlew checkstyleMain checkstyleTest`: clean.
- `:server:test --tests` for the classes in tasks 1.4, `UniversalFileApiTest` and `CustomApplicationApiTest`: pass.
- The attachment, grant and dependency tests fail on `development`.
- `npx -y @fission-ai/openspec@1.14.3 validate public-folder-rules-below --strict`: valid.

## Drift from design.md

None.

## Not done

- Removing a folder's rules when its content is deleted or unpublished (Risks, "Stale rules").
