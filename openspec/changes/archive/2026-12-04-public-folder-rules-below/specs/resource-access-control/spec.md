## ADDED Requirements

### Requirement: Handing on a public folder
Attaching a public folder to a request, granting `READ` on one with `per-request-permissions/grant`, and a resource
dependency on one SHALL need the caller to pass the read rules of the folder and of every folder below it that no org
unit owns; a rule SHALL count by its folder path, whatever is stored there. Otherwise the attachment and the grant
SHALL be refused with `403`. Admins, global readers, a folder the caller's key holds and write-only grants SHALL be
unaffected.

#### Scenario: Attachment over a folder the rules hide
- **WHEN** `public/pf/hidden/` has rules only admins match and a user attaches `files/public/pf/` to a chat completion,
  with org units off or on
- **THEN** Core answers `403`; attaching `files/public/pf/open/` succeeds, and so does an admin's attachment of
  `files/public/pf/`

#### Scenario: Grant over a folder the rules hide
- **WHEN** an application's key, issued for that user, grants `READ` on `files/public/pf/` to another application
- **THEN** Core answers `403` with body `Access to resource is forbidden: files/public/pf/`; a grant on
  `files/public/pf/open/` succeeds

#### Scenario: Rule with nothing behind it
- **WHEN** `public/pf2/team/` keeps its admins-only rule after its last file is deleted, and the user attaches
  `files/public/pf2/`
- **THEN** Core answers `403`, while the user still reads `files/public/pf2/open/o.txt`

#### Scenario: Rule left inside a unit
- **WHEN** org units are on, a rule nobody matches remains on `public/Acme/Risk/` inside unit `Acme/Risk`, and a user
  who holds roles in every unit attaches `files/public/`
- **THEN** the call succeeds
