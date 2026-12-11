## ADDED Requirements

### Requirement: Applications acting for an admin read every unit
An application's per-request key whose user matches `access.admin.rules` SHALL read every unit's content, list unit
folders in full and their publication rules, attach and hand them on, and create publication requests into them, with
no role assignment. It SHALL NOT write, approve, reject, manage role assignments or list units through that, and the
read rules on public folders under no unit SHALL still decide for it. An empty `access.admin.rules` SHALL make no
application's user an admin here.

#### Scenario: Application of an admin reads the unit
- **WHEN** an admin with no role in the unit `Acme` calls an application, which calls the toolset
  `toolsets/public/Acme/unit-tools` with its per-request key
- **THEN** the MCP call is answered `200`, `GET /v1/metadata/toolsets/public/Acme/` with the key lists the toolset, and
  attaching `files/public/Acme/` with the key is accepted; called by a user with no role in `Acme`, the toolset call
  and the attachment get `403`

#### Scenario: Application of an admin lists unit folders and rules
- **WHEN** an admin with no role in any unit calls an application
- **THEN** `GET /v1/metadata/files/public/` with its key lists `Acme/`, and `POST /v1/ops/publication/rule/list` for
  `public/Acme/` with it is answered `200`

#### Scenario: Application of an admin neither writes nor decides
- **WHEN** an admin with no role in `Acme` calls an application, and a publication request into `public/Acme/` is
  pending
- **THEN** with its key putting `toolsets/public/Acme/app-tools` gets `403`, approving and rejecting the request get
  `403`, adding a role assignment to `Acme` gets `403`, and creating a publication request into `public/Acme/` is
  answered `200`

#### Scenario: Read rules outside units still decide
- **WHEN** the rules of `public/Secret/`, under no unit, let only role `secret` read it, and an admin without that role
  calls an application
- **THEN** reading `files/public/Secret/s.txt` with its key gets `403`, and attaching `files/public/` with it is refused
  with `403`, while before `public/Secret/` existed the same attachment was accepted
