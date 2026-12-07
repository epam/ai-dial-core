## ADDED Requirements

### Requirement: Inheritance of the section
A non-admin write that omits `resource_dependencies` SHALL keep the stored list. A user's write that changes the list
SHALL pass the same shape rules as an admin's; the removed setting `applications.allowUserAuthoredDependencies` SHALL be
ignored where it is still configured.

#### Scenario: Editor leaves the list out
- **WHEN** an org-unit editor PUTs an approved application without `resource_dependencies`
- **THEN** Core answers `200`, and the stored list and the approval are kept

#### Scenario: Editor changes the approved list
- **WHEN** an org-unit editor PUTs an approved application with another list
- **THEN** Core answers `200` and the approval is withdrawn

#### Scenario: Removed setting ignored
- **WHEN** `applications.allowUserAuthoredDependencies` is configured `false` and a user sends
  `PUT /v1/applications/<own bucket>/app` with a valid section and no stored list
- **THEN** Core answers `200`

## REMOVED Requirements

### Requirement: Who may declare resource dependencies
**Reason**: an entry written by a user grants nothing without an administrator's approval or the user's own consent, so
the gate protects nothing ("Inheritance of the section").
**Migration**: None; a configured value is ignored. Where it was `false`, users' writes that change a list are now
accepted.

### Requirement: An omitted or unchanged section is inherited
**Reason**: its rules no longer depend on the setting; they move to "Inheritance of the section", whose scenarios test
inheritance itself.
**Migration**: None; the behaviour is that of today with the setting on.
