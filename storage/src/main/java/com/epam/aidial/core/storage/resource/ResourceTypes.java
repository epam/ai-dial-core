package com.epam.aidial.core.storage.resource;

import java.util.Set;
import java.util.concurrent.TimeUnit;

public enum ResourceTypes implements ResourceType {

    FILE("files", false, TimeUnit.MINUTES.toMillis(5)),
    CONVERSATION("conversations", true, TimeUnit.MINUTES.toMillis(5)),
    PROMPT("prompts", true, TimeUnit.MINUTES.toMillis(5)),
    LIMIT("limits", true, TimeUnit.MINUTES.toMillis(5)),
    SHARED_WITH_ME("shared_with_me", true, TimeUnit.MINUTES.toMillis(5)),
    SHARED_BY_ME("shared_by_me", true, TimeUnit.MINUTES.toMillis(5)),
    INVITATION("invitations", true, TimeUnit.MINUTES.toMillis(5)),
    PUBLICATION("publications", true, TimeUnit.MINUTES.toMillis(5)),
    RULES("rules", true, TimeUnit.DAYS.toMillis(30)),
    ORG_UNITS("org_units", true, TimeUnit.DAYS.toMillis(30)),
    API_KEY_DATA("api_key_data", true, TimeUnit.MINUTES.toMillis(5)),
    NOTIFICATION("notifications", true, TimeUnit.MINUTES.toMillis(5)),
    APPLICATION("applications", true, TimeUnit.DAYS.toMillis(30)),
    CODE_INTERPRETER_SESSION("code_interpreter_session", true, TimeUnit.MINUTES.toMillis(5)),
    USER_CONSENT("user_consent", true, TimeUnit.MINUTES.toMillis(5)),
    // not mapped in of(): no Resource API path can address an admin-consent record
    ADMIN_CONSENT("admin_consent", true, TimeUnit.DAYS.toMillis(30)),
    // not mapped in of(): only the user, through /v1/consent, reads or writes their resource consents
    USER_RESOURCE_CONSENT("user_resource_consent", true, TimeUnit.DAYS.toMillis(30)),
    // not mapped in of(): only the user, through /v1/user/budgets/default, reads or writes their default budget
    USER_BUDGET_DEFAULT("user_budget_default", true, TimeUnit.MINUTES.toMillis(5)),
    TOOL_SET("toolsets", true, TimeUnit.DAYS.toMillis(30)),
    CREDENTIALS("credentials", true, TimeUnit.MINUTES.toMillis(5)),
    EXTERNAL_SERVICE("external_services", true, TimeUnit.MINUTES.toMillis(5)),
    ENCRYPTION_KEYS("encryption_keys", true, TimeUnit.MINUTES.toMillis(5)),
    CLIENT_CHANNEL("client_channels", true, TimeUnit.HOURS.toMillis(24)),
    MODEL("models", true, TimeUnit.DAYS.toMillis(30)),
    APP_TYPE_SCHEMA("app_type_schemas", "schemas", true, TimeUnit.DAYS.toMillis(30)),
    CATALOG_SCHEMA("catalog_schemas", true, TimeUnit.DAYS.toMillis(30)),
    INTERCEPTOR("interceptors", true, TimeUnit.DAYS.toMillis(30)),
    ROUTER("routers", true, TimeUnit.DAYS.toMillis(30)),
    TRANSLATOR("translators", true, TimeUnit.DAYS.toMillis(30)),
    PLUGIN("plugins", true, TimeUnit.DAYS.toMillis(30)),
    ROLE("roles", true, TimeUnit.DAYS.toMillis(30)),
    PROJECT_KEY("project_keys", "keys", true, TimeUnit.DAYS.toMillis(30)),
    POLICY("policies", true, TimeUnit.DAYS.toMillis(30)),
    POLICY_ASSIGNMENT("policy_assignments", true, TimeUnit.DAYS.toMillis(30)),
    SERVICE_ACCOUNT("service_accounts", true, TimeUnit.DAYS.toMillis(30)),
    PACKAGE("packages", true, TimeUnit.DAYS.toMillis(30)),
    ROUTE("routes", true, TimeUnit.DAYS.toMillis(30)),
    GLOBAL_SETTINGS("settings", true, TimeUnit.DAYS.toMillis(30)),
    RESPONSE_MAPPING("response_mappings", true, TimeUnit.MINUTES.toMillis(5)),
    SKILL("skills", false, TimeUnit.MINUTES.toMillis(5)),
    BACKGROUND_JOB("background_jobs", true, TimeUnit.MINUTES.toMillis(5)),
    PROJECT("projects", false, TimeUnit.MINUTES.toMillis(5)),
    ALIAS("aliases", true, TimeUnit.DAYS.toMillis(30));

    /**
     * Types published on the resource topic: those the resource subscribe API or the config replicas consume.
     * A new consumer of another type must add it here one release before it starts consuming:
     * pods of a release that does not list the type do not publish it.
     * For {@link #isComplex() complex} types (SKILL, PROJECT) the events are published by the complex resource engine
     * for the logical resource and file URLs, never for its internal marker and version files.
     */
    public static final Set<ResourceType> EVENT_TYPES = Set.of(
            FILE, CONVERSATION, PROMPT, APPLICATION, TOOL_SET,
            MODEL, APP_TYPE_SCHEMA, CATALOG_SCHEMA, INTERCEPTOR, ROUTER, TRANSLATOR, PLUGIN, ROLE, PROJECT_KEY, ROUTE, GLOBAL_SETTINGS,
            POLICY, POLICY_ASSIGNMENT, SERVICE_ACCOUNT, PACKAGE, SKILL, PROJECT, ALIAS);

    private final String group;
    private final String urlSegment;
    private final boolean requireCompression;
    private final long ttl;

    ResourceTypes(String group, boolean requireCompression, long ttl) {
        this(group, group, requireCompression, ttl);
    }

    ResourceTypes(String group, String urlSegment, boolean requireCompression, long ttl) {
        this.group = group;
        this.urlSegment = urlSegment;
        this.requireCompression = requireCompression;
        this.ttl = ttl;
    }

    public static ResourceTypes of(String group) {
        return switch (group) {
            case "files" -> FILE;
            case "conversations" -> CONVERSATION;
            case "prompts" -> PROMPT;
            case "invitations" -> INVITATION;
            case "publications" -> PUBLICATION;
            case "applications" -> APPLICATION;
            case "code_interpreter_session" -> CODE_INTERPRETER_SESSION;
            case "toolsets" -> TOOL_SET;
            case "credentials" -> CREDENTIALS;
            case "encryption_keys" -> ENCRYPTION_KEYS;
            case "models" -> MODEL;
            case "app_type_schemas", "schemas" -> APP_TYPE_SCHEMA;
            case "catalog_schemas" -> CATALOG_SCHEMA;
            case "interceptors" -> INTERCEPTOR;
            case "routers" -> ROUTER;
            case "translators" -> TRANSLATOR;
            case "plugins" -> PLUGIN;
            case "roles" -> ROLE;
            case "project_keys", "keys" -> PROJECT_KEY;
            case "policies" -> POLICY;
            case "policy_assignments" -> POLICY_ASSIGNMENT;
            case "service_accounts" -> SERVICE_ACCOUNT;
            case "packages" -> PACKAGE;
            case "routes" -> ROUTE;
            case "settings" -> GLOBAL_SETTINGS;
            case "response_mappings" -> RESPONSE_MAPPING;
            case "skills" -> SKILL;
            case "projects" -> PROJECT;
            case "aliases" -> ALIAS;
            default -> throw new IllegalArgumentException("Unsupported resource type: " + group);
        };
    }

    @Override
    public String group() {
        return group;
    }

    @Override
    public String urlSegment() {
        return urlSegment;
    }

    @Override
    public boolean requireCompression() {
        return requireCompression;
    }

    @Override
    public boolean isComplex() {
        return this == SKILL || this == PROJECT;
    }

    @Override
    public long ttl() {
        return ttl;
    }


}
