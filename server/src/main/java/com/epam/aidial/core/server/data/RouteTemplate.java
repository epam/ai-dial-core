package com.epam.aidial.core.server.data;

import lombok.Getter;

import java.util.regex.Pattern;

@Getter
public enum RouteTemplate {

    // Anthropic API routes.
    // count_tokens is declared first: both regexes are $-anchored and mutually exclusive today, but
    // keeping the more specific path ahead of the generic one stays correct if a greedy
    // /messages/(?<id>...) route is ever added.
    LLM_MESSAGES_API_COUNT_TOKENS(
            "^/+anthropic/v1/messages/count_tokens$",
            "/anthropic/v1/messages/count_tokens"
    ),
    LLM_MESSAGES_API(
            "^/+anthropic/v1/messages$",
            "/anthropic/v1/messages"
    ),
    LLM_ANTHROPIC_MODEL(
            "^/+anthropic/v1/models/(?<id>.+?)$",
            "/anthropic/v1/models/{id}"
    ),
    LLM_ANTHROPIC_MODELS(
            "^/+anthropic/v1/models$",
            "/anthropic/v1/models"
    ),
    ANTHROPIC_OAUTH_USAGE(
            "^/+anthropic/api/oauth/usage$",
            "/anthropic/api/oauth/usage"
    ),

    // OpenAI API routes
    LLM_CHAT_COMPLETIONS_API(
            "^/+openai/v1/chat/completions$",
            "/openai/v1/chat/completions"
    ),
    LLM_RESPONSES_API(
            "^/+openai/v1/responses$",
            "/openai/v1/responses"
    ),
    LLM_RESPONSES_API_UNVERSIONED(
            "^/+openai/responses$",
            "/openai/responses"
    ),
    LLM_RESPONSES_API_CANCEL(
            "^/+openai/v1/responses/(?<id>[^/]+)/cancel$",
            "/openai/v1/responses/{id}/cancel"
    ),
    LLM_RESPONSES_API_BY_ID(
            "^/+openai/v1/responses/(?<id>[^/]+)$",
            "/openai/v1/responses/{id}"
    ),
    POST_DEPLOYMENT(
            "^/+openai/deployments/(?<id>.+?)/(completions|chat/completions|embeddings)$",
            "/openai/deployments/{id}/{action}"
    ),
    DEPLOYMENT(
            "^/+openai/deployments/(?<id>.+?)$",
            "/openai/deployments/{id}"
    ),
    DEPLOYMENTS(
            "^/+openai/deployments$",
            "/openai/deployments"
    ),

    MODEL(
            "^/+openai/models/(?<id>.+?)$",
            "/openai/models/{id}"
    ),
    MODELS(
            "^/+openai/models$",
            "/openai/models"
    ),
    // one segment: /v1/routers/platform/{path} is the Configuration API (CONFIG_RESOURCE)
    ROUTER(
            "^/+v1/routers/(?<id>[^/]+)$",
            "/v1/routers/{id}"
    ),
    ROUTERS(
            "^/+v1/routers$",
            "/v1/routers"
    ),

    APPLICATION(
            "^/+openai/applications/(?<id>.+?)$",
            "/openai/applications/{id}"
    ),
    APPLICATIONS(
            "^/+openai/applications$",
            "/openai/applications"
    ),

    // V1 API routes
    FILES(
            "^/v1/files/(?<bucket>" + RouteSegments.USER_OR_SERVICE_ACCOUNT_BUCKET + ")/(?<path>.*)$",
            "/v1/files/{bucket}/{path}"
    ),
    FILES_METADATA(
            "^/v1/metadata/files/(?<bucket>" + RouteSegments.USER_OR_SERVICE_ACCOUNT_BUCKET + ")/(?<path>.*)$",
            "/v1/metadata/files/{bucket}/{path}"
    ),

    RESOURCE(
            "^/v1/(conversations|prompts|applications|toolsets)/(?<bucket>" + RouteSegments.USER_OR_SERVICE_ACCOUNT_BUCKET + ")/(?<path>.*)$",
            "/v1/{resourceType}/{bucket}/{path}"
    ),

    // API-managed applications/toolsets in the platform bucket — Configuration-API-shaped CRUD via
    // ConfigResourceController, not the generic RESOURCE route. Registered before RESOURCE in
    // ControllerSelector (first match wins) since RESOURCE's bucket group structurally also matches
    // the literal "platform" segment.
    PLATFORM_APP_TOOLSET_RESOURCE(
            "^/v1/(applications|toolsets)/(?<bucket>platform)/(?<path>.*)$",
            "/v1/{resourceType}/platform/{path}"
    ),
    PLATFORM_APP_TOOLSET_RESOURCE_METADATA(
            "^/v1/metadata/(applications|toolsets)/(?<bucket>platform)/(?<path>.*)$",
            "/v1/metadata/{resourceType}/platform/{path}"
    ),

    // Admin-managed aliases stored in public storage, managed through ConfigResourceController. Any bucket matches so that
    // a bucket other than public answers 404 from EntityBucketBinding; RESOURCE and RESOURCE_METADATA never accept aliases.
    ALIAS_RESOURCE(
            "^/v1/(aliases)/(?<bucket>[a-zA-Z0-9_-]+)/(?<path>.*)$",
            "/v1/aliases/{bucket}/{path}"
    ),
    ALIAS_RESOURCE_METADATA(
            "^/v1/metadata/(aliases)/(?<bucket>[a-zA-Z0-9_-]+)/(?<path>.*)$",
            "/v1/metadata/aliases/{bucket}/{path}"
    ),

    UNIVERSAL_RESOURCE_FILE(
            "^/v1/(?<group>skills|projects)/(?<bucket>" + RouteSegments.USER_OR_SERVICE_ACCOUNT_BUCKET + ")/(?<path>.+?)/files/(?<filePath>.*)$",
            "/v1/{group}/{bucket}/{path}/files/{filePath}"
    ),
    UNIVERSAL_RESOURCE_FILE_METADATA(
            "^/v1/metadata/(?<group>skills|projects)/(?<bucket>" + RouteSegments.USER_OR_SERVICE_ACCOUNT_BUCKET + ")/(?<path>.+?)/files(?:/(?<filePath>.*))?$",
            "/v1/metadata/{group}/{bucket}/{path}/files/{filePath}"
    ),

    // V2 whole-resource (folder-as-resource) routes.
    // The {path} is the resource name and may span multiple segments (e.g. /v2/skills/{bucket}/group/name or /v2/projects/...).
    // The pattern forbids empty segments and a trailing slash (a resource is addressed by name, not as a
    // folder listing), and reserves "/files/" as the single-file delimiter by refusing to cross it; this
    // keeps COMPLEX_RESOURCE and COMPLEX_RESOURCE_FILE mutually exclusive regardless of route order.
    COMPLEX_RESOURCE(
            "^/v2/(?<group>skills|projects)/(?<bucket>" + RouteSegments.USER_OR_SERVICE_ACCOUNT_BUCKET + ")/(?<path>[^/](?:[^/]|/(?=[^/])(?!files/))*)$",
            "/v2/{group}/{bucket}/{path}"
    ),
    // Single-file operations inside a resource. The {path} segment is the resource name (may contain slashes),
    // split from {filePath} at the first "/files/"; {filePath} is the relative file path inside the resource
    // and may itself contain slashes.
    COMPLEX_RESOURCE_FILE(
            "^/v2/(?<group>skills|projects)/(?<bucket>" + RouteSegments.USER_OR_SERVICE_ACCOUNT_BUCKET + ")/(?<path>.+?)/files/(?<filePath>.+)$",
            "/v2/{group}/{bucket}/{path}/files/{filePath}"
    ),
    // A DIAL grouping folder, addressed with a trailing slash: create (PUT) / delete (DELETE) / GET -> 400.
    RESOURCE_FOLDER(
            "^/v2/(?<group>skills|projects)/(?<bucket>" + RouteSegments.USER_OR_SERVICE_ACCOUNT_BUCKET + ")/(?<path>[^/](?:[^/]|/(?=[^/]))*)/$",
            "/v2/{group}/{bucket}/{path}/"
    ),
    // Metadata: files inside a skill's current version. More specific than the children route, so it must
    // be registered first. {filePath} is an optional subfolder to scope the listing.
    COMPLEX_RESOURCE_FILE_METADATA(
            "^/v2/metadata/(?<group>skills|projects)/(?<bucket>" + RouteSegments.USER_OR_SERVICE_ACCOUNT_BUCKET + ")/(?<path>.+?)/files(?:/(?<filePath>.*))?$",
            "/v2/metadata/{group}/{bucket}/{path}/files/{filePath}"
    ),
    // Metadata: classified, enriched children at a grouping level (empty path lists the bucket root).
    COMPLEX_RESOURCE_METADATA(
            "^/v2/metadata/(?<group>skills|projects)/(?<bucket>" + RouteSegments.USER_OR_SERVICE_ACCOUNT_BUCKET + ")/(?<path>.*)$",
            "/v2/metadata/{group}/{bucket}/{path}"
    ),
    RESOURCE_METADATA(
            "^/v1/metadata/(conversations|prompts|applications|toolsets)/(?<bucket>" + RouteSegments.USER_OR_SERVICE_ACCOUNT_BUCKET + ")/(?<path>.*)$",
            "/v1/metadata/{resourceType}/{bucket}/{path}"
    ),

    CONFIG_RESOURCE(
            "^/v1/(models|interceptors|translators|routers|plugins|roles|keys|routes|schemas|catalog_schemas|settings|policies|policy_assignments|service_accounts|packages)"
                    + "/(?<bucket>[a-zA-Z0-9_-]+)/(?<path>.*)$",
            "/v1/{resourceType}/{bucket}/{path}"
    ),

    CONFIG_RESOURCE_METADATA(
            "^/v1/metadata/(models|interceptors|translators|routers|plugins|roles|keys|routes|schemas|catalog_schemas|settings|policies"
                    + "|policy_assignments|service_accounts|packages)"
                    + "/(?<bucket>[a-zA-Z0-9_-]+)/(?<path>.*)$",
            "/v1/metadata/{resourceType}/{bucket}/{path}"
    ),

    // POST on the collection creates a service account; the form with a trailing slash is CONFIG_RESOURCE with an empty path
    SERVICE_ACCOUNT_COLLECTION(
            "^/v1/service_accounts/(?<bucket>[a-zA-Z0-9_-]+)$",
            "/v1/service_accounts/{bucket}"
    ),

    CONFIG_HEALTH(
            "^/v1/admin/health/config$",
            "/v1/admin/health/config"
    ),

    ADMIN_PLUGIN_PROVIDERS(
            "^/v1/admin/plugin-providers$",
            "/v1/admin/plugin-providers"
    ),

    ADMIN_FILE_CONFIG(
            "^/v1/admin/config/file/(?<type>models|interceptors|translators|routers|plugins|roles|keys|routes|schemas|catalog_schemas|settings"
                    + "|applications|toolsets|aliases)(?:/(?<name>.+))?$",
            "/v1/admin/config/file/{type}/{name}"
    ),

    CONFIG_FILE_MIGRATE(
            "^/v1/admin/config/file/migrate$",
            "/v1/admin/config/file/migrate"
    ),

    CONFIG_VALIDATE(
            "^/v1/admin/validate$",
            "/v1/admin/validate"
    ),

    CONFIG_APPLY(
            "^/v1/admin/apply$",
            "/v1/admin/apply"
    ),

    ADMIN_SYSTEM_EXPORT(
            "^/v1/admin/system-export$",
            "/v1/admin/system-export"
    ),

    ADMIN_SYSTEM_IMPORT(
            "^/v1/admin/system-import$",
            "/v1/admin/system-import"
    ),

    BUCKET(
            "^/v1/bucket$",
            "/v1/bucket"
    ),

    // Deployment features
    RATE_RESPONSE(
            "^/+v1/(?<id>.+?)/rate$",
            "/v1/{id}/rate"
    ),
    TOKENIZE(
            "^/+v1/deployments/(?<id>.+?)/tokenize$",
            "/v1/deployments/{id}/tokenize"
    ),
    TRUNCATE_PROMPT(
            "^/+v1/deployments/(?<id>.+?)/truncate_prompt$",
            "/v1/deployments/{id}/truncate_prompt"
    ),
    CONFIGURATION(
            "^/+v1/deployments/(?<id>.+?)/configuration$",
            "/v1/deployments/{id}/configuration"
    ),
    DEPLOYMENT_LIMITS(
            "^/v1/deployments/(?<id>.+?)/limits$",
            "/v1/deployments/{id}/limits"
    ),
    DEPLOYMENT_USAGE(
            "^/v1/deployments/(?<id>.+?)/usage$",
            "/v1/deployments/{id}/usage"
    ),

    DEPLOYMENT_ROUTES(
            "^/+v1/deployments/(?<id>.+)/route(?<routePath>/.+?)$",
            "/v1/deployments/{id}/route/{routePath}"
    ),

    DEPLOYMENT_LISTING(
            "^/+v1/deployments$",
            "/v1/deployments"
    ),

    DEPLOYMENT_NAMES(
            "^/+v1/deployment-names$",
            "/v1/deployment-names"
    ),

    // Operations
    SHARE_RESOURCE_OPERATIONS(
            "^/v1/ops/resource/share/(create|list|discard|revoke|copy)$",
            "/v1/ops/resource/share/{operation}"
    ),
    INVITATIONS(
            "^/v1/invitations$",
            "/v1/invitations"
    ),
    INVITATION(
            "^/v1/invitations/(?<id>[a-zA-Z0-9]+)$",
            "/v1/invitations/{id}"
    ),
    PUBLICATIONS(
            "^/v1/ops/publication/(list|get|create|delete|approve|reject|update)$",
            "/v1/ops/publication/{operation}"
    ),
    PUBLISHED_RESOURCES(
            "^/v1/ops/publication/resource/list$",
            "/v1/ops/publication/resource/list"
    ),
    ORG_UNIT_ROLES(
            "^/v1/org-units/(?<path>[^/].*?)/roles/?$",
            "/v1/org-units/{path}/roles"
    ),
    ORG_UNIT_ROLE_ASSIGNMENTS(
            "^/v1/org-units/(?<path>[^/].*?)/role-assignments/?$",
            "/v1/org-units/{path}/role-assignments"
    ),
    ORG_UNIT_ROLE_ASSIGNMENT(
            "^/v1/org-units/(?<path>[^/].*?)/role-assignments/(?<id>[^/]+)$",
            "/v1/org-units/{path}/role-assignments/{id}"
    ),
    ORG_UNIT(
            "^/v1/org-units/(?<path>[^/].*?)/?$",
            "/v1/org-units/{path}"
    ),
    PUBLICATION_RULES(
            "^/v1/ops/publication/rule/list$",
            "/v1/ops/publication/rule/list"
    ),
    RESOURCE_OPERATIONS(
            "^/v1/ops/resource/(move|copy|subscribe|list-dependencies)$",
            "/v1/ops/resource/{operation}"
    ),
    NOTIFICATIONS(
            "^/v1/ops/notification/(list|delete)$",
            "/v1/ops/notification/{operation}"
    ),

    // Application operations
    APPLICATION_OPERATIONS(
            "^/v1/ops/application/(deploy|undeploy|logs|redeploy)$",
            "/v1/ops/application/{operation}"
    ),

    // Code interpreter
    CODE_INTERPRETER(
            "^/v1/ops/code_interpreter/(open_session|close_session|get_session|execute_code|upload_file|download_file|list_files|transfer_input_file|transfer_output_file)$",
            "/v1/ops/code_interpreter/{operation}"
    ),

    TOOL_SET_CREDENTIALS(
        "^/v1/ops/toolset/(signin|signout)",
        "/v1/ops/toolset/{operation}"
    ),

    TOOL_SET_REPAIR(
        "^/v1/ops/toolset/(?<bucket>" + RouteSegments.USER_OR_SERVICE_ACCOUNT_BUCKET + ")/(?<path>.+)/repair$",
        "/v1/ops/toolset/{bucket}/{path}/repair"
    ),

    EXTERNAL_SERVICE_CREDENTIALS(
        "^/v1/ops/external-service/(signin|signout|credentials|obo-credentials)$",
        "/v1/ops/external-service/{operation}"
    ),

    // External-service definition management (admin/app-owner). appId is a lazy group: static app name
    // or dynamic {bucket}/{path}.
    EXTERNAL_SERVICES_MANAGEMENT(
        "^/v1/applications/(?<appId>.+?)/external-services$",
        "/v1/applications/{appId}/external-services"
    ),
    EXTERNAL_SERVICE_MANAGEMENT(
        "^/v1/applications/(?<appId>.+?)/external-services/(?<id>[^/]+)$",
        "/v1/applications/{appId}/external-services/{id}"
    ),
    // Admin consent for a DIAL-native service: a separate door from sign-in, with its own authorization rule.
    EXTERNAL_SERVICE_CONSENT(
        "^/v1/applications/(?<appId>.+?)/external-services/(?<id>[^/]+)/consent$",
        "/v1/applications/{appId}/external-services/{id}/consent"
    ),

    // Other routes
    CONFIG(
            "^/v1/ops/config/reload$",
            "/v1/ops/config/reload"
    ),
    ADMIN_CONSENT(
            "^/v1/admin-consent/(?<id>.+)$",
            "/v1/admin-consent/{id}"
    ),
    USER_CONSENT(
            "^/v1/consent/(?<id>.+?)$",
            "/v1/consent/{id}"
    ),
    USER_CONSENTS(
            "^/v1/consent$",
            "/v1/consent"
    ),
    USER_INFO(
            "^/v1/user/info$",
            "/v1/user/info"
    ),
    USER_ROLE_ASSIGNMENTS(
            "^/v1/user/role-assignments$",
            "/v1/user/role-assignments"
    ),
    USER_LIMITS(
            "^/v1/user/limits$",
            "/v1/user/limits"
    ),
    USER_USAGE(
            "^/v1/user/usage$",
            "/v1/user/usage"
    ),
    USER_BUDGETS(
            "^/v1/user/budgets$",
            "/v1/user/budgets"
    ),
    USER_DEFAULT_BUDGET(
            "^/v1/user/budgets/default$",
            "/v1/user/budgets/default"
    ),
    // The caller's own offline credentials: status plus the parameters chat needs to start the flow.
    OFFLINE_CREDENTIALS(
            "^/v1/user/offline-credentials$",
            "/v1/user/offline-credentials"
    ),
    OFFLINE_CREDENTIALS_OPERATIONS(
            "^/v1/user/offline-credentials/(signin|signout)$",
            "/v1/user/offline-credentials/{operation}"
    ),
    APP_SCHEMAS(
            "^/v1/application_type_schemas/(schemas|schema|meta_schema)$",
            "/v1/application_type_schemas/{operation}"
    ),
    CATALOG_SCHEMAS(
            "^/v1/catalog_schemas/(schemas|schema|meta_schema)$",
            "/v1/catalog_schemas/{operation}"
    ),
    TOOL_SET(
            "^/+openai/toolsets/(?<id>.+?)$",
            "/openai/toolsets/{id}"
    ),
    TOOL_SETS(
            "^/+openai/toolsets$",
            "/openai/toolsets"
    ),
    TOOL_SET_TOOLS(
            "^/v1/toolset/(?<id>.+?)/tools$",
            "/v1/toolset/{id}/tools"
    ),
    TOOL_SET_ALLOWED_TOOLS(
            "^/v1/toolset/(?<id>.+?)/allowed-tools$",
            "/v1/toolset/{id}/allowed-tools"
    ),
    TOOL_SET_MCP_PROXY(
            "^/v1/toolset/(?<id>.+?)/mcp$",
            "/v1/toolset/{id}/mcp"
    ),
    APPLICATION_MCP_PROXY(
            "^/v1/deployments/(?<id>.+?)/mcp$",
            "/v1/deployments/{id}/mcp"
    ),
    MCP_RESOURCE(
            "^/v1/deployments/(?<id>.+?)/mcp/resources$",
            "/v1/deployments/{id}/mcp/resources"
    ),
    TOOL_SET_PROXY_METADATA(
            "^/\\.well-known/oauth-protected-resource/v1/toolset/(?<id>.+?)/mcp$",
            "/.well-known/oauth-protected-resource/v1/toolset/{id}/mcp"
    ),
    APPLICATION_MCP_PROXY_METADATA(
            "^/\\.well-known/oauth-protected-resource/v1/deployments/(?<id>.+?)/mcp$",
            "/.well-known/oauth-protected-resource/v1/deployments/{id}/mcp"
    ),
    PER_REQUEST_PERMISSION("^/v1/ops/resource/per-request-permissions/(grant|revoke|list)",
            "/v1/ops/resource/per-request-permissions/{operation}"),

    CLIENT_CHANNEL("^/v1/ops/client-channel/(subscribe|report|unsubscribe|interact)",
            "/v1/ops/client-channel/{operation}"),

    // Declared last: {id} spans slashes (resource-backed deployments are addressed by their url), so this
    // template also matches every /v1/deployments/{id}/... path. Path normalization returns the first
    // matching template, hence the more specific ones must stay ahead of it - as must their routes in
    // ControllerSelector.
    DEPLOYMENT_INFO(
            "^/+v1/deployments/(?<id>.+?)$",
            "/v1/deployments/{id}"
    );

    private final Pattern pattern;
    private final String template;

    RouteTemplate(String regex, String template) {
        this.pattern = Pattern.compile(regex);
        this.template = template;
    }

    /**
     * Check if this route template matches the given path
     */
    public boolean matches(String path) {
        return pattern.matcher(path).matches();
    }

    /**
     * Get the normalized template for metrics
     */
    public String getNormalizedPath() {
        return template;
    }

}
