# Spec Delta

## ADDED Requirements

### Requirement: Delegated links
An entry with `delegate: true` is a delegated link: a right its holder gives its callers, whatever their rights on
the target. Only a router SHALL hold such entries; router-deployment "Delegated links of a router" states their
rules, in place of "Target of a resource dependency" and "Declarable targets". Core SHALL answer `400`
`Invalid resource dependencies: ` to an application write with such an entry, and one from a config file SHALL add
nothing to the key. `delegate` defaults to `false`.

#### Scenario: Delegated link in an application
- **WHEN** an admin sends `PUT /v1/applications/public/resource-dependency-app` with an entry targeting
  `files/public/policies/` (`read`) and `delegate: true`
- **THEN** Core answers `400` with a message starting `Invalid resource dependencies`

#### Scenario: Delegated link in a config-file application
- **WHEN** an approved config-file application declares `files/public/policies/` with `read` and `delegate: true`, and
  the user can read that folder
- **THEN** the key carries nothing for `files/public/policies/`

#### Scenario: Entry without the field
- **WHEN** an application declares an entry without `delegate`, or with `delegate: false`
- **THEN** the entry is read as before, and `GET` of the application returns it without `delegate`
