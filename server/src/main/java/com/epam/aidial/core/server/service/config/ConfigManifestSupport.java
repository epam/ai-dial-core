package com.epam.aidial.core.server.service.config;

import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.GlobalSettings;
import com.epam.aidial.core.config.Interceptor;
import com.epam.aidial.core.config.Key;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.Plugin;
import com.epam.aidial.core.config.Role;
import com.epam.aidial.core.config.Route;
import com.epam.aidial.core.config.Router;
import com.epam.aidial.core.config.ToolSet;
import com.epam.aidial.core.config.Translator;
import com.epam.aidial.core.config.policy.PolicyPackage;
import com.epam.aidial.core.server.config.ConfigPostProcessor;
import com.epam.aidial.core.server.config.MergedConfigStore;
import com.epam.aidial.core.server.config.ValidationWarning;
import com.epam.aidial.core.server.data.config.manifest.AdminApplicationManifest;
import com.epam.aidial.core.server.data.config.manifest.AdminCatalogSchemaManifest;
import com.epam.aidial.core.server.data.config.manifest.AdminInterceptorManifest;
import com.epam.aidial.core.server.data.config.manifest.AdminKeyManifest;
import com.epam.aidial.core.server.data.config.manifest.AdminManifest;
import com.epam.aidial.core.server.data.config.manifest.AdminModelManifest;
import com.epam.aidial.core.server.data.config.manifest.AdminPackageManifest;
import com.epam.aidial.core.server.data.config.manifest.AdminPluginManifest;
import com.epam.aidial.core.server.data.config.manifest.AdminPolicyAssignmentManifest;
import com.epam.aidial.core.server.data.config.manifest.AdminPolicyManifest;
import com.epam.aidial.core.server.data.config.manifest.AdminRoleManifest;
import com.epam.aidial.core.server.data.config.manifest.AdminRouteManifest;
import com.epam.aidial.core.server.data.config.manifest.AdminRouterManifest;
import com.epam.aidial.core.server.data.config.manifest.AdminSchemaManifest;
import com.epam.aidial.core.server.data.config.manifest.AdminSettingsManifest;
import com.epam.aidial.core.server.data.config.manifest.AdminToolSetManifest;
import com.epam.aidial.core.server.data.config.manifest.AdminTranslatorManifest;
import com.epam.aidial.core.server.data.config.manifest.AdminTypedManifest;
import com.epam.aidial.core.server.service.policy.PolicyRecordCodec;
import com.epam.aidial.core.server.service.policy.PolicyService;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.experimental.UtilityClass;
import org.apache.commons.lang3.StringUtils;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.epam.aidial.core.server.service.config.ConfigEntityCodec.BLOB_MAPPER;

/**
 * Manifest-shape helpers shared by {@link ConfigApplyService} (real-apply) and
 * {@link ConfigValidationService} (precheck) — parsing/naming rules, dependency ordering, scratch
 * construction/mutation, and cross-entity validation that neither side owns exclusively.
 */
@UtilityClass
public class ConfigManifestSupport {

    static final String SETTINGS_SINGLETON_NAME = "global";

    public static final Map<String, Integer> DEPENDENCY_ORDER = Map.ofEntries(
            Map.entry("Settings", 0),
            Map.entry("Schema", 1),
            Map.entry("CatalogSchema", 1),
            Map.entry("Plugin", 2),
            Map.entry("Translator", 3),
            Map.entry("Interceptor", 4),
            Map.entry("Router", 5),
            Map.entry("Role", 6),
            Map.entry("Route", 7),
            Map.entry("Model", 8),
            Map.entry("ToolSet", 9),
            Map.entry("Application", 10),
            Map.entry("Package", 11),
            Map.entry("Policy", 12),
            // a key's budget names a policy
            Map.entry("Key", 13),
            Map.entry("PolicyAssignment", 14));

    /**
     * Sorts a manifest list so a kind that other kinds can reference (e.g. {@code Interceptor})
     * is always applied before the kind referencing it (e.g. {@code Model}) — required whenever
     * more than one kind in the same batch/call can cross-reference another by name. Shared by
     * all three admin write/validate endpoints, so the one ordering definition governs each.
     */
    public static final Comparator<AdminManifest> DEPENDENCY_ORDER_COMPARATOR =
            Comparator.comparingInt(entry -> DEPENDENCY_ORDER.getOrDefault(entry.kind(), 99));

    public static final Map<String, String> KIND_URL_SEGMENT = Map.ofEntries(
            Map.entry("Settings", "settings"),
            Map.entry("Schema", "schemas"),
            Map.entry("CatalogSchema", "catalog_schemas"),
            Map.entry("Interceptor", "interceptors"),
            Map.entry("Router", "routers"),
            Map.entry("Translator", "translators"),
            Map.entry("Plugin", "plugins"),
            Map.entry("Role", "roles"),
            Map.entry("Key", "keys"),
            Map.entry("Route", "routes"),
            Map.entry("Model", "models"),
            Map.entry("ToolSet", "toolsets"),
            Map.entry("Application", "applications"),
            Map.entry("Package", "packages"),
            Map.entry("Policy", "policies"),
            Map.entry("PolicyAssignment", "policy_assignments"));

    public static Config newScratch(MergedConfigStore mergedConfigStore) {
        Config live = mergedConfigStore.get();
        Config scratch = new Config();
        if (live != null) {
            scratch.setModels(new HashMap<>(live.getModels()));
            scratch.setInterceptors(new HashMap<>(live.getInterceptors()));
            // a copy: mutateScratch writes into the scratch, never into the live config
            scratch.setRouters(new HashMap<>(live.getRouters()));
            scratch.setTranslators(new HashMap<>(live.getTranslators()));
            scratch.setPlugins(new HashMap<>(live.getPlugins()));
            scratch.setApplicationTypeSchemas(new HashMap<>(live.getApplicationTypeSchemas()));
            scratch.setCatalogSchemas(new HashMap<>(live.getCatalogSchemas()));
            scratch.setApplications(new HashMap<>(live.getApplications()));
            scratch.setToolsets(new HashMap<>(live.getToolsets()));
            // aliases are not written through manifests, but their names are taken: a manifest must not reuse one
            scratch.setAliases(new HashMap<>(live.getAliases()));
            scratch.setRoles(new HashMap<>(live.getRoles()));
            scratch.setKeys(new HashMap<>(live.getKeys()));
            scratch.getRoutes().putAll(live.getRoutes());
            scratch.setGlobalInterceptors(live.getGlobalInterceptors());
            scratch.setRetriableErrorCodes(live.getRetriableErrorCodes());
            scratch.setRateLimitSchedule(live.getRateLimitSchedule());
            scratch.setSpendingLimits(live.getSpendingLimits());
            scratch.setAnalytics(live.getAnalytics());
        }
        return scratch;
    }

    public static void mutateScratch(Config scratch, AdminManifest entry) {
        try {
            ParsedManifest parsed = parseManifest(entry);
            switch (parsed.manifest()) {
                case AdminSettingsManifest settings -> {
                    scratch.setGlobalInterceptors(settings.spec().getGlobalInterceptors());
                    scratch.setRetriableErrorCodes(settings.spec().getRetriableErrorCodes());
                    scratch.setRateLimitSchedule(settings.spec().getRateLimitSchedule());
                    scratch.setSpendingLimits(settings.spec().getSpendingLimits());
                    scratch.setAnalytics(settings.spec().getAnalytics());
                }
                case AdminInterceptorManifest interceptor ->
                        scratch.getInterceptors().put(parsed.name().name(), interceptor.spec());
                case AdminRouterManifest router ->
                        scratch.getRouters().put(parsed.name().name(), router.spec());
                case AdminTranslatorManifest translator ->
                        scratch.getTranslators().put(parsed.name().name(), translator.spec());
                case AdminPluginManifest plugin ->
                        scratch.getPlugins().put(parsed.name().name(), plugin.spec());
                case AdminRoleManifest role ->
                        scratch.getRoles().put(parsed.name().name(), role.spec());
                case AdminRouteManifest route ->
                        scratch.getRoutes().put(route.name(), route.spec());
                case AdminKeyManifest key ->
                        scratch.getKeys().put(key.name(), key.spec());
                case AdminModelManifest model ->
                        scratch.getModels().put(parsed.name().name(), model.spec());
                case AdminApplicationManifest application -> {
                    if (ResourceDescriptor.PLATFORM_BUCKET.equals(parsed.name().bucket())) {
                        scratch.getApplications().put(parsed.name().name(), application.spec());
                    }
                }
                case AdminToolSetManifest toolSet -> {
                    if (ResourceDescriptor.PLATFORM_BUCKET.equals(parsed.name().bucket())) {
                        scratch.getToolsets().put(parsed.name().name(), toolSet.spec());
                    }
                }
                // packages, policies and assignments are not part of the scratch config: a batch sees them through
                // PolicyAssignmentPrecheck
                case AdminPackageManifest policyPackage -> { }
                case AdminPolicyManifest policy -> { }
                case AdminPolicyAssignmentManifest assignment -> { }
                case AdminSchemaManifest schema ->
                        putSchema(scratch.getApplicationTypeSchemas(), schema.spec());
                case AdminCatalogSchemaManifest catalogSchema ->
                        putSchema(scratch.getCatalogSchemas(), catalogSchema.spec());
            }
        } catch (IllegalArgumentException ignored) {
            // Already accounted for in apply path; scratch update is best-effort.
        }
    }

    private static void putSchema(Map<String, String> schemaMap, JsonNode spec) {
        String schemaId = MergedConfigStore.extractSchemaId(spec);
        if (schemaId == null || schemaId.isBlank()) {
            return;
        }
        try {
            schemaMap.put(schemaId, BLOB_MAPPER.writeValueAsString(spec));
        } catch (JsonProcessingException ignored) {
            // Best-effort scratch update, same as the callers above.
        }
    }

    /**
     * Shared by {@link ConfigValidationService#validateOnly} (precheck) and the real-apply
     * {@code applyX} methods on {@link ConfigApplyService}: non-null iff {@code parsed}'s short
     * name is already claimed by a different model/application/interceptor/router/toolset in
     * {@code scratch}. See {@link ConfigPostProcessor#isDeploymentIdTakenByAnotherDeploymentType}.
     */
    static String validateDeploymentIdUniqueness(Config scratch, ResourceTypes type, ParsedName parsed) {
        if (ConfigPostProcessor.isDeploymentIdTakenByAnotherDeploymentType(scratch, type, parsed.name())) {
            return "Deployment ID '" + parsed.name() + "' is already used by a different entity";
        }
        return null;
    }

    /**
     * Shared by {@link ConfigValidationService#validateOnly} (precheck) and
     * {@link ConfigApplyService#applySchema} (real-apply): validates a Schema/CatalogSchema spec
     * and, if it's well-formed, checks its {@code $id} for an in-place change or a collision
     * against a different blob via {@link MergedConfigStore#validateSchemaId}.
     */
    static String validateSchema(JsonNode spec, ParsedName parsed, Config scratch,
                                 ResourceTypes type, ResourceService resourceService) {
        String kindLabel = switch (type) {
            case APP_TYPE_SCHEMA -> "Schema";
            case CATALOG_SCHEMA -> "CatalogSchema";
            default -> throw new IllegalArgumentException("Unexpected schema type: " + type);
        };
        if (!spec.isObject()) {
            return kindLabel + " spec must be a JSON object";
        }
        String schemaId = MergedConfigStore.extractSchemaId(spec);
        if (schemaId == null || schemaId.isBlank()) {
            return kindLabel + " spec must contain a non-blank $id field";
        }
        ResourceDescriptor descriptor = ResourceDescriptorFactory.fromDecoded(
                type, parsed.bucket(), parsed.location(), parsed.name());
        String oldSchemaId = readOldSchemaId(resourceService, descriptor);
        Map<String, String> schemaMap = MergedConfigStore.getSchemaMapOf(scratch, type);
        return MergedConfigStore.validateSchemaId(schemaMap, oldSchemaId != null, schemaId, oldSchemaId);
    }

    private static String readOldSchemaId(ResourceService resourceService, ResourceDescriptor descriptor) {
        String existingBody;
        try {
            existingBody = resourceService.getResource(descriptor);
        } catch (Exception e) {
            // A genuinely missing resource surfaces as null, not an exception — any exception here
            // is a real read failure, so fail closed rather than silently treating it as "no prior $id".
            throw new RuntimeException("Failed to read existing resource: " + descriptor.getUrl());
        }
        if (existingBody == null) {
            return null;
        }
        try {
            return MergedConfigStore.extractSchemaId(BLOB_MAPPER.readTree(existingBody));
        } catch (Exception e) {
            throw new RuntimeException("Failed to parse existing resource: " + descriptor.getUrl());
        }
    }

    record ParsedManifest(AdminTypedManifest manifest, ParsedName name) {
    }

    /**
     * Converts a wire-level {@link AdminManifest} into its typed {@link AdminTypedManifest}
     * counterpart: name parsing first, then entity-spec binding.
     */
    static ParsedManifest parseManifest(AdminManifest entry) {
        ParsedName name = parseName(entry);
        AdminTypedManifest manifest = switch (entry.kind()) {
            case "Settings" -> new AdminSettingsManifest(entry.kind(), entry.name(),
                    ConfigEntityCodec.treeToEntity(entry.spec(), GlobalSettings.class));
            case "Schema" -> new AdminSchemaManifest(entry.kind(), entry.name(), entry.spec());
            case "CatalogSchema" -> new AdminCatalogSchemaManifest(entry.kind(), entry.name(), entry.spec());
            case "Interceptor" -> new AdminInterceptorManifest(entry.kind(), entry.name(),
                    ConfigEntityCodec.treeToEntity(entry.spec(), Interceptor.class));
            case "Router" -> new AdminRouterManifest(entry.kind(), entry.name(),
                    ConfigEntityCodec.treeToEntity(entry.spec(), Router.class));
            case "Translator" -> new AdminTranslatorManifest(entry.kind(), entry.name(),
                    ConfigEntityCodec.treeToEntity(entry.spec(), Translator.class));
            case "Plugin" -> new AdminPluginManifest(entry.kind(), entry.name(),
                    ConfigEntityCodec.treeToEntity(entry.spec(), Plugin.class));
            case "Role" -> new AdminRoleManifest(entry.kind(), entry.name(),
                    ConfigEntityCodec.treeToEntity(entry.spec(), Role.class));
            case "Key" -> new AdminKeyManifest(entry.kind(), entry.name(),
                    ConfigEntityCodec.treeToEntity(entry.spec(), Key.class));
            case "Route" -> new AdminRouteManifest(entry.kind(), entry.name(),
                    ConfigEntityCodec.treeToEntity(entry.spec(), Route.class));
            case "Model" -> new AdminModelManifest(entry.kind(), entry.name(),
                    ConfigEntityCodec.treeToEntity(entry.spec(), Model.class));
            case "ToolSet" -> new AdminToolSetManifest(entry.kind(), entry.name(),
                    ConfigEntityCodec.treeToEntity(entry.spec(), ToolSet.class));
            case "Application" -> new AdminApplicationManifest(entry.kind(), entry.name(),
                    ConfigEntityCodec.treeToEntity(entry.spec(), Application.class));
            case "Package" -> new AdminPackageManifest(entry.kind(), entry.name(),
                    ConfigEntityCodec.treeToEntity(entry.spec(), PolicyPackage.class));
            case "Policy" -> new AdminPolicyManifest(entry.kind(), entry.name(),
                    PolicyRecordCodec.parsePolicy(entry.spec()));
            case "PolicyAssignment" -> new AdminPolicyAssignmentManifest(entry.kind(), entry.name(),
                    PolicyRecordCodec.parseAssignment(entry.spec()));
            default -> throw new IllegalArgumentException("Unknown kind: " + entry.kind());
        };
        return new ParsedManifest(manifest, name);
    }

    /**
     * {@code name} is the canonical resource id ({@code <kind-segment>/<bucket>/<name>}), e.g.
     * {@code models/platform/gpt-4} or {@code applications/public/my-app} — the client picks the
     * bucket explicitly rather than it being implied by {@code kind} alone.
     */
    record ParsedName(String bucket, String location, String name) {}

    private static ParsedName parseName(AdminManifest entry) {
        String segment = KIND_URL_SEGMENT.get(entry.kind());
        if (segment == null) {
            throw new IllegalArgumentException("Unknown kind: " + entry.kind());
        }
        if (StringUtils.isBlank(entry.name())) {
            throw new IllegalArgumentException("Missing or empty 'name'");
        }
        if (entry.spec() == null) {
            throw new IllegalArgumentException("Missing 'spec'");
        }
        String raw = entry.name();
        String prefix = segment + "/";
        if (!raw.startsWith(prefix)) {
            throw new IllegalArgumentException("'name' must start with '" + prefix + "' for kind " + entry.kind());
        }
        String afterSegment = raw.substring(prefix.length());
        int slash = afterSegment.indexOf('/');
        if (slash < 0) {
            throw new IllegalArgumentException(
                    "'name' must include a bucket segment, e.g. '" + prefix + "platform/<name>'");
        }
        String bucket = afterSegment.substring(0, slash);
        String rest = afterSegment.substring(slash + 1);
        if (StringUtils.isBlank(rest)) {
            throw new IllegalArgumentException("'name' is missing the entity name after the bucket segment");
        }

        ResourceTypes policyType = policyTypeOf(entry.kind());
        if (policyType != null && ResourceDescriptor.PLATFORM_BUCKET.equals(bucket)) {
            // one folder level is allowed here, and PolicyService owns the rest of the path rules
            try {
                PolicyService.describe(policyType, rest);
            } catch (HttpException e) {
                throw new IllegalArgumentException(e.getMessage());
            }
            return new ParsedName(ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION, rest);
        }

        if (ResourceDescriptor.PLATFORM_BUCKET.equals(bucket)) {
            if (rest.contains("/")) {
                throw new IllegalArgumentException(
                        "'name' in the platform bucket must not contain nested path segments: " + raw);
            }
            if (!ConfigPostProcessor.ENTITY_NAME_PATTERN.matcher(rest).matches()) {
                throw new IllegalArgumentException(
                        "Invalid entity name segment: must match " + ConfigPostProcessor.ENTITY_NAME_PATTERN.pattern());
            }
            if ("ToolSet".equals(entry.kind()) && !ConfigPostProcessor.isValidToolSetKey(rest)) {
                throw new IllegalArgumentException(
                        "Invalid toolset name segment: must match " + ConfigPostProcessor.resourceKeyPattern());
            }
            return new ParsedName(ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION, rest);
        }

        boolean allowPublicBucket = "Application".equals(entry.kind()) || "ToolSet".equals(entry.kind());
        if (allowPublicBucket && ResourceDescriptor.PUBLIC_BUCKET.equals(bucket)) {
            return new ParsedName(ResourceDescriptor.PUBLIC_BUCKET, ResourceDescriptor.PUBLIC_LOCATION, rest);
        }

        throw new IllegalArgumentException(
                "'name' bucket segment must be 'platform'" + (allowPublicBucket ? " or 'public'" : "")
                        + ", got '" + bucket + "'");
    }

    private static ResourceTypes policyTypeOf(String kind) {
        return switch (kind) {
            case "Policy" -> ResourceTypes.POLICY;
            case "PolicyAssignment" -> ResourceTypes.POLICY_ASSIGNMENT;
            default -> null;
        };
    }

    static String joinWarnings(List<ValidationWarning> warnings) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < warnings.size(); i++) {
            if (i > 0) {
                sb.append("; ");
            }
            ValidationWarning w = warnings.get(i);
            sb.append(w.getField()).append(": ").append(w.getMessage());
        }
        return sb.toString();
    }

    /**
     * Reads the {@code softValidation} query parameter of a config write: absent is {@code false}, {@code true} and
     * {@code false} in any case are themselves, and any other value, an empty one included, is rejected.
     */
    public static boolean parseSoftValidation(String value) {
        if (value == null) {
            return false;
        }
        if ("true".equalsIgnoreCase(value)) {
            return true;
        }
        if ("false".equalsIgnoreCase(value)) {
            return false;
        }
        throw new IllegalArgumentException("Invalid softValidation: expected true or false");
    }
}
