package com.epam.aidial.core.server.service.config;

import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.GlobalSettings;
import com.epam.aidial.core.config.Interceptor;
import com.epam.aidial.core.config.Key;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.Plugin;
import com.epam.aidial.core.config.Route;
import com.epam.aidial.core.config.Router;
import com.epam.aidial.core.config.ToolSet;
import com.epam.aidial.core.config.Translator;
import com.epam.aidial.core.config.policy.PolicyAssignmentValidator;
import com.epam.aidial.core.server.config.ConfigPostProcessor;
import com.epam.aidial.core.server.config.EntityChange;
import com.epam.aidial.core.server.config.KeyValidator;
import com.epam.aidial.core.server.config.MergedConfigStore;
import com.epam.aidial.core.server.config.SecretFieldProcessor;
import com.epam.aidial.core.server.config.ValidationWarning;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.config.manifest.AdminApplicationManifest;
import com.epam.aidial.core.server.data.config.manifest.AdminApplyStatus;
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
import com.epam.aidial.core.server.security.ApiKeyStore;
import com.epam.aidial.core.server.security.KeyUid;
import com.epam.aidial.core.server.service.AdminManagedFieldsWriteMode;
import com.epam.aidial.core.server.service.ApplicationSchemaService;
import com.epam.aidial.core.server.service.ApplicationService;
import com.epam.aidial.core.server.service.CatalogSchemaService;
import com.epam.aidial.core.server.service.ResourceDependencyValidator;
import com.epam.aidial.core.server.service.ToolSetService;
import com.epam.aidial.core.server.service.config.ConfigManifestSupport.ParsedName;
import com.epam.aidial.core.server.service.policy.PolicyService;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.server.util.UpstreamExtraDataMerger;
import com.epam.aidial.core.server.validation.ValidationUtil;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import com.epam.aidial.core.storage.util.EtagHeader;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.epam.aidial.core.server.service.config.ConfigEntityCodec.BLOB_MAPPER;

/**
 * Real-apply engine behind the write phase of {@code /v1/admin/apply} and
 * {@code /v1/admin/config/file/migrate} — writes each config entity to blob storage directly or
 * via {@link ApplicationService}/{@link ToolSetService}. Shares its precheck validation with
 * {@link ConfigValidationService} and manifest-shape helpers (parsing, scratch, dependency
 * ordering) with {@link ConfigManifestSupport}.
 */
@Slf4j
public class ConfigApplyService {

    private final MergedConfigStore mergedConfigStore;
    private final ResourceService resourceService;
    private final SecretFieldProcessor secretFieldProcessor;
    private final boolean softValidation;
    private final ApiKeyStore apiKeyStore;
    private final ApplicationService applicationService;
    private final ToolSetService toolSetService;
    private final CatalogSchemaService catalogSchemaService;
    private final ApplicationSchemaService applicationSchemaService;
    private final PolicyService policyService;

    public ConfigApplyService(MergedConfigStore mergedConfigStore,
                              ResourceService resourceService,
                              SecretFieldProcessor secretFieldProcessor,
                              boolean softValidation,
                              ApiKeyStore apiKeyStore,
                              ApplicationService applicationService,
                              ToolSetService toolSetService,
                              CatalogSchemaService catalogSchemaService,
                              ApplicationSchemaService applicationSchemaService) {
        this.mergedConfigStore = mergedConfigStore;
        this.resourceService = resourceService;
        this.secretFieldProcessor = secretFieldProcessor;
        this.softValidation = softValidation;
        this.apiKeyStore = apiKeyStore;
        this.applicationService = applicationService;
        this.toolSetService = toolSetService;
        this.catalogSchemaService = catalogSchemaService;
        this.applicationSchemaService = applicationSchemaService;
        this.policyService = new PolicyService(resourceService);
    }

    /**
     * Applies each entry via {@link #applySingle}, mutating {@code scratch} after every success so
     * later entries in the same list see earlier ones, then flushes every in-memory change as a
     * single partial-update swap. Shared by the real-apply phase of {@code /v1/admin/apply} and by
     * {@code /v1/admin/config/file/migrate}, which builds its own entry list and scratch (with any
     * shadowed file entries already removed) before calling this. {@code author} is the calling admin's display
     * name: the audit author of what the batch creates and the default {@code author} of an application or toolset.
     */
    public List<EntityResult> applyEntries(List<AdminManifest> entries, Config scratch, String author) {
        return applyEntries(entries, scratch, true, author);
    }

    /**
     * @param isBudgetRequiredByMode whether a key needs a budget while spending limits are on; a file migration moves
     *                               a key as it is, so it passes {@code false}
     */
    public List<EntityResult> applyEntries(List<AdminManifest> entries, Config scratch, boolean isBudgetRequiredByMode,
                                           String author) {
        List<EntityResult> results = new ArrayList<>();
        // Collect partial-update changes per applied entity; flush as one applyBatch
        // after the apply loop so the merged Config swap happens once, after all blobs are written.
        List<EntityChange> pendingChanges = new ArrayList<>();
        GlobalSettings pendingSettings = null;
        boolean anyApplied = false;
        for (AdminManifest entry : entries) {
            EntityResult result;
            ConfigManifestSupport.ParsedManifest parsed = null;
            try {
                parsed = ConfigManifestSupport.parseManifest(entry);
                result = applySingle(parsed, scratch, pendingChanges, isBudgetRequiredByMode, author);
            } catch (Exception ex) {
                result = new EntityResult(entry.name(), AdminApplyStatus.FAILED, ex.getMessage());
            }
            results.add(result);
            if (AdminApplyStatus.APPLIED.equals(result.status()) || AdminApplyStatus.APPLIED_INVALID.equals(result.status())) {
                anyApplied = true;
                ConfigManifestSupport.mutateScratch(scratch, entry);
                if (parsed.manifest() instanceof AdminSettingsManifest settings) {
                    pendingSettings = settings.spec();
                }
            }
        }
        if (anyApplied) {
            if (!pendingChanges.isEmpty()) {
                Map<String, String> failures = mergedConfigStore.applyBatch(pendingChanges);
                // Blobs are already written; if the in-memory swap of any entity failed (e.g. an
                // assignment whose policy another pod wrote and whose replica event has not arrived
                // yet, or an unforeseen type coercion error not caught by precheck) the merged Config
                // diverges from blob. This pod ignores the replica events of its own writes, so request
                // a full rebuild to converge instead of waiting for the next periodic one.
                failures.forEach((id, reason) ->
                        log.warn("Partial-update swap failed for {} after blob put: {}", id, reason));
                if (!failures.isEmpty()) {
                    mergedConfigStore.requestRebuild();
                }
            }
            if (pendingSettings != null) {
                mergedConfigStore.applySettingsWrite(pendingSettings);
            }
        }
        return results;
    }

    private EntityResult applySingle(ConfigManifestSupport.ParsedManifest parsed, Config scratch, List<EntityChange> pending,
                                     boolean isBudgetRequiredByMode, String author) {
        String id = parsed.manifest().name();
        return switch (parsed.manifest()) {
            case AdminSettingsManifest settings -> applySettings(settings.spec(), id, parsed.name(), author);
            case AdminSchemaManifest schema ->
                    applySchema(schema.spec(), id, parsed.name(), pending, ResourceTypes.APP_TYPE_SCHEMA, scratch, author);
            case AdminCatalogSchemaManifest catalogSchema ->
                    applySchema(catalogSchema.spec(), id, parsed.name(), pending, ResourceTypes.CATALOG_SCHEMA, scratch, author);
            case AdminInterceptorManifest interceptor ->
                    applyManagedEntity(interceptor.spec(), id, parsed.name(), ResourceTypes.INTERCEPTOR, scratch, pending, author);
            case AdminRouterManifest router ->
                    applyManagedEntity(router.spec(), id, parsed.name(), ResourceTypes.ROUTER, scratch, pending, author);
            case AdminTranslatorManifest translator ->
                    applyTranslator(translator.spec(), id, parsed.name(), pending, author);
            case AdminPluginManifest plugin -> applyPlugin(plugin.spec(), id, parsed.name(), pending, author);
            case AdminRoleManifest role ->
                    applyManagedEntity(role.spec(), id, parsed.name(), ResourceTypes.ROLE, scratch, pending, author);
            case AdminRouteManifest route ->
                    applyManagedEntity(route.spec(), id, parsed.name(), ResourceTypes.ROUTE, scratch, pending, author);
            case AdminKeyManifest key ->
                    applyKey(key.spec(), id, parsed.name(), scratch, pending, isBudgetRequiredByMode, author);
            case AdminModelManifest model ->
                    applyModel(model.spec(), id, parsed.name(), scratch, pending, author);
            case AdminToolSetManifest toolSet ->
                    applyToolSet(toolSet.spec(), id, parsed.name(), scratch, pending, author);
            case AdminApplicationManifest application ->
                    applyApplication(application.spec(), id, parsed.name(), scratch, pending, author);
            case AdminPackageManifest policyPackage -> {
                String error = PolicyAssignmentValidator.validatePackageName(parsed.name().name());
                if (error == null) {
                    error = PolicyAssignmentValidator.validatePackage(policyPackage.spec());
                }
                yield error != null
                        ? new EntityResult(id, AdminApplyStatus.FAILED, error)
                        : applyManagedEntity(policyPackage.spec(), id, parsed.name(), ResourceTypes.PACKAGE, scratch, pending, author);
            }
            case AdminPolicyManifest policy -> {
                ResourceItemMetadata meta = policyService.putPolicy(parsed.name().name(), policy.spec(), EtagHeader.ANY, author);
                pending.add(new EntityChange(ResourceTypes.POLICY,
                        MergedConfigStore.resolveMapKeyFor(PolicyService.describe(ResourceTypes.POLICY, parsed.name().name())), policy.spec(),
                        meta.getUpdatedAt()));
                yield new EntityResult(id, AdminApplyStatus.APPLIED, null);
            }
            case AdminPolicyAssignmentManifest assignment -> {
                ResourceItemMetadata meta = policyService.putAssignment(parsed.name().name(), assignment.spec(), EtagHeader.ANY, author);
                pending.add(new EntityChange(ResourceTypes.POLICY_ASSIGNMENT,
                        MergedConfigStore.resolveMapKeyFor(PolicyService.describe(ResourceTypes.POLICY_ASSIGNMENT, parsed.name().name())),
                        assignment.spec(), meta.getUpdatedAt()));
                yield new EntityResult(id, AdminApplyStatus.APPLIED, null);
            }
        };
    }

    private EntityResult applySettings(GlobalSettings settings, String id, ParsedName parsed, String author) {
        if (!ConfigManifestSupport.SETTINGS_SINGLETON_NAME.equals(parsed.name())) {
            return new EntityResult(id, AdminApplyStatus.FAILED, "Settings name must be 'global'");
        }
        ValidationUtil.validate(settings);
        String enforceBlocker = mergedConfigStore.findEnforceBlocker(settings);
        if (enforceBlocker != null) {
            return new EntityResult(id, AdminApplyStatus.FAILED, enforceBlocker);
        }
        ResourceDescriptor descriptor = ResourceDescriptorFactory.fromDecoded(
                ResourceTypes.GLOBAL_SETTINGS, parsed.bucket(), parsed.location(), parsed.name());
        String blobBody = ConfigEntityCodec.serializeForBlob(settings);
        resourceService.putResource(descriptor, blobBody, EtagHeader.ANY, author);
        return new EntityResult(id, AdminApplyStatus.APPLIED, null);
    }

    private EntityResult applySchema(JsonNode spec, String id, ParsedName parsed, List<EntityChange> pending,
                                     ResourceTypes type, Config scratch, String author) {
        String validationError = ConfigManifestSupport.validateSchema(spec, parsed, scratch, type, resourceService);
        if (validationError != null) {
            return new EntityResult(id, AdminApplyStatus.FAILED, validationError);
        }
        String schemaId = MergedConfigStore.extractSchemaId(spec);
        ResourceDescriptor descriptor = ResourceDescriptorFactory.fromDecoded(
                type, parsed.bucket(), parsed.location(), parsed.name());
        String blobBody;
        try {
            blobBody = BLOB_MAPPER.writeValueAsString(spec);
        } catch (JsonProcessingException e) {
            // Drop e.getOriginalMessage() — it can echo verbatim schema content (potentially
            // submitted secrets). Surface a generic failure tied to the entity id.
            return new EntityResult(id, AdminApplyStatus.FAILED, "Failed to serialize schema for " + id);
        }
        Map<String, String> eventMetadata = Map.of("$id", schemaId);
        resourceService.putResource(descriptor, blobBody, EtagHeader.ANY, author, true, eventMetadata);
        pending.add(new EntityChange(type, schemaId, spec));
        return new EntityResult(id, AdminApplyStatus.APPLIED, null);
    }

    private <T> EntityResult applyManagedEntity(T entity, String id, ParsedName parsed,
                                                ResourceTypes type, Config scratch, List<EntityChange> pending, String author) {
        ResourceDescriptor descriptor = ResourceDescriptorFactory.fromDecoded(
                type, parsed.bucket(), parsed.location(), parsed.name());
        /// Deployment-id uniqueness only applies to INTERCEPTOR and ROUTER here — ROLE/ROUTE aren't deployments
        // resolved through Config.selectDeployment, so they don't share the short-name namespace.
        if (type == ResourceTypes.INTERCEPTOR) {
            List<ValidationWarning> warnings = new ArrayList<>();
            ConfigPostProcessor.validateInterfaces((Interceptor) entity, warnings);
            if (!warnings.isEmpty()) {
                return new EntityResult(id, AdminApplyStatus.FAILED, ConfigManifestSupport.joinWarnings(warnings));
            }
            String dupError = ConfigManifestSupport.validateDeploymentIdUniqueness(scratch, type, parsed);
            if (dupError != null) {
                return new EntityResult(id, AdminApplyStatus.FAILED, dupError);
            }
        }
        if (type == ResourceTypes.ROUTER) {
            List<ValidationWarning> warnings = applicationSchemaService.validateRouter(scratch, parsed.name(), (Router) entity);
            if (!warnings.isEmpty()) {
                return new EntityResult(id, AdminApplyStatus.FAILED, ConfigManifestSupport.joinWarnings(warnings));
            }
            String dupError = ConfigManifestSupport.validateDeploymentIdUniqueness(scratch, type, parsed);
            if (dupError != null) {
                return new EntityResult(id, AdminApplyStatus.FAILED, dupError);
            }
        }
        if (type == ResourceTypes.ROUTE) {
            List<ValidationWarning> warnings = new ArrayList<>();
            ConfigPostProcessor.validateRouteInvariants((Route) entity, warnings);
            if (!warnings.isEmpty()) {
                return new EntityResult(id, AdminApplyStatus.FAILED, ConfigManifestSupport.joinWarnings(warnings));
            }
        }
        secretFieldProcessor.encryptFields(entity, descriptor);
        String blobBody = ConfigEntityCodec.serializeForBlob(entity);
        ResourceItemMetadata meta = resourceService.putResource(descriptor, blobBody, EtagHeader.ANY, author);
        // decrypt-in-place so partial-update receives plaintext upstream secrets.
        secretFieldProcessor.decryptFields(entity, descriptor);
        pending.add(new EntityChange(type, MergedConfigStore.resolveMapKeyFor(descriptor), entity, meta.getUpdatedAt()));
        return new EntityResult(id, AdminApplyStatus.APPLIED, null);
    }

    private EntityResult applyTranslator(Translator translator, String id, ParsedName parsed, List<EntityChange> pending, String author) {
        List<ValidationWarning> warnings = new ArrayList<>();
        ConfigPostProcessor.validateTranslator(id, translator, warnings);
        if (!warnings.isEmpty()) {
            return new EntityResult(id, AdminApplyStatus.FAILED, ConfigManifestSupport.joinWarnings(warnings));
        }
        ResourceDescriptor descriptor = ResourceDescriptorFactory.fromDecoded(
                ResourceTypes.TRANSLATOR, parsed.bucket(), parsed.location(), parsed.name());
        String blobBody = ConfigEntityCodec.serializeForBlob(translator);
        resourceService.putResource(descriptor, blobBody, EtagHeader.ANY, author);
        pending.add(new EntityChange(ResourceTypes.TRANSLATOR, MergedConfigStore.resolveMapKeyFor(descriptor), translator));
        return new EntityResult(id, AdminApplyStatus.APPLIED, null);
    }

    private EntityResult applyPlugin(Plugin plugin, String id, ParsedName parsed, List<EntityChange> pending, String author) {
        List<ValidationWarning> warnings = new ArrayList<>();
        ConfigPostProcessor.validatePlugin(id, plugin, mergedConfigStore.getPluginRegistry(), true, warnings);
        // Without a provider the unknown id is the only warning: a dangling reference, soft-tolerable as a model's
        boolean softFailure = mergedConfigStore.getPluginRegistry().get(plugin.getPluginId()) == null;
        if (!warnings.isEmpty() && !(softFailure && softValidation)) {
            return new EntityResult(id, AdminApplyStatus.FAILED, ConfigManifestSupport.joinWarnings(warnings));
        }
        ResourceDescriptor descriptor = ResourceDescriptorFactory.fromDecoded(
                ResourceTypes.PLUGIN, parsed.bucket(), parsed.location(), parsed.name());
        resourceService.putResource(descriptor, ConfigEntityCodec.serializeForBlob(plugin), EtagHeader.ANY, author);
        pending.add(new EntityChange(ResourceTypes.PLUGIN, MergedConfigStore.resolveMapKeyFor(descriptor), plugin));
        return new EntityResult(id, softFailure ? AdminApplyStatus.APPLIED_INVALID : AdminApplyStatus.APPLIED, null);
    }

    private EntityResult applyKey(Key key, String id, ParsedName parsed, Config scratch, List<EntityChange> pending,
                                  boolean isBudgetRequiredByMode, String author) {
        String validationError = KeyValidator.validateRequiredFields(key);
        if (validationError != null) {
            return new EntityResult(id, AdminApplyStatus.FAILED, validationError);
        }
        ResourceDescriptor descriptor = ResourceDescriptorFactory.fromDecoded(
                ResourceTypes.PROJECT_KEY, parsed.bucket(), parsed.location(), parsed.name());
        String secret = key.getKey();
        String canonicalId = MergedConfigStore.canonicalId(descriptor);
        // Prior plaintext secret, read from the batch scratch (already decrypted, kept current by
        // mutateScratch) so a rotation can revoke the old auth bearer below.
        Key prior = scratch.getKeys().get(canonicalId);
        String oldSecret = prior == null ? null : prior.getKey();
        validationError = KeyValidator.validateBodyId(canonicalId, key);
        if (validationError == null) {
            validationError = KeyValidator.validateIdNotHeldByFileKey(scratch, canonicalId, key);
        }
        if (validationError == null) {
            validationError = KeyValidator.validateSecretNotTaken(scratch, canonicalId, key, oldSecret);
        }
        if (validationError == null) {
            validationError = KeyValidator.validateBudgetShape(key.getBudget());
        }
        if (validationError == null && isBudgetRequiredByMode) {
            validationError = KeyValidator.validateBudgetRequired(key, scratch.getSpendingLimits().getMode());
        }
        if (validationError == null && key.getBudget() != null) {
            try {
                policyService.checkBinding(canonicalId, key.getBudget());
            } catch (HttpException e) {
                validationError = e.getMessage();
            }
        }
        if (validationError != null) {
            return new EntityResult(id, AdminApplyStatus.FAILED, validationError);
        }
        secretFieldProcessor.encryptFields(key, descriptor);
        String blobBody = ConfigEntityCodec.serializeForBlob(key);
        ResourceItemMetadata meta = resourceService.putResource(descriptor, blobBody, EtagHeader.ANY, author);
        key.setUid(KeyUid.resolve(canonicalId, meta.getCreatedAt()));
        ApiKeyData data = new ApiKeyData();
        data.setOriginalKey(key);
        apiKeyStore.addOrUpdateKey(secret, data);
        if (oldSecret != null && !oldSecret.isBlank() && !oldSecret.equals(secret)) {
            apiKeyStore.removeKey(oldSecret);
        }
        // decrypt-in-place after blob put so the partial-update path receives a
        // fully-plaintext Key. decryptValue is idempotent on plaintext fields.
        secretFieldProcessor.decryptFields(key, descriptor);
        pending.add(new EntityChange(ResourceTypes.PROJECT_KEY, canonicalId, key, meta.getUpdatedAt()));
        return new EntityResult(id, AdminApplyStatus.APPLIED, null);
    }

    private EntityResult applyModel(Model model, String id, ParsedName parsed, Config scratch, List<EntityChange> pending, String author) {
        List<ValidationWarning> warnings = new ArrayList<>();
        ConfigPostProcessor.validateModelInvariants(model, scratch.getTranslators(), warnings);
        catalogSchemaService.validate(model, warnings);
        boolean hardFailure = !warnings.isEmpty();
        boolean softFailure = !ConfigPostProcessor.validateCrossReferences(model, scratch, warnings);
        UpstreamExtraDataMerger.validateNoOverlap(model);
        if (hardFailure || (softFailure && !softValidation)) {
            return new EntityResult(id, AdminApplyStatus.FAILED, ConfigManifestSupport.joinWarnings(warnings));
        }
        ResourceDescriptor descriptor = ResourceDescriptorFactory.fromDecoded(
                ResourceTypes.MODEL, parsed.bucket(), parsed.location(), parsed.name());
        String dupError = ConfigManifestSupport.validateDeploymentIdUniqueness(scratch, ResourceTypes.MODEL, parsed);
        if (dupError != null) {
            return new EntityResult(id, AdminApplyStatus.FAILED, dupError);
        }
        secretFieldProcessor.encryptFields(model, descriptor);
        String blobBody = ConfigEntityCodec.serializeForBlob(model);
        resourceService.putResource(descriptor, blobBody, EtagHeader.ANY, author);
        // decrypt-in-place so partial-update receives plaintext upstream secrets.
        secretFieldProcessor.decryptFields(model, descriptor);
        pending.add(new EntityChange(ResourceTypes.MODEL, MergedConfigStore.resolveMapKeyFor(descriptor), model));
        return new EntityResult(id, softFailure ? AdminApplyStatus.APPLIED_INVALID : AdminApplyStatus.APPLIED, null);
    }

    private EntityResult applyApplication(Application application, String id, ParsedName parsed,
                                          Config scratch, List<EntityChange> pending, String author) {
        String dependencyError = ResourceDependencyValidator.findShapeError(application,
                ResourceDescriptor.PLATFORM_BUCKET.equals(parsed.bucket()));
        if (dependencyError != null) {
            return new EntityResult(id, AdminApplyStatus.FAILED, dependencyError);
        }
        ResourceDescriptor descriptor = ResourceDescriptorFactory.fromDecoded(
                ResourceTypes.APPLICATION, parsed.bucket(), parsed.location(), parsed.name());
        // Only the platform bucket is materialized into MergedConfigStore (see EntityLocationStrategy) —
        // public-bucket apps stay outside it and are served lazily by ApplicationService, so they're
        // exempt from deployment-id uniqueness and pushing them into `pending` below would spuriously
        // duplicate them in config.getApplications()-backed listings (e.g. ApplicationController/
        // DeploymentController) until the next full rebuild.
        boolean platform = ResourceDescriptor.PLATFORM_BUCKET.equals(parsed.bucket());
        if (platform) {
            String dupError = ConfigManifestSupport.validateDeploymentIdUniqueness(scratch, ResourceTypes.APPLICATION, parsed);
            if (dupError != null) {
                return new EntityResult(id, AdminApplyStatus.FAILED, dupError);
            }
        }
        // Bulk admin apply is always admin context — preserve forwardAuthToken if the manifest set it.
        applicationService.putApplication(descriptor, EtagHeader.ANY, author, application, true,
                AdminManagedFieldsWriteMode.AUTHORITATIVE);
        if (platform) {
            Application decrypted = applicationService.getApplicationWithDecryptedSecrets(descriptor).getValue();
            pending.add(new EntityChange(ResourceTypes.APPLICATION, MergedConfigStore.resolveMapKeyFor(descriptor), decrypted));
        }
        return new EntityResult(id, AdminApplyStatus.APPLIED, null);
    }

    private EntityResult applyToolSet(ToolSet toolSet, String id, ParsedName parsed, Config scratch, List<EntityChange> pending,
                                      String author) {
        ResourceDescriptor descriptor = ResourceDescriptorFactory.fromDecoded(
                ResourceTypes.TOOL_SET, parsed.bucket(), parsed.location(), parsed.name());
        // Same rationale as applyApplication above — only platform-bucket toolsets belong in
        // MergedConfigStore / are subject to deployment-id uniqueness.
        boolean platform = ResourceDescriptor.PLATFORM_BUCKET.equals(parsed.bucket());
        if (platform) {
            String dupError = ConfigManifestSupport.validateDeploymentIdUniqueness(scratch, ResourceTypes.TOOL_SET, parsed);
            if (dupError != null) {
                return new EntityResult(id, AdminApplyStatus.FAILED, dupError);
            }
        }
        toolSetService.putToolSet(descriptor, EtagHeader.ANY, author, toolSet, true, AdminManagedFieldsWriteMode.AUTHORITATIVE);
        if (platform) {
            ToolSet decrypted = toolSetService.getToolSetWithDecryptedAuthSettings(descriptor).getValue();
            pending.add(new EntityChange(ResourceTypes.TOOL_SET, MergedConfigStore.resolveMapKeyFor(descriptor), decrypted));
        }
        return new EntityResult(id, AdminApplyStatus.APPLIED, null);
    }

    public record EntityResult(String entityId, AdminApplyStatus status, String error) {}
}
