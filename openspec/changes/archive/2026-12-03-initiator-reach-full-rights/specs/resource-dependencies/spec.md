## ADDED Requirements

### Requirement: Folder targets that span org units
A folder target that spans org units SHALL keep only the rights the initiator's unit roles give in every unit it spans,
as a grant on the folder reaches them all; the initiator's admin rights SHALL add `READ`.

#### Scenario: Administrator reads a folder spanning units
- **WHEN** org units are on, an admin without a unit role calls an approved application declaring `files/public/`
  (`read`)
- **THEN** the folder is granted and the application reads `files/public/Acme/Risk/r.txt` with its key

#### Scenario: Write on a folder spanning a unit the user only reads
- **WHEN** org units are on, the unit `Acme` gives `editor` and its child `Acme/Risk` gives `viewer` to the user, and an
  approved application declares `files/public/Acme/` with `write` and `required`
- **THEN** the entry is not granted and the call is answered `403`

## MODIFIED Requirements

### Requirement: The initiator's reach
The initiator (the requesting user, or an API key's project) SHALL reach their own bucket, shares with the share's
rights, public resources under the folder rules, org-unit content through their unit roles with writes, and the review
copies they may read. Admin rights SHALL count as `READ` only, when `access.admin.rules` is not empty. Global-reader
rights and the calling key's grants, `appdata` and own definition SHALL NOT count. Folder targets follow "Folder
targets that span org units".

#### Scenario: Public target as far as the user reaches
- **WHEN** an approved application declares `files/public/dep-open/` and `files/public/dep-restricted/` (`read`) and the
  user can read only the first under the folder rules
- **THEN** the application reads the first with its key and gets `403` on the second

#### Scenario: Folder spanning an unreadable unit
- **WHEN** org units are on, an approved application declares `files/public/` (`read`), and a user without a role in
  unit `public/Acme/Risk` calls it, directly or through another application's key
- **THEN** the folder is not granted and the application gets `403` on `files/public/Acme/Risk/r.txt`; once the user
  holds a role in every unit the folder spans, it is granted

#### Scenario: Administrator standing does not reach
- **WHEN** an admin, who may write `prompts/public/dep-smoke/`, calls an approved application declaring that folder and
  `prompts/{current-user}/dep-smoke/`, both with `write`
- **THEN** the application writes into the admin's own folder with its key, and gets `403` in the public folder

#### Scenario: Administrator reads through an entry
- **WHEN** an admin calls an approved application declaring `files/public/dep-read/` with `read`, which the admin's
  rights cover and the folder rules do not, directly or through another application's key
- **THEN** the application reads the folder with its key; with `access.admin.rules` set to `[]` it is not granted

#### Scenario: Global reader standing does not reach
- **WHEN** a user with role `global-reader` calls an approved application declaring `files/<another user's bucket>/gr/`
  (`read`), which the user's own token reads
- **THEN** the entry is not granted and the application gets `403` on `files/<another user's bucket>/gr/a.txt`

#### Scenario: Unit approver reads a review copy through an entry
- **WHEN** org units are on, the unit `Acme` gives `admin` to the user, a publication into `public/Acme/` is pending, and an
  approved application declares the folder of its review copies with `read` and `required`
- **THEN** the call succeeds and the application reads the review copy with its key; a user who reviews nothing gets
  `403` on the call

#### Scenario: Unit editor writes inside a project through an entry
- **WHEN** org units are on, the unit `Acme` gives `editor` to the user, and an approved application declares
  `projects/public/Acme/p/files/refs/` with `write`
- **THEN** the application writes `projects/public/Acme/p/files/refs/a.txt` with its key and gets `403` on
  `projects/public/Acme/p/files/docs/b.txt`

#### Scenario: Unit viewer reads a unit folder
- **WHEN** org units are on, the unit `Acme` gives `viewer` to the user, and an approved application declares
  `files/public/Acme/` with `read` and `required`
- **THEN** the call succeeds and the application reads `files/public/Acme/a.txt` with its key

#### Scenario: Unit editor reaches a unit folder
- **WHEN** org units are on, the unit `Acme` gives `editor` to the user, and an approved application declares
  `files/public/Acme/` with `write`
- **THEN** the application writes `files/public/Acme/b.txt` with its key
