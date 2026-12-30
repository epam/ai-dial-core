package com.epam.aidial.core.config;

import com.epam.aidial.core.config.databind.JsonArrayToSchemaMapDeserializer;
import com.epam.aidial.core.config.databind.MapToJsonArraySerializer;
import com.epam.aidial.core.config.policy.CostObjectIndex;
import com.epam.aidial.core.config.policy.Policy;
import com.epam.aidial.core.config.policy.PolicyAssignment;
import com.epam.aidial.core.config.policy.PolicyPackage;
import com.epam.aidial.core.config.validation.CatalogPropertiesConformToSchemas;
import com.epam.aidial.core.config.validation.ConformToCatalogMetaSchema;
import com.epam.aidial.core.config.validation.ConformToMetaSchema;
import com.epam.aidial.core.config.validation.CustomApplicationsConformToTypeSchemas;
import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import lombok.Data;

import java.net.URI;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
@CustomApplicationsConformToTypeSchemas(message = "All custom schema-rich applications should conform to their schemas")
@CatalogPropertiesConformToSchemas(message = "All deployments with catalog_schema_id should conform to their catalog schema")
public class Config {
    // maintain the order of routes defined in the config
    // key: route name (file-sourced) or canonical id "routes/<bucket>/<name>" (blob/API-sourced)
    private LinkedHashMap<String, Route> routes = new LinkedHashMap<>();
    // key: deployment id (short name); shared namespace with applications/toolsets/interceptors/routers
    private Map<String, Model> models = Map.of();
    // key: deployment id (short name); shared namespace with models/toolsets/interceptors/routers
    private Map<String, Application> applications = Map.of();
    // key: deployment id (short name); shared namespace with models/applications/interceptors/routers
    private Map<String, ToolSet> toolsets = Map.of();
    // key: deployment id (short name); shared namespace with models/applications/toolsets/interceptors/routers
    private Map<String, Alias> aliases = Map.of();
    // key: raw API key secret (file-sourced) or canonical id "keys/<bucket>/<name>" (blob/API-sourced)
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    private Map<String, Key> keys = new HashMap<>();
    // key: role name (short name); not part of the deployment-id namespace above
    private Map<String, Role> roles = new HashMap<>();
    private Set<Integer> retriableErrorCodes = Set.of();
    // key: deployment id (short name); shared namespace with models/applications/toolsets/routers
    private Map<String, Interceptor> interceptors = Map.of();
    // key: deployment id (short name); shared namespace with models/applications/toolsets/interceptors
    private Map<String, Router> routers = Map.of();
    // key: translator name, as referenced by interfaces.<type>.translator
    private Map<String, Translator> translators = Map.of();
    // key: plugin name (short name)
    private Map<String, Plugin> plugins = Map.of();
    // key: role name; replaces the built-in org unit role of that name, or adds a role
    private Map<String, OrgUnitRole> orgUnitRoles = Map.of();

    // key: path relative to the policies folder, "<costObject>/<name>" or "<name>" for a global policy
    @JsonIgnore
    private Map<String, Policy> policies = Map.of();
    // key: path relative to the assignments folder, "<costObject>/<id>"
    @JsonIgnore
    private Map<String, PolicyAssignment> policyAssignments = Map.of();
    // key: the service account id "sa-<UUID>"; written through /v1/service_accounts only
    @JsonIgnore
    private Map<String, ServiceAccount> serviceAccounts = Map.of();
    // key: package name; a policy's object references a package as "@<name>"
    @JsonIgnore
    private Map<String, PolicyPackage> packages = Map.of();
    // derived from the three maps above; replaced together with them
    @JsonIgnore
    private CostObjectIndex costObjectIndex = CostObjectIndex.EMPTY;

    // key: schema $id (URI string)
    @JsonDeserialize(using = JsonArrayToSchemaMapDeserializer.class)
    @JsonSerialize(using = MapToJsonArraySerializer.class)
    @ConformToMetaSchema(message = "All custom application type schemas should conform to meta schema")
    private Map<String, String> applicationTypeSchemas = Map.of();

    // key: schema $id (URI string)
    @JsonDeserialize(using = JsonArrayToSchemaMapDeserializer.class)
    @JsonSerialize(using = MapToJsonArraySerializer.class)
    @ConformToCatalogMetaSchema(message = "All catalog schemas should conform to the catalog meta schema")
    private Map<String, String> catalogSchemas = Map.of();

    /**
     * Instance-wide BCP-47 default locale: the locale assigned to legacy plain-string
     * displayName/description/intro values, and the fallback locale used across localized fields.
     */
    @JsonAlias({"defaultLocale", "default_locale"})
    private String defaultLocale = "en";

    private List<String> globalInterceptors = List.of();

    // deployment-wide anchor for the DAY/WEEK/MONTH fixed calendar rate-limit windows
    private RateLimitSchedule rateLimitSchedule = new RateLimitSchedule();

    private SpendingLimits spendingLimits = new SpendingLimits();

    private AnalyticsConfig analytics = new AnalyticsConfig();

    // an explicit "analytics": null in a file or a manifest means the default: nobody is secured
    public void setAnalytics(AnalyticsConfig analytics) {
        this.analytics = analytics == null ? new AnalyticsConfig() : analytics;
    }

    @JsonIgnore
    public Deployment selectDeployment(String deploymentId) {
        Application application = applications.get(deploymentId);
        if (application != null) {
            return application;
        }

        Model model = models.get(deploymentId);
        if (model != null) {
            return model;
        }

        ToolSet toolSet = toolsets.get(deploymentId);
        if (toolSet != null) {
            return toolSet;
        }

        Router router = routers.get(deploymentId);
        if (router != null) {
            return router;
        }

        Interceptor interceptor = interceptors.get(deploymentId);
        if (interceptor != null) {
            return interceptor;
        }

        return aliases.get(deploymentId);
    }

    public boolean isDeploymentExists(String deploymentId) {
        return selectDeployment(deploymentId) != null;
    }

    @JsonIgnore
    public String getCustomApplicationSchema(URI schemaId) {
        if (schemaId == null) {
            return null;
        }
        return applicationTypeSchemas.get(schemaId.toString());
    }

    @JsonIgnore
    public String getCatalogSchema(URI schemaId) {
        if (schemaId == null) {
            return null;
        }
        return catalogSchemas.get(schemaId.toString());
    }
}
