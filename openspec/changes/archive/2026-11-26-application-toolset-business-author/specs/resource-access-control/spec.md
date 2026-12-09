## ADDED Requirements

### Requirement: Author of a published application or toolset
A published application or toolset SHALL keep the `author` of its source, as `GET` and `owner` of its listing entry
report it, whether or not the publication has `displayAuthor`. `displayAuthor` SHALL be only the audit `author` of the
published copy, in `GET /v1/metadata/`.

#### Scenario: Published application keeps its author
- **WHEN** a user saved an application with `"author": "original-dev"`, and an admin approves its publication with
  `"displayAuthor": "dream-team"`
- **THEN** `GET /v1/applications/public/<name>` has `author` `original-dev`, its entry in `GET /openai/applications`
  has `owner` `original-dev`, and `GET /v1/metadata/applications/public/<name>` has `author` `dream-team`

#### Scenario: Published toolset keeps its author
- **WHEN** a user saved a toolset with `"author": "original-dev"`, and an admin approves its publication with
  `"displayAuthor": "dream-team"`
- **THEN** `GET /v1/toolsets/public/<name>` has `author` `original-dev`
