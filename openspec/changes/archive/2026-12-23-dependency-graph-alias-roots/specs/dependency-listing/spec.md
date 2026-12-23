## MODIFIED Requirements

### Requirement: The request names the roots
The body SHALL be a JSON object that holds `resources` only: a non-empty list of at most 100 items `{"url": "<resource URL>"}`, and nothing else in an item, because the URL holds the type. Each URL SHALL name an Application, a Model, an Interceptor, a Router, an Alias or a ToolSet, not a folder. An entity that only `aidial.config.json` defines has no URL and cannot be named. The same resource named twice SHALL be listed once.

#### Scenario: Root named twice
- **WHEN** the same Application is named twice in `resources`
- **THEN** `roots` holds one id for it and `nodes` holds it once

#### Scenario: Several roots
- **WHEN** `resources` names two Applications
- **THEN** `roots` holds two ids, in the order of the request

#### Scenario: Model as a root
- **WHEN** an explicit admin names `models/platform/m`, whose `interceptors` names the Interceptor `i`
- **THEN** `roots` is `[0]`, node `0` has `type` `model`, and `edges` holds the edge from the Model to the Interceptor with the pointer `/interceptors/0`

#### Scenario: Interceptor as a root
- **WHEN** an explicit admin names `interceptors/platform/i`, whose `dependencies` names the platform Model `m`
- **THEN** node `0` has `type` `interceptor` and `edges` holds the edge from it to the Model with the pointer `/dependencies/0`

#### Scenario: ToolSet as a root
- **WHEN** a caller names `toolsets/public/t`, whose `icon_url` names an existing public file, and the caller may read the ToolSet
- **THEN** node `0` has `type` `toolset` and `edges` holds the edge from it to the file with the pointer `/icon_url`

#### Scenario: Entity of the file configuration
- **WHEN** an explicit admin names `models/platform/fm` and the Model `fm` is defined only by `aidial.config.json`
- **THEN** the response is `404`, because there is no stored resource at that URL

#### Scenario: Router as a root
- **WHEN** an explicit admin names `routers/platform/r`, whose `resource_dependencies` holds a delegated link to `models/platform/m`, a Model that exists
- **THEN** `roots` is `[0]`, node `0` has `type` `router`, and `edges` holds the edge from the Router to the Model with the pointer `/resource_dependencies/0/target/url`

#### Scenario: Alias as a root
- **WHEN** an explicit admin names `aliases/platform/fast`, whose `target.path` is `models/m`, a Model that exists
- **THEN** `roots` is `[0]`, node `0` has `type` `alias`, and `edges` holds the edge from the Alias to the Model with the pointer `/target/path`

### Requirement: An invalid request is refused with 400
Core SHALL answer `400` for an empty or whitespace-only body, a body that is not valid JSON (text after the JSON included), a field other than `resources`, a missing or empty `resources`, more than 100 items in `resources`, a field other than `url` in an item (a `type` included), a URL that does not parse, a URL of a type that cannot be a root, and a folder. The message SHALL name at most `resources` or the index of an item and say what is wrong with it, and SHALL hold no submitted value.

#### Scenario: Body that is not a selection
- **WHEN** a caller sends no body, a body of only whitespace, a body that is not valid JSON, or `{"resources":[]}`
- **THEN** the response is `400`

#### Scenario: Text after the JSON
- **WHEN** a valid selection is followed by other text
- **THEN** the response is `400` and the message does not contain that text

#### Scenario: Too many roots
- **WHEN** `resources` holds 101 items, whoever the caller is
- **THEN** the response is `400`, no root is read, and the message names `resources` and the limit of 100 and holds no submitted value

#### Scenario: Field that is not part of the request
- **WHEN** the body holds a field besides `resources`, for example `"extra":"sk-abc123"`, or an item holds a `type`
- **THEN** the response is `400` and the message does not contain the submitted value

#### Scenario: Root that is not an Application
- **WHEN** an item's URL names a Prompt, a File, a Skill, a schema or a folder, which are not among the types that can be a root
- **THEN** the response is `400`, the message says that the item must be an Application, a Model, an Interceptor, a Router, an Alias or a ToolSet, and it does not contain the URL

## ADDED Requirements

### Requirement: An Alias is a root by its home
Core SHALL accept a URL of an Alias as a root. A platform Alias (`aliases/platform/<name>`) is a root for an explicit admin only, as every root in `platform/`; any other caller is refused with `403`, whether or not it exists. A public Alias (directly in `aliases/public/`) is a root for a caller who may read it, whatever its `userRoles`. An Alias in a folder of `aliases/public/` or in a user bucket is not a root.

#### Scenario: Public Alias as a root
- **WHEN** a user names `aliases/public/fast`, whose `target.path` is `models/m`, and the user may read it
- **THEN** node `0` has `type` `alias` and `origin` `public`, whatever the `userRoles` of the Alias, and its target is followed

#### Scenario: Platform Alias for a user
- **WHEN** a user names `aliases/platform/fast`
- **THEN** the response is `403`, the same whether or not the resource exists

#### Scenario: Public Alias that does not exist
- **WHEN** a user names `aliases/public/gone`, which does not exist
- **THEN** the response is `404`

#### Scenario: Public Alias that Core ignores
- **WHEN** a caller names `aliases/public/x`, whose body breaks the rules of a stored alias, for example a target that is a router
- **THEN** the response is `404`, because Core ignores such an alias at run time

#### Scenario: Alias that only the file defines
- **WHEN** an explicit admin names `aliases/platform/fa` and only `aidial.config.json` defines the Alias `fa`
- **THEN** the response is `404`, because there is no stored resource at that URL

#### Scenario: Alias in a folder
- **WHEN** a caller names `aliases/public/team/x`
- **THEN** the request is refused: `400` for an explicit admin and `403` for any other caller

#### Scenario: Alias in a user bucket
- **WHEN** a caller names an Alias in a user bucket, which no Alias can be in
- **THEN** the request is refused: `400` for an explicit admin, whose message says that the location does not hold its type, and `403` for any other caller
