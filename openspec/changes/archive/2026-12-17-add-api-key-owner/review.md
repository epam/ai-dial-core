## What shipped

Optional `owner` on keys, with null omitted. Key documentation describes the contact field.

## Verification

- `checkstyleMain checkstyleTest` and existing `ConfigKeyTest`: passed.
- OpenSpec strict validation and OpenAPI generation: passed; CI updates the published schema.

## Drift from design.md

The file-key read endpoint already denies access; the spec preserves that instead of returning `owner` there.

## Not done

No owner-specific tests, at the user's request.
