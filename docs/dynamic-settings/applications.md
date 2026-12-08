# Dynamic Setting for Applications

In dynamic settings, you can include applications and their parameters you wish to enable in DIAL.

> Refer to [DIAL Admin](https://docs.dialx.ai/tutorials/admin/entities-applications) to learn how to manage apps in DIAL Admin UI.

## applications

A list of deployed applications and their [parameters](#applicationsapplication_name).

* `<application_name>`: A unique application name.

**Example**

```json
"applications": {
        "app1": {},
        "app2": {}
}
```

### applications.<application_name> 

An object containing parameters for each [application](#applications).

> **Effective Parameter Rule**: When `applicationTypeSchemaId` and `applicationProperties` are specified, parameters defined in the corresponding schema will take precedence and will override the corresponding parameters specified in the `application` object.

* `applications.<application_name>.applicationTypeSchemaId`: The identifier of a JSON schema that application is based upon. The shema ID must exist in the DIAL Core config property `applicationTypeSchemas`. Refer to [DIAL Documentation](https://docs.dialx.ai/platform/core/apps#application-types) to learn more about schema-rich apps.
* `applications.<application_name>.applicationProperties`: Properties of a schema-rich application. Specified properties must conform to the JSON schema referenced by `applicationTypeSchemaId`. Refer to [DIAL Documentation](https://docs.dialx.ai/platform/core/apps#application-types) to learn more about schema-rich apps.
* `endpoint`: The application's API endpoint for chat completion requests.
* `baseUrl`: The root URL shared by every `interfaces` entry that declares no `base_url` of its own.
* `interfaces`: A typed alternative to the flat `endpoint`/`responsesEndpoint` fields for declaring routing targets, keyed by interface type. Refer to [applications.<application_name>.interfaces](#applicationsapplication_nameinterfaces).
* `overrideName`: If set, the application is called under this name: the outgoing chat completion request body's `model` field (and the `X-DIAL-OVERRIDE-NAME` header) are rewritten to this value before the request reaches the application's endpoint. Doesn't change routing — only the value the endpoint receives.
* `iconUrl`: A string with URL of the icon to display for the app in the UI.
* `description`: A string with a brief description of the application.
* `intro`: A string with a short introductory/onboarding text for the application, shown to end users separately from `description`.
* `displayName`: A string with the app's name. Display name is shown in all DIAL client UI dropdowns, tables, and logs for identification purposes.
* `displayVersion`: A string with the app's version.
* `inputAttachmentTypes`: A list of allowed [MIME types](https://developer.mozilla.org/en-US/docs/Web/HTTP/Basics_of_HTTP/MIME_types/Common_types) for the input attachments.
* `maxInputAttachments`: Maximum number of input attachments. If `inputAttachmentTypes` is not set, this value is zero. Otherwise, if not specified, the default is unlimited.
* `forwardAuthToken`: A boolean parameter to determine whether the Auth Token should be forwarded from the caller's session to the upstream API call. This enables multi-tenant scenarios or pass-through authentication for downstream services. If this flag is set to `true`, the Http header with authorization token is forwarded to the chat completion endpoint of the application.
* `analyticsSecured` (or `analytics_secured`): A boolean, default `false`. When `true`, the analytics log rows of the calls to the application, of every call it makes with its per-request key, and of the callers above it in the same trace are written without request and response bodies. On a custom application only a DIAL admin sets it: the config file, an admin apply, or an admin `PUT` to `public`; a user's write keeps the stored value, and a new application, a copy, or a move by anyone but a DIAL admin starts without it. Refer to [Secured deployments](analytics.md#secured-deployments).
* `userRoles`: A specific `claim` value provided by a specific IDP in JWT or an [API key role](./keys.md). If not defined, the application is available to all users. Refer to [IDP Configuration](https://docs.dialx.ai/tutorials/devops/auth-and-access-control/configure-idps/overview) to view examples.
* `descriptionKeywords`: A list of keywords describing the application, e.g. `code-gen`, `text2image`.
* `maxRetryAttempts`: The number of times DIAL Core will [retry](https://docs.dialx.ai/platform/core/load-balancer#fallbacks) a connection in case of upstream errors.
* `author`: The application's developer, listed as `owner` in the deployment listings. An application saved through the API without `author` gets the name of the caller: the display name of the user, or the project of the API key. An update without `author` keeps the stored one, and an empty string means the author is anonymous. The name of whoever first stored the application is not affected: `GET /v1/metadata/` reports it as `author`. An application saved before this field was kept shows that name instead.
* `createdAt`: The date of the application creation.
* `updatedAt`: The date of the last application update. 
* `dependencies`: A list of dependent deployments (applications, AI models) which the application may use. Refer to [Managing Authorization in Complex Application Ecosystems](https://docs.dialx.ai/tutorials/developers/apps-development/auth-matrix) to learn more about dependencies.
* `resourceDependencies`: A list of DIAL resources outside the application that it may access on behalf of the calling user, once an administrator approves the list. Refer to [applications.<application_name>.resourceDependencies](#applicationsapplication_nameresourcedependencies).
* `viewerUrl`: A string with URL of the application's [custom viewer UI](https://github.com/epam/ai-dial-chat/tree/development/docs). A custom UI, if enabled, will override the standard DIAL Chat UI.
* `editorUrl`: A string with URL of the application's custom builder UI. Application builder allows DIAL Chat end-users to create instances of apps using a [UI wizards](https://docs.dialx.ai/tutorials/user-guide#application-builder).
* `defaults`: Default parameters are applied if a request doesn't contain them in OpenAI `chat/completions` API call. Used only where the interface entry declares no `defaults` of its own. Refer to [applications.<application_name>.interfaces](#applicationsapplication_nameinterfaces).
* `defaultHeaders`: HTTP headers DIAL Core adds to a request that doesn't already carry them. Refer to [applications.<application_name>.defaultHeaders](#applicationsapplication_namedefaultheaders).
* `interceptors`: A list of local interceptors to be triggered for the given application. Refer to [Interceptors](./interceptors.md) to learn more.
* `mcp`: MCP configuration. Refer to [MCP](#applicationsapplication_namemcp) to learn more.
* `externalServices`: Third-party services the application calls with credentials DIAL Core keeps for it. Refer to [applications.<application_name>.externalServices](#applicationsapplication_nameexternalservices).
* `features`: A list of features supported by the application. Refer to [Features](#applicationsapplication_namefeatures) for more details.
* `routes`: A list of registered routes in the application. Refer to [applications.<application_name>.routes](#applicationsapplication_nameroutes) for more details.

**Example**:

```json
    "applications": {
        "app": {
            "endpoint": "http://localhost:7001/openai/deployments/10k/chat/completions",
            "displayName": "Forecast",
            "iconUrl": "https://host/app.svg",
            "description": "Application that provides forecast",
            "intro": "Get a quick forecast for your data",
            "descriptionKeywords": ["code-gen"],
            "userRoles": [
                "Forecast"
            ],
            "forwardAuthToken": true,
            "features": {
                "rateEndpoint": "http://host/rate",
                "tokenizeEndpoint": "http://host/tokinize",
                "truncatePromptEndpoint": "http://host/truncate",
                "configurationEndpoint": "http://host/configure",
                "systemPromptSupported": false,
                "toolsSupported": false,
                "seedSupported":false,
                "urlAttachmentsSupported": false,
                "folderAttachmentsSupported": false,
                "accessibleByPerRequestKey": true,
                "contentPartsSupported": false
            },
            "maxInputAttachments": 10,
            "inputAttachmentTypes": ["type1", "type2"],
            "defaults": {
                "paramStr": "value",
                "paramBool": true,
                "paramInt": 123,
                "paramFloat": 0.25
            },
            "interceptors": ["interceptor1", "interceptor2", "interceptor3"],
            "mcp": {
                "endpoint": "http://host/mcp",
                "transport": "http",
                "allowedTools": ["tool1", "tolol2"],
                "configDelivery": "meta",
                "forwardPerRequestKey": true
            },
            "routes": {
                "vector_store_query": {
                    "paths": ["/v1/vector_store(/[^/]+)*$"],
                    "rewritePath": true,
                    "methods": ["GET", "HEAD"],
                    "userRoles": ["role1"],
                    "upstreams": [
                        {
                            "endpoint": "http://localhost:9876"
                        },
                        {
                            "endpoint": "http://localhost:9877"
                        }
                    ],
                    "order": 1,
                    "permissions": [
                        "WRITE"
                    ],
                    "attachmentPaths": {
                        "requestBody": [
                            "@.attachments[*].url"
                        ],
                        "responseBody": [
                            "@.result.attachedFiles"
                        ]
                    }
                },
                "rate": {
                    "paths": ["/v1/rate"],
                    "rewritePath": true,
                    "methods": ["GET", "HEAD"],
                    "response": {
                        "status": 200,
                        "body": "OK"
                    },
                    "order": 2
                }
            }
        }
    },
```

#### applications.<application_name>.interfaces

An optional, typed alternative to the flat `endpoint` field. Both shapes are first-class — choose whichever you prefer per application; there is no migration between them.

Unlike `endpoint`, which is forwarded **verbatim**, an `interfaces` entry declares a `base_url` and DIAL Core forwards each request to `base_url` + **the exact ingress path it was received on**. A trailing slash on `base_url` is normalized. If both `interfaces` and `endpoint` are declared for the chat completions interface, `interfaces` takes precedence.

Applications serve the following interface types:

* `openaiChatCompletions`: the Azure OpenAI ChatCompletions API. Peer of `endpoint`.
* `openaiResponses`: the OpenAI Responses API. Peer of `responsesEndpoint`.
* `anthropicMessages`: the Anthropic Messages API.

`interfaces` is the whitelist of what the application serves: an interface it declares with no base URL or plugin — and that no legacy field serves — is answered with `503`.

Each value is an object with the following fields:

* `base_url`: The root URL that the matching ingress path is appended to. Optional — the application-level `baseUrl` serves an entry that omits it.

A base URL may be a plugin URL, `dial-plugin://<plugin_name>` (preview, may change incompatibly): the interface is then answered by that [plugin](plugins.md) inside DIAL Core, with no HTTP request, and checked and charged exactly as one sent over HTTP. A path may follow the name; DIAL Core keeps it in front of the path it appends. A plugin URL with no name is rejected, and so is one in `endpoint` or `responsesEndpoint`, which no plugin serves. A name with no `plugins` entry yet is accepted; requests for the interface answer `502` until the entry exists. Only applications of the platform config (the config files and the `platform` bucket) can name a plugin: a custom application in any other bucket with a plugin URL in its `baseUrl`, an interface's `base_url` or an inline translator's `baseUrl` is rejected with `422`.
* `features`: Non-null fields override application-level `features` for this interface only; all other fields inherit, then Core defaults apply. Explicit `false` and empty arrays override inherited values. See [Features per interface](models.md#features-per-interface).
* `defaultHeaders`: Headers applied to requests for this interface only, laid over the application-level `defaultHeaders`. Refer to [applications.<application_name>.defaultHeaders](#applicationsapplication_namedefaultheaders).
* `defaults`: Body parameters applied to requests for this interface only. Unlike `defaultHeaders`, the two levels are **not** merged: an entry declaring `defaults` states the whole set and **replaces** the application-level `defaults`, so a key it does not name is not defaulted at all. The application-level `defaults` applies only where the entry declares none. Whatever the source, a default is only a fallback — a parameter the request body already carries is never replaced.
* `overridePaths`: Per-operation upstream paths that replace the default "base URL + ingress path" routing, working exactly as they do for models. See [Override paths per interface](models.md#override-paths-per-interface).

**Example**

```json
"applications": {
    "app-via-interfaces": {
        "interfaces": {
            "openaiChatCompletions": { "base_url": "http://localhost:7005" },
            "openaiResponses": { "base_url": "http://localhost:7005" }
        }
    },
    "app-in-core": {
        "interfaces": {
            "openaiChatCompletions": { "base_url": "dial-plugin://my-plugin" }
        }
    }
}
```

#### applications.<application_name>.defaultHeaders

An object of HTTP header names and values DIAL Core adds to a request that does not already carry a header of that name. A header sent by the client always wins, and so does one DIAL Core sets itself (`Api-Key`, `X-DIAL-DEPLOYMENT-ID`, ...). Names are matched case-insensitively.

A default header behaves exactly as if the client had sent it: DIAL Core reads it as part of the incoming request and forwards it to the application under the same rules as a client header. That cuts both ways: a name DIAL Core strips on the way to the application — a hop-by-hop header, `Api-Key`/`x-api-key`, `traceparent`/`tracestate`, or `Authorization` unless `forwardAuthToken` is set — is stripped when it comes from `defaultHeaders` too, even though DIAL Core itself still sees it on the incoming request.

The application-level `defaultHeaders` apply to every interface the application serves. `interfaces.openaiChatCompletions.defaultHeaders` is laid over them for that interface only: a name it repeats is overridden, a new name is added, and every other application-level header still applies.

They are applied once per request, when it enters the application: with `interceptors` configured that is the hop to the first interceptor, from where they travel down the chain. An interceptor's own `defaultHeaders` are applied on the hop that calls it and take precedence over the application's.

**Example**

```json
"applications": {
    "app-with-default-headers": {
        "endpoint": "http://localhost:7001/openai/deployments/10k/chat/completions",
        "defaultHeaders": {
            "x-dial-cache-policy": "cache-priority",
            "x-dial-custom-header": "foo-bar"
        }
    }
}
```

#### applications.<application_name>.features

> **Effective Parameter Rule**: When `applicationTypeSchemaId` and `applicationProperties` are specified, parameters defined in the corresponding schema will take precedence and will override the corresponding parameters specified in the `application` object.

Use `features` to specify additional capabilities of the application. Refer to [DIAL Admin](https://docs.dialx.ai/tutorials/admin/entities-applications#features) to learn more about features and the difference between model and app features. 

The following features are supported:

* `rateEndpoint`: A URL of a custom rate-estimation API to compute cost or quota usage based on your custom logic (e.g. grouping by tenant, complex billing rules). Exposed by DIAL Core as `<deployment name>/rate`.
* `tokenizeEndpoint`: A URL to call a custom tokenization service. Can be used if you require precise, app-wide token counting (for mixed-model or multi-step prompts) that the model adapter can’t provide. Exposed by DIAL Core as `<deployment name>/tokenize`.
* `truncatePromptEndpoint`: A URL to call your own prompt-truncation API. Handy if you implement advanced context-window management (e.g. dynamic summarization) before the actual app call. Exposed by DIAL Core as `<deployment name>/truncate_prompt`.
* `configurationEndpoint`: A URL to fetch JSON Schema describing settings of the application. DIAL Core exposes this endpoint to DIAL clients as `GET v1/deployments/<deployment name>/configuration`. DIAL client must provide a JSON value corresponding to the configuration JSON Schema in a chat completion request in the `custom_fields.configuration` field.
* `systemPromptSupported`: A boolean parameter that enables/disables an initial "system" message injection. Useful for orchestrating multi-step agents where you need to enforce a global policy at the application level. Default is `true`.
* `toolsSupported`: A boolean parameter that enables/disables tools/functions payloads in API calls. Switch on if your application makes external function calls (e.g. calendar lookup, database fetch). Default is `false`.
* `seedSupported`: A boolean parameter that enables/disables the `seed` parameter for reproducible results. Great for testing or deterministic pipelines. Disable to ensure randomized creativity. Default is `false`.
* `urlAttachmentsSupported`: A boolean parameter that enables/disables URL references (images, docs) as attachments in API requests. Must be enabled if your workflow downloads or processes remote assets via URLs. Default is `false`.
* `folderAttachmentsSupported`: A boolean parameter that enables/disables attachments of folders (batching multiple files). Default is `false`.
* `accessibleByPerRequestKey`: A boolean parameter that indicates whether the deployment is accessible using a per-request API key. Default is `true`.
* `contentPartsSupported`: A boolean parameter that indicates whether the deployment supports requests with content parts or not.Default is `false`.
* `consentRequired`: A boolean parameter that indicates whether the application requires user consent before use. An application that declares [`resourceDependencies`](#applicationsapplication_nameresourcedependencies) asks for consent also without it.
* `supportCommentInRateResponse`: A boolean parameters that indicates whether the application supports the field `comment` in rate response payload.
* `reasoningEfforts`: A list of supported `effort` values for chat completions requests (e.g., `low`, `medium`, `high`). An empty list means the deployment does not support the `effort` parameter. Default is `[]`.

**Example**:

```json
"features": {
    "rateEndpoint": "http://host/rate",
    "tokenizeEndpoint": "http://host/tokinize",
    "truncatePromptEndpoint": "http://host/truncate",
    "configurationEndpoint": "http://host/configure",
    "systemPromptSupported": false,
    "toolsSupported": false,
    "seedSupported":false,
    "urlAttachmentsSupported": false,
    "folderAttachmentsSupported": false,
    "accessibleByPerRequestKey": true,
    "contentPartsSupported": false
    },
```

#### applications.<application_name>.mcp

Use `mcp` to specify configuration parameters for Model Context Protocol (MCP) interface for the application.

Supported configuration parameters: 

* `endpoint`: The application's MCP endpoint DIAL Core will use to communicate with application.
* `transport`: Transport used by MCP server for transmitting MCP messages between client and server. `http` by default.
* `allowedTools`: A list of available tools in the MCP server.
* `configDelivery`: Determines how application properties are sent to the MCP server. Choose `Header` to deliver application properties in Http header. Choose `Meta` to include application properties in `_meta` field within the MCP message payload.
* `forwardPerRequestKey`: Set this flag to `true` if you want a per request API key to be forwarded to the MCP Server endpoint allowing it to access files in the DIAL storage.

**Example**:

```json
"mcp": 
{
    "endpoint": "http://host/mcp",
    "transport": "http",
    "allowedTools": ["tool1", "tool2"],
    "configDelivery": "meta",
    "forwardPerRequestKey": true
}
```

#### applications.<application_name>.externalServices

A map of the third-party services the application calls itself, keyed by service id (letters, digits, `-` and `_`). DIAL Core does not send the application's traffic to them: it keeps their sign-in settings and the users' or the application's credentials, and hands a credential to the application on request. In API requests and responses the field is named `external_services`; a single service is also managed through `/v1/applications/{deployment_id}/external-services/{id}`.

Each service is an object with the following fields:

* `display_name`, `description`: Shown to users.
* `auth_settings`: How users sign in to the service. `authentication_type` is one of `OAUTH`, `API_KEY`, `DIAL_NATIVE` or `NONE`.

For `OAUTH`, `auth_settings.discovery_url` is the URL DIAL Core reads OAuth metadata from: an MCP server's URL, an API's URL that publishes [protected resource metadata](https://www.rfc-editor.org/rfc/rfc9728), or the authorization server's issuer URL (most REST APIs: the identity provider publishes [authorization server metadata](https://www.rfc-editor.org/rfc/rfc8414) or OpenID configuration, the API publishes nothing). DIAL Core never sends traffic there. It discovers the same way as for a [toolset](./toolsets.md), so it sends one MCP `initialize` request to that URL when the service is saved; a URL that cannot be reached fails the save. The field is rejected on other authentication types and on toolsets.

An `OAUTH` service gets its client in one of two ways when it is created, or when an existing service is switched to `OAUTH`:

* **Registered by DIAL Core.** Send `discovery_url` and no `client_id` or `client_secret`. DIAL Core finds the authorization server and registers a client with it ([dynamic client registration](https://www.rfc-editor.org/rfc/rfc7591)), listing only the redirect URIs of the static setting `toolsets.security.allowedRedirectUris`, which must be set; the service's own `redirect_uri`, if any, must be one of them. It stores the returned client, the server's `authorization_endpoint` and `token_endpoint`, its scopes, and as `resource` only the one the protected resource metadata names. Such a request must not set `authorization_endpoint`, `token_endpoint`, `resource`, `scopes_supported` or the PKCE fields. Few providers offer open registration (MCP servers often do; Google, Microsoft Entra ID and Salesforce do not); a server that does not is rejected with `400`.
* **Registered by hand.** Send `client_id`, `client_secret`, `authorization_endpoint` and `token_endpoint`. Without `discovery_url` the client is stored as sent and no request leaves DIAL Core. With it, DIAL Core fills a missing `code_challenge_method`, `scopes_supported` and `resource` from the metadata; metadata URLs answering with an error leave them unset, invalid metadata rejects the request with `400`.

DIAL Core generates the [PKCE](https://www.rfc-editor.org/rfc/rfc7636) pair when the authorization server advertises `S256`, or when the request names a `code_challenge_method`, and sends the `code_verifier` in the sign-in token request. Reads return `code_challenge` and `code_challenge_method`; `client_secret` and `code_verifier` are stored encrypted and never returned. An update that keeps the service `OAUTH` keeps every stored OAuth field the request leaves out, so a client may send back what a `GET` returned; a blank `resource` or `discovery_url` clears it, a new `code_challenge_method` replaces the pair and a blank one removes it. A change of `authentication_type` keeps none of them.

Services declared in a config file are never registered by DIAL Core: an `OAUTH` service there needs a complete client (`client_id`, `authorization_endpoint`, `token_endpoint`), or it is dropped with an error in the log.

**Example**

```json
"externalServices": {
    "crm": {
        "display_name": "CRM",
        "auth_settings": {
            "authentication_type": "OAUTH",
            "discovery_url": "https://login.example.com/realms/crm",
            "client_id": "dial-crm",
            "client_secret": "<secret>",
            "authorization_endpoint": "https://login.example.com/realms/crm/protocol/openid-connect/auth",
            "token_endpoint": "https://login.example.com/realms/crm/protocol/openid-connect/token"
        }
    }
}
```

#### applications.<application_name>.resourceDependencies

A list of DIAL resources outside the application — files, prompts, conversations, skills, projects, other applications and toolsets, or folders of them — that the application may read or write on behalf of the user who calls it. In API requests and responses the field is named `resource_dependencies`.

An entry is a request, not a grant: it gives the application no access of its own. On every call DIAL Core checks each entry against what covers it — an administrator's approval of the list, or the calling user's own [consent](#the-users-consent) — and against the calling user's own access:

* the user's own bucket, resources shared with them with the share's rights, and public resources the folder rules let them read, a public folder only when the rules of every folder below it let them read too;
* organization-unit content through their roles in the unit, writes included, and the publication review copies they may read;
* an administrator's rights as read only, and only when `access.admin.rules` is configured and not empty; global-reader rights do not count;
* a public folder that spans organization units only with the rights the user's roles give in every unit it spans (an administrator's rights add read), as a grant on the folder reaches them all.

An entry passes only when the user holds every right it declares; the entries that pass are added to the [per request API key](https://github.com/epam/ai-dial/blob/main/docs/platform/3.core/3.per-request-keys.md) the application receives for that call. An entry the user cannot access, or one that neither an administrator's approval nor the user's consent covers, adds nothing. When the application calls another application, that application's own `resourceDependencies` are checked for the same user.

An administrator approves the list as a whole through the [Admin Consent API](./admin_consent_api.md). The approval covers each entry's `target.url` and `access`, in order: an added, removed or reordered entry, or changed rights, require a new approval. Users may add or change resource dependencies of their applications, under the same shape rules; a user's write that leaves the list out keeps the stored list, a user's change of the list withdraws its approval, and a copy of an application keeps its list. A user's list grants nothing until an administrator approves it or the calling user consents to it. An administrator approves a user's application when it is published, on the publication's review copy; an unpublished application in a user's bucket cannot be approved, even by an administrator who can read it. The former static setting `applications.allowUserAuthoredDependencies` is ignored, with a warning at startup.

The user consent document of an application (`GET /v1/consent/{id}`) lists its entries in `resources` and carries `resourceConsentStatus`: `adminConsented`, and one entry per declared entry, and for a consented star, with `url`, `access` (declared), `consented` (the caller's) and `covered` (what the application gets). The document is returned also when it is accepted; its acceptance follows `features.consentRequired` alone, and a changed list does not ask the deployment consent again.

Resource dependencies are added on chat completion, completion and embedding calls (`/openai/deployments/<deployment name>/...` and `/openai/v1/chat/completions`), Responses API calls (`/openai/v1/responses`, `/openai/responses`), Anthropic Messages calls (`/anthropic/v1/messages`, including `/anthropic/v1/messages/count_tokens`) and MCP calls (`/v1/deployments/<deployment name>/mcp`, for a JSON request body that is an object); application routes, feature endpoints, `/v1/deployments/<deployment name>/mcp/resources` and toolsets do not receive them, and a `required` entry does not fail them. An MCP application receives them only with `mcp.forwardPerRequestKey` set to `true`; otherwise a `required` entry fails the call.

Each entry is an object with the following fields:

* `kind`: Always `dial.resourceLink`.
* `link_id`: The entry identifier, unique within the application.
* `target.url`: The resource or folder: `<type>/{current-user}/<path>` for one in the bucket of whoever calls the application, `<type>/<bucket>/<path>` for a fixed location, or `*`, [the star](#the-star). `<type>` is one of `applications`, `conversations`, `files`, `projects`, `prompts`, `skills`, `toolsets`. A URL ending with `/` is a folder and covers everything inside it. A URL with leading or trailing whitespace is rejected.
* `access`: A non-empty list of `read` and `write`. `write` is not allowed on `applications` and `toolsets`: with it the application could change where the user's applications and toolsets send later calls and stored credentials.
* `required`: If `true`, a call fails with `403` when the entry cannot be granted. Default is `false`: the call goes on without the entry.
* `delegate`: If `true`, the entry is a [delegated link](#delegated-links), not a request. Default is `false`.

An application may declare up to 100 entries, delegated links included. A list that breaks these rules is rejected with `400` when the application is saved through the API; in a config file, an entry with a wrong `kind`, an empty or invalid `access`, `write` on `applications` or `toolsets`, or an invalid `target.url` is never granted.

**Example**

```json
"applications": {
    "app-with-resource-dependencies": {
        "endpoint": "http://localhost:7001/openai/deployments/app/chat/completions",
        "resourceDependencies": [
            {
                "kind": "dial.resourceLink",
                "link_id": "lnk_reports",
                "target": { "url": "files/{current-user}/reports/" },
                "access": ["read", "write"],
                "required": true
            }
        ]
    }
}
```

##### The star

An entry whose `target.url` is `*` stands for everything the calling user can reach, with the user's rights at the moment of each access, limited to the entry's `access`:

```json
{"kind": "dial.resourceLink", "link_id": "all", "target": {"url": "*"}, "access": ["read", "write"]}
```

* The user's reach is the one listed above: their own bucket, shares with the share's rights, public resources under the folder rules, organization-unit content through their roles, the review copies they may read, and an administrator's rights as read only. Global-reader rights do not count.
* On `applications` and `toolsets` the star gives no more than read, so an application cannot change where other users' applications and toolsets send their calls. It never gives the right to share.
* A list holds at most one star, and the star is never a delegated link.
* The star is decided on every request made with the key — carried as `initiatorAccess` when an administrator's approval covers it, as `pendingStar` otherwise: a revocation, a narrowed consent and a withdrawn approval reach the next request, also in a running call. Administrative actions stay with the user's own token: a per request API key never approves, publishes or manages anything, whatever its star.
* A user may consent to the star of any application, whether or not its list declares it, so existing applications reach the user's projects without a change of their stored data.
* For a user's call of an application without a list, or of one whose star (declared or not) no administrator's approval covers when the key is issued, the key carries `pendingStar`, and the star is decided when the application uses the key on a resource the star could add to, with the user's right to call the application checked then. A consent given during a call reaches the running key.

##### The user's consent

A user consents to an application's entries with `POST /v1/consent/{id}` and `{"resourceConsent": {"entries": [{"url": "*", "access": ["read", "write"]}]}}`, with their own token; a per request API key and a project API key cannot. `*` is accepted for any application; any other `url` must be one the application declares, and the rights stay within the declared ones. A decision sets the rights of each URL it names. The body may carry the deployment `consent` too; both are checked before either is written. `{id}` may be an alias: the consent goes to its target, while the user may call through that alias.

An entry is covered by the administrator's approval of the list with the declared rights; for what that does not cover, by the user's consent with the rights both declared and consented. A consent covers only while the user may call the application along the path of the call — directly, or through the alias they called; a delegated link never counts — and only for the application at the same creation time: a deleted and re-created application, a moved or a copied one, is asked again.

`GET /v1/consent` lists the user's consents, with `stale` for one whose application is gone or re-created; `DELETE /v1/consent/{id}` revokes one, by the name the list shows, or only one entry with `?url=<target>`; the id is that name URL-encoded as a path segment, and an id with no record answers 200 and removes nothing. Neither touches the deployment consent.

##### Asking before the start

When a user calls an application with their own token and a `required` star is not covered, Core answers before the application starts, so the client can ask the user. The star is the one of the application that serves the call, or of an application it declares in `dependencies`, at any depth. It counts when the user calls the application directly, through an alias, behind its interceptors (global ones included), or when a router in decision mode picks it as its candidate. Core answers `403` with the code `resource_consent_required` and `applications`, the ids to consent to, as the [error codes](../error_codes.md) describe. A dependency's `required` star blocks the call even when this request would not reach that dependency. The deployment consent (`features.consentRequired`) of the called application is checked first, as before.

The plain `403` `Required resource dependencies are not accessible` stays when a consent of the user would not fix the call:

* an explicit entry is `required` and not covered: only the star is asked about, and the entries are consented to through the API;
* the call is made with an API key, or with a token without a user id, and nobody can consent;
* the user may not call the application with their own rights;
* the application is an MCP application with `forwardPerRequestKey: false`, which gets no key to carry the grant;
* another `required` entry of the same application is not covered;
* the application is a component the chain does not declare in `dependencies`: it fails when the application calls it, as before.
* a router in decision mode is called through an alias, and its candidate has interceptors of its own or is an alias.

A dependency that is gone, or that the user cannot see, is skipped, and the call reaches it only at its own step.

A client reads `applications`, shows each application to the user, and gets the details from `GET /v1/consent/{id}`. When the user agrees, it posts the star to each id with `POST /v1/consent/{id}` and `{"resourceConsent": {"entries": [{"url": "*", "access": ["read", "write"]}]}}`, and sends the same request again. When the document has `accepted: false`, the deployment consent is missing too: post `consent` together with `resourceConsent`. A router stops at the candidate that needs the consent and does not try the next one.

The document of an application with `dependencies` has `dependencyResourceConsentStatus`: for each application of the chain that the user may call, other than the one asked about and its alias target, the same status as `resourceConsentStatus`, keyed by the id to post to (an alias stays an alias) and with the application's name in `application`. An entry in a status has `required: true` when the application declares it `required`, so a client asks only about those.

##### Asking during the call

An application without the star, or with fewer rights than the star could give, can ask the user when it first needs their data:

1. **Refusal.** When the application's per request API key reads, writes or lists one resource through the Resource API (a file, conversation, prompt, application, toolset, skill or project, its metadata, a listing inside a skill or project) and is refused, Core answers `403` with the code `resource_consent_required` and `applications`, the application's id (or the alias it was called by), when the user's consent to the star would allow the access: the user's request was made with their own token (with a user id) and carried a client channel (`X-DIAL-CLIENT-CHANNEL-ID`); the key's star is decided on use (`pendingStar` above: a star an administrator's approval covered when the key was issued is not asked about); the star the application declares (or the star itself when it declares none) could give the rights, which are at most read on applications and toolsets; the user holds them on the resource; the user may call the application; and the user did not say No to it within the last `applications.resourceConsentDeclinePeriod`. Otherwise the answer is the plain `403` of today. Copy, move, attachments, publications, sharing and toolsets never ask.
2. **Question.** The application sends `POST /v1/ops/client-channel/interact` with `{"jsonrpc": "2.0", "method": "resource/consent", "id": "<any>"}` and its key. Core sends it to the client channel of the user's request that started the call — the key carries that channel and passes it to the keys of the applications it calls; their own header never replaces it — under an id Core sets under the application and with `params` `{"application": "<id to consent to>", "path": ["<root>", "...", "<application>"]}`; the application's own id and params are not sent. A question the application asks while one of its questions waits in that channel gets the same id (the waiting question is sent again, and one answer serves every request waiting for it); a later question gets a new id, so a client that remembers answered ids still shows it. `resource/consent` is accepted only from a key that could ask (the conditions of step 1 without the resource, and a star the user's consent does not already cover with every right it could have); one sent with a user's token, with a key whose initiator is an API key, with a key without a channel, by an interceptor, a route or another component that is not the application, without an id, or in a batch gets a JSON-RPC error. Other `interact` methods use the header as before.
3. **Answer.** The client shows the question, gets the details from `GET /v1/consent/{application}`, posts the user's decision with the user's token, and reports the result to the channel: `success` after posting the star, `denied` after posting a No. To say No, it sends `POST /v1/consent/{application}` with `{"resourceDecline": true}` (not together with `resourceConsent`): for `applications.resourceConsentDeclinePeriod` the application's refusals are the plain `403`, and its `resource/consent` is answered `denied` at once, without a question. A consent naming `*` ends the No.
4. **Retry.** After `success` the application repeats the access with the same key; the consent reaches the running key.

Things to know before granting the star or consenting to it:

* A consent survives edits of the application, including its endpoint: an editor of a shared application can change what it does with its users' consent. Sharing an application for writing shares that trust.
* An application with the star reads and writes the user's data, other applications' `appdata` and code-app sources in the user's `files` included, and reads what an administrator reads. An administrator should not run an untrusted application.
* The user's own stored credentials of a toolset are attached when the application calls that toolset.
* A key with the star can pass what it reaches on to the keys it sends further, through per-request grants or attachments; those last until that call ends and do not follow a revocation.
* A star the user's consent covers follows the record, the application's creation time, its current list (a narrowed or a widened one, within the consent) and the user's right to call it on every request, also in a running call. For a star an administrator's approval covers, re-creating the application, losing the right to call it and an administrator's edit of the approved list reach a key already issued only from the next call; a running background job keeps that star until it ends. An explicit entry stays granted on a live key after a revocation.

##### Delegated links

A delegated link lets the application call a deployment that its callers may not call themselves, such as a hidden model. Unlike the other entries, it is a right the application gives its callers by the administrator's authority:

```json
{"kind": "dial.resourceLink", "link_id": "hidden", "target": {"url": "models/platform/hidden-model"}, "delegate": true, "access": ["read"]}
```

* Only an application of the config file or of the `platform` bucket may hold a link. A write of any other application with one answers `400`, an administrator's included.
* A link targets one deployment by its url: `<models|applications|routers|aliases>/platform/<name>`, or `aliases/public/<name>` for a stored alias. It has `access: ["read"]` and no `required`. A write that breaks these rules answers `400`; in a config file such a link grants nothing.
* When the application calls DIAL Core back with the per-request key it received, a link grants the deployment the request names: a call, a feature request, a request for a stored response the deployment created, and its views (`/v1/deployments/<name>`, its limits and usage, and its single-item endpoints such as `/openai/models/<name>`). It does not cover listings, the MCP endpoint, MCP resources or the routes of a linked application.
* A link to a router grants a call of the router; the router grants its own candidates by its own links. A link to an alias grants what the alias grants. A link to an alias of type toolset grants nothing.
* The key acts for the application: anything the application hands it to can use the links while the key lives.
* A link needs no admin consent and is not part of one.
* **Upgrade**: a DIAL Core version without links cannot load an application that declares one. Declare links after every node runs this version, and remove them before a downgrade.
* A config route with the application's name switches its links off, and DIAL Core logs a warning for it.

#### applications.<application_name>.routes

> **Effective Parameter Rule**: When `applicationTypeSchemaId` and `applicationProperties` are specified, parameters defined in the corresponding schema will take precedence and will override the corresponding parameters specified in the `application` object.

A list of registered routes in the application. Refer to [Routes](./routes.md) for more information.

* `applications.<application_name>.routes.<route_name>.userRoles`: Route is accessible by user roles from this list. If not defined, `userRoles` are inherited from the parent application. If defined, they override the `userRoles` of the parent application.
* `applications.<application_name>.routes.<route_name>.response`: A pre-configured route's response. If the `response` is set, DIAL Core returns the response immediately. Available values:  
    - `status`: HTTP status code  
    - `body`: HTTP response body  
* `applications.<application_name>.routes.<route_name>.rewritePath`: A flag indicating that the path to the upstream server will be replaced with the path of the original request if this flag is set to `true`.
* `applications.<application_name>.routes.<route_name>.paths`: A list of paths to match the request's path. If any path is matched, the request will be processed by this route. **Note:** A path can be a plain string or a regular expression.
* `applications.<application_name>.routes.<route_name>.methods`:  A list of HTTP methods supported by this route.
* `applications.<application_name>.routes.<route_name>.upstreams`: A list of upstream servers with parameters:
    * `endpoint`: A route's endpoint.
    * `key`: Your API key.
    * `weight`: Weight for upstream endpoint; positive number represents endpoint capacity, zero or negative disables this endpoint from routing. Default: 1.
    * `tier`: Specifies a tier group for the endpoint. Only positive numbers are allowed. All requests will be routed to endpoints with the highest tier (lowest tier value); other endpoints may be used only if the highest tier endpoints are unavailable. Default: 0 (highest tier). Refer to [load balancing](https://docs.dialx.ai/platform/core/load-balancer) to learn more.
    * `extraData`: Additional metadata containing any information that is passed to the upstream's endpoint. Can be JSON or String.
* `applications.<application_name>.routes.<route_name>.maxRetryAttempts`: Use this parameter to set the **maximum** number of retry attempts if the upstream server returns an unsuccessful response code. The load balancer will try to find another upstream from the list of available upstreams.
* `applications.<application_name>.routes.<route_name>.order`: This parameter determines the order within the application routes. Lower value means higher priority. Cannot be a negative integer. Default: 2^31-1.
* `applications.<application_name>.routes.<route_name>.permissions`: A list of permissions (`READ`, `WRITE`) required for access to the route. Default is an empty list.
* `applications.<application_name>.routes.<route_name>.attachmentPaths`: Use this parameter to specify a list of attachment paths where DIAL Core should look for attachment links.
* `applications.<application_name>.routes.<route_name>.attachmentPaths.requestBody`: This property contains a list of JSON Path strings. DIAL Core will look for attachments in the request body.
* `applications.<application_name>.routes.<route_name>.attachmentPaths.responseBody`: This property contains a list of JSON Path strings. DIAL Core will look for attachments in the response body.

**Example**:

```json
"routes": {
    "vector_store_query": {
        "paths": ["/v1/vector_store(/[^/]+)*$"],
        "rewritePath": true,
        "methods": ["GET", "HEAD"],
        "userRoles": ["role1"],
        "upstreams": [
            {
                "endpoint": "http://localhost:9876"
            },
            {
                "endpoint": "http://localhost:9877"
            }
        ],
        "order": 1,
        "permissions": [
            "WRITE"
        ],
        "attachmentPaths": {
            "requestBody": [
                "@.attachments[*].url"
            ],
            "responseBody": [
                "@.result.attachedFiles"
            ]
        }
    },
    "rate": {
        "paths": ["/v1/rate"],
        "rewritePath": true,
        "methods": ["GET", "HEAD"],
        "response": {
            "status": 200,
            "body": "OK"
        },
        "order": 2
    }
}
```


