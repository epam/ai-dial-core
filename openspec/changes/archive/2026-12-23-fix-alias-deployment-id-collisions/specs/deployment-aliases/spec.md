## MODIFIED Requirements

### Requirement: Alias names share the deployment namespace
The short name of a config-file or platform alias SHALL NOT be the name of a model, application, toolset,
interceptor or router. Public aliases use their full resource path and do not join this short-name namespace.

#### Scenario: Name clash
- **WHEN** the config file has a model and an alias both named `assistant`
- **THEN** the config file load fails
