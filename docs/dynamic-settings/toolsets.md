# Dynamic Setting for Toolsets

In dynamic settings you can include toolsets and their parameters you wish to enable in DIAL.

## toolsets

A list of deployed DIAL Toolsets and their [parameters](#toolsetstoolset_name): 

* `<toolset_name>` is an unique toolset name.   

### toolsets.<toolset_name>

An object containing parameters for each [toolset](#toolsets).

* `endpoint`: DIAL Toolset API for MCP calls. 
* `iconUrl`: A string with the URL with the icon location to display for the toolset on UI.
* `description`: A brief DIAL toolset description.
* `intro`: A string with a short introductory/onboarding text for the toolset, shown to end users separately from `description`.
* `displayName`: A string with the toolset's name. Display name is shown in all DIAL client UI dropdowns, tables, and logs so operators can quickly identify the toolset.
* `userRoles`: A specific claim value provided by a specific IDP in JWT or an API key role. If not defined, the toolset is available to all users. Refer to [IDP Configuration](https://github.com/epam/ai-dial/blob/main/docs/tutorials/2.devops/2.auth-and-access-control/3.configure-idps/0.overview.md) to view examples.
* `descriptionKeywords`: A list of keywords describes the toolset, e.g. `code-gen`, `text2image`. 
* `maxRetryAttempts`: A max retry attempts to route a single user request to the toolset's endpoint.
* `author`: The toolset's developer, listed as `owner` in the deployment listings. A toolset saved through the API without `author` gets the name of the caller: the display name of the user, or the project of the API key. An update without `author` keeps the stored one, and an empty string means the author is anonymous. The name of whoever first stored the toolset is not affected: `GET /v1/metadata/` reports it as `author`. A toolset saved before this field was kept shows that name instead.
* `createdAt`: The date of the toolset creation. 
* `updatedAt`: The date of the last toolset update. 
* `transport`: A transport supported by MCP server. The available options are: `HTTP` or `SSE`.
* `allowedTools`: A list of available tools in the MCP server.
* `forwardPerRequestKey`: Set this flag to `true` if you want a [per request API key](https://github.com/epam/ai-dial/blob/main/docs/platform/3.core/3.per-request-keys.md) to be forwarded to the toolset endpoint allowing a toolset to access files in the DIAL storage. **Note**: it is not allowed to creaete toolsets with `authType.API_KEY` and `forwardPerRequestKey=true`.
* `forwardAuthToken`: A boolean parameter to determine whether the authorization token should be forwarded from the caller's session to the upstream API call. This enables multi-tenant scenarios or pass-through authentication for downstream services. If this flag is set to `true`, the `Http` header with authorization token is forwarded to the chat completion endpoint of the toolset.
* `analyticsSecured` (or `analytics_secured`): A boolean, default `false`. When `true`, the analytics log rows of the calls to the toolset and of the callers above it in the same trace are written without request and response bodies. On a custom toolset only a DIAL admin sets it: the config file, an admin apply, or an admin `PUT` to `public`; a user's write keeps the stored value, and a new toolset, a copy, or a move by anyone but a DIAL admin starts without it. Refer to [Secured deployments](analytics.md#secured-deployments).
* `provider`: A vendor's name
* `vendorWebsite`: A vendor's (external provider/partner's) website

**Example:**

```json
"toolsets": {
        "git": {
            "transport": "http",
            "endpoint": "http://git-mcp-server/call",
            "allowed_tools": ["branch", "remote"],
            "description": "Git remote tool set",
            "intro": "Browse and manage git remotes and branches"
        }
    },
```
