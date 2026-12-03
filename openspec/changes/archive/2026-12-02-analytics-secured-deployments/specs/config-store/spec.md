# Spec Delta

## MODIFIED Requirements

### Requirement: Admin-managed application fields
For `app_identity`, `allow_user_external_services` and `deploymentSecured` of an application, and `deploymentSecured` of
a toolset, a config-API `PUT` to `applications/platform/...` or `toolsets/platform/...` and an admin apply SHALL take
the body value, absent meaning cleared; an admin Resource-API `PUT` to `public` SHALL take the fields present in the
body and keep the stored value of an absent one. Every other application or toolset write SHALL keep the stored values
on update and drop them on create.

#### Scenario: Omitted fields survive an admin edit
- **WHEN** an admin applied app `applications/public/gov-edit-app` with `app_identity` and
  `allow_user_external_services: true`, then sends `PUT /v1/applications/public/gov-edit-app` without either field
- **THEN** both values are unchanged

#### Scenario: User-bucket write drops them
- **WHEN** a user creates an application in their own bucket with `app_identity` and `allow_user_external_services`
- **THEN** a GET of it contains neither field

#### Scenario: User sets deploymentSecured on their own application
- **WHEN** a user creates application `applications/<own bucket>/my-app` with `deploymentSecured: true`, and a caller
  that is not secured calls it
- **THEN** a GET of it has no `deployment_secured` (the field is left out when `false`), and its analytics row has its
  `request.body`

#### Scenario: User sets deploymentSecured on their own toolset
- **WHEN** a user creates toolset `toolsets/<own bucket>/my-tools` with `deploymentSecured: true`
- **THEN** a GET of it has no `deployment_secured`

#### Scenario: Admin sets deploymentSecured on a public toolset
- **WHEN** an admin sends `PUT /v1/toolsets/public/conf-tools` with `deploymentSecured: true`
- **THEN** a GET of it has `deployment_secured: true`

#### Scenario: User edit keeps an admin's flag
- **WHEN** an admin set `deploymentSecured: true` on `applications/public/conf-app`, and a user allowed to write it
  sends `PUT /v1/applications/public/conf-app` with `deploymentSecured: false`
- **THEN** a GET of it has `deployment_secured: true`
