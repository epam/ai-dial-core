## ADDED Requirements

### Requirement: Handing on a public folder
Handing on a public folder SHALL need the caller to pass the read rules of the folder and of every folder below it
that no org unit owns, a rule counting by its folder path: attaching it to a request or a response, granting `READ` on
it, a schema-rich application's file property, a resource dependency. Otherwise Core SHALL answer `403`, or leave the
folder out of a response's grants. Admins, global readers, a folder the key holds and write-only grants SHALL be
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

#### Scenario: Folder in a deployment's response
- **WHEN** an application's key, issued for that user, calls a model whose response attaches `files/public/pf/`
- **THEN** the call succeeds, and the key gets `403` on `files/public/pf/hidden/h.txt`

#### Scenario: Folder in a schema-rich application's file property
- **WHEN** the user saves an application whose schema-declared file property is `files/public/pf/`
- **THEN** Core answers `403` with body `No read access to file: files/public/pf/`; with `files/public/pf/open/` the
  application is saved

#### Scenario: Rule with nothing behind it
- **WHEN** `public/pf2/team/` keeps its admins-only rule after its last file is deleted, and the user attaches
  `files/public/pf2/`
- **THEN** Core answers `403`, while the user still reads `files/public/pf2/open/o.txt`

#### Scenario: Rule left inside a unit
- **WHEN** org units are on, a rule nobody matches remains on `public/Acme/Risk/` inside unit `Acme/Risk`, and a user
  who holds roles in every unit attaches `files/public/`
- **THEN** the call succeeds
