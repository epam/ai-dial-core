## MODIFIED Requirements

### Requirement: Applications only read through unit roles
An application's per-request key SHALL read through the roles its user's claims match, and SHALL NOT write, approve,
review, manage role assignments, list units or see the units above through them. An explicit resource-dependency
entry granted in the key (resource-dependencies "The initiator's reach") SHALL allow what it grants, writes included.

#### Scenario: Application stays read-only
- **WHEN** the unit `Acme` gives `editor` to a subject matching an application's user
- **THEN** the application's per-request key reads `files/public/Acme/a.txt` with `200`, gets `403` uploading `files/public/Acme/b.txt`, and `GET /v1/user/role-assignments` with it lists no units

#### Scenario: Application neither approves, manages nor sees units above
- **WHEN** the unit `Acme` gives `admin` and its child `Acme/Risk` gives `viewer` to subjects matching an application's user, and a user requests a publication into `public/Acme/`
- **THEN** the application's per-request key gets `403` listing, reading, approving and rejecting the request, reading its review copy and listing the unit's role assignments, and a key whose user holds a role only in `Acme/Risk` gets `403` listing `public/Acme/`

#### Scenario: Granted entry writes in the unit
- **WHEN** the unit `Acme` gives `admin` to the user, and an approved application declaring `files/public/Acme/` with
  `write` is called by the user
- **THEN** the application's key uploads `files/public/Acme/b.txt` with `200`, and approving a pending publication into
  `public/Acme/` with it is answered `403`, while the user's own token approves it
