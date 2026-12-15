package com.epam.aidial.core.server.service.config;

import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Key;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.Translator;
import com.epam.aidial.core.config.policy.PolicyAssignmentValidator;
import com.epam.aidial.core.server.config.ConfigPostProcessor;
import com.epam.aidial.core.server.config.KeyValidator;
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
import com.epam.aidial.core.server.data.config.manifest.ValidationResult;
import com.epam.aidial.core.server.data.config.manifest.ValidationStatus;
import com.epam.aidial.core.server.plugin.PluginRegistry;
import com.epam.aidial.core.server.service.ApplicationSchemaService;
import com.epam.aidial.core.server.service.ApplicationService;
import com.epam.aidial.core.server.service.CatalogSchemaService;
import com.epam.aidial.core.server.service.ResourceDependencyValidator;
import com.epam.aidial.core.server.service.policy.PolicyAssignmentPrecheck;
import com.epam.aidial.core.server.util.UpstreamExtraDataMerger;
import com.epam.aidial.core.server.validation.ValidationUtil;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import jakarta.validation.ConstraintViolationException;

import java.util.ArrayList;
import java.util.List;

/**
 * Precheck engine behind {@code /v1/admin/validate} and the {@code precheck=true} phase of
 * {@code /v1/admin/apply}: validates a manifest against {@code scratch} without writing anything.
 * Shares manifest-shape helpers with {@link ConfigApplyService} via {@link ConfigManifestSupport}.
 */
public class ConfigValidationService {

    private final ResourceService resourceService;
    private final CatalogSchemaService catalogSchemaService;
    private final PluginRegistry pluginRegistry;
    private final ApplicationSchemaService applicationSchemaService;

    public ConfigValidationService(ResourceService resourceService,
                                   CatalogSchemaService catalogSchemaService, PluginRegistry pluginRegistry, ApplicationSchemaService applicationSchemaService) {
        this.resourceService = resourceService;
        this.catalogSchemaService = catalogSchemaService;
        this.pluginRegistry = pluginRegistry;
        this.applicationSchemaService = applicationSchemaService;
    }

    public PolicyAssignmentPrecheck newPolicyPrecheck() {
        return new PolicyAssignmentPrecheck(resourceService);
    }

    public ValidationResult validateOnly(AdminManifest entry, Config scratch, boolean softValidation) {
        return validateOnly(entry, scratch, newPolicyPrecheck(), softValidation);
    }

    public ValidationResult validateMigrationOnly(AdminManifest entry, Config scratch) {
        return validateOnly(entry, scratch, newPolicyPrecheck(), false, false);
    }

    /**
     * @param policyPrecheck shared by the entries of one batch, so that a policy record sees the valid ones before it
     */
    public ValidationResult validateOnly(AdminManifest entry, Config scratch, PolicyAssignmentPrecheck policyPrecheck,
                                         boolean softValidation) {
        return validateOnly(entry, scratch, policyPrecheck, softValidation, true);
    }

    private ValidationResult validateOnly(AdminManifest entry, Config scratch, PolicyAssignmentPrecheck policyPrecheck,
                                          boolean softValidation, boolean isBudgetRequiredByMode) {
        String id = entry.name();
        ConfigManifestSupport.ParsedManifest parsed;
        try {
            parsed = ConfigManifestSupport.parseManifest(entry);
        } catch (IllegalArgumentException ex) {
            return new ValidationResult(id, ValidationStatus.FAILED, ex.getMessage());
        }
        try {
            switch (parsed.manifest()) {
                case AdminSettingsManifest settingsManifest -> {
                    if (!ConfigManifestSupport.SETTINGS_SINGLETON_NAME.equals(parsed.name().name())) {
                        return new ValidationResult(id, ValidationStatus.FAILED, "Settings name must be 'global'");
                    }
                    ValidationUtil.validate(settingsManifest.spec());
                }
                case AdminModelManifest modelManifest -> {
                    Model model = modelManifest.spec();
                    List<ValidationWarning> warnings = new ArrayList<>();
                    ConfigPostProcessor.validateModelInvariants(model, scratch.getTranslators(), warnings);
                    catalogSchemaService.validate(model, warnings);
                    boolean hardFailure = !warnings.isEmpty();
                    boolean softFailure = !ConfigPostProcessor.validateCrossReferences(model, scratch, warnings);
                    UpstreamExtraDataMerger.validateNoOverlap(model);
                    if (hardFailure || (softFailure && !softValidation)) {
                        return new ValidationResult(id, ValidationStatus.FAILED, ConfigManifestSupport.joinWarnings(warnings));
                    }
                    String dupError = ConfigManifestSupport.validateDeploymentIdUniqueness(scratch, ResourceTypes.MODEL, parsed.name());
                    if (dupError != null) {
                        return new ValidationResult(id, ValidationStatus.FAILED, dupError);
                    }
                }
                case AdminInterceptorManifest interceptorManifest -> {
                    List<ValidationWarning> warnings = new ArrayList<>();
                    ConfigPostProcessor.validateInterfaces(interceptorManifest.spec(), warnings);
                    if (!warnings.isEmpty()) {
                        return new ValidationResult(id, ValidationStatus.FAILED, ConfigManifestSupport.joinWarnings(warnings));
                    }
                    String dupError = ConfigManifestSupport.validateDeploymentIdUniqueness(
                            scratch, ResourceTypes.INTERCEPTOR, parsed.name());
                    if (dupError != null) {
                        return new ValidationResult(id, ValidationStatus.FAILED, dupError);
                    }
                }
                case AdminRouterManifest routerManifest -> {
                    List<ValidationWarning> warnings = applicationSchemaService.validateRouter(scratch, parsed.name().name(),
                            routerManifest.spec());
                    if (!warnings.isEmpty()) {
                        return new ValidationResult(id, ValidationStatus.FAILED, ConfigManifestSupport.joinWarnings(warnings));
                    }
                    String dupError = ConfigManifestSupport.validateDeploymentIdUniqueness(
                            scratch, ResourceTypes.ROUTER, parsed.name());
                    if (dupError != null) {
                        return new ValidationResult(id, ValidationStatus.FAILED, dupError);
                    }
                }
                case AdminTranslatorManifest translatorManifest -> {
                    Translator translator = translatorManifest.spec();
                    List<ValidationWarning> warnings = new ArrayList<>();
                    ConfigPostProcessor.validateTranslator(id, translator, warnings);
                    if (!warnings.isEmpty()) {
                        return new ValidationResult(id, ValidationStatus.FAILED, ConfigManifestSupport.joinWarnings(warnings));
                    }
                }
                case AdminPluginManifest pluginManifest -> {
                    List<ValidationWarning> warnings = new ArrayList<>();
                    ConfigPostProcessor.validatePluginSettings(id, pluginManifest.spec(), pluginRegistry, warnings);
                    boolean hardFailure = !warnings.isEmpty();
                    boolean softFailure = !ConfigPostProcessor.validatePluginType(id, pluginManifest.spec(), pluginRegistry, warnings);
                    if (hardFailure || (softFailure && !softValidation)) {
                        return new ValidationResult(id, ValidationStatus.FAILED, ConfigManifestSupport.joinWarnings(warnings));
                    }
                }
                case AdminRoleManifest roleManifest -> { }
                case AdminRouteManifest routeManifest -> {
                    List<ValidationWarning> warnings = new ArrayList<>();
                    ConfigPostProcessor.validateRouteInvariants(routeManifest.spec(), warnings);
                    if (!warnings.isEmpty()) {
                        return new ValidationResult(id, ValidationStatus.FAILED, ConfigManifestSupport.joinWarnings(warnings));
                    }
                }
                case AdminKeyManifest keyManifest -> {
                    Key key = keyManifest.spec();
                    String error = KeyValidator.validateRequiredFields(key);
                    if (error == null) {
                        String canonicalId = MergedConfigStore.canonicalId(
                                ResourceTypes.PROJECT_KEY, parsed.name().bucket(), parsed.name().name());
                        Key prior = scratch.getKeys().get(canonicalId);
                        String oldSecret = prior == null ? null : prior.getKey();
                        error = KeyValidator.validateBodyId(canonicalId, key);
                        if (error == null) {
                            error = KeyValidator.validateIdNotHeldByFileKey(scratch, canonicalId, key);
                        }
                        if (error == null) {
                            error = KeyValidator.validateSecretNotTaken(scratch, canonicalId, key, oldSecret);
                        }
                        if (error == null) {
                            error = KeyValidator.validateBudgetShape(key.getBudget());
                        }
                        if (error == null && isBudgetRequiredByMode) {
                            error = KeyValidator.validateBudgetRequired(key, scratch.getSpendingLimits().getMode());
                        }
                        if (error == null && key.getBudget() != null) {
                            try {
                                policyPrecheck.checkBinding(canonicalId, key.getBudget());
                            } catch (HttpException e) {
                                error = e.getMessage();
                            }
                        }
                    }
                    if (error != null) {
                        return new ValidationResult(id, ValidationStatus.FAILED, error);
                    }
                }
                case AdminApplicationManifest applicationManifest -> {
                    List<ValidationWarning> warnings = new ArrayList<>();
                    ConfigPostProcessor.validateInterfaces(applicationManifest.spec(), warnings);
                    if (!warnings.isEmpty()) {
                        return new ValidationResult(id, ValidationStatus.FAILED, ConfigManifestSupport.joinWarnings(warnings));
                    }
                    String pluginError = ApplicationService.pluginOutsidePlatformError(parsed.name().bucket(), applicationManifest.spec());
                    if (pluginError != null) {
                        return new ValidationResult(id, ValidationStatus.FAILED, pluginError);
                    }
                    String dependencyError = ResourceDependencyValidator.findShapeError(applicationManifest.spec(),
                            ResourceDescriptor.PLATFORM_BUCKET.equals(parsed.name().bucket()));
                    if (dependencyError != null) {
                        return new ValidationResult(id, ValidationStatus.FAILED, dependencyError);
                    }
                    if (ResourceDescriptor.PLATFORM_BUCKET.equals(parsed.name().bucket())) {
                        String dupError = ConfigManifestSupport.validateDeploymentIdUniqueness(
                                scratch, ResourceTypes.APPLICATION, parsed.name());
                        if (dupError != null) {
                            return new ValidationResult(id, ValidationStatus.FAILED, dupError);
                        }
                    }
                }
                case AdminToolSetManifest toolSetManifest -> {
                    if (ResourceDescriptor.PLATFORM_BUCKET.equals(parsed.name().bucket())) {
                        String dupError = ConfigManifestSupport.validateDeploymentIdUniqueness(
                                scratch, ResourceTypes.TOOL_SET, parsed.name());
                        if (dupError != null) {
                            return new ValidationResult(id, ValidationStatus.FAILED, dupError);
                        }
                    }
                }
                case AdminPackageManifest packageManifest -> {
                    String error = PolicyAssignmentValidator.validatePackageName(parsed.name().name());
                    if (error == null) {
                        error = PolicyAssignmentValidator.validatePackage(packageManifest.spec());
                    }
                    if (error != null) {
                        return new ValidationResult(id, ValidationStatus.FAILED, error);
                    }
                    policyPrecheck.stagePackage(parsed.name().name(), packageManifest.spec());
                }
                case AdminPolicyManifest policyManifest -> {
                    policyPrecheck.checkPolicy(parsed.name().name(), policyManifest.spec());
                }
                case AdminPolicyAssignmentManifest assignmentManifest -> {
                    policyPrecheck.checkAssignment(parsed.name().name(), assignmentManifest.spec());
                }
                case AdminSchemaManifest schemaManifest -> {
                    String schemaError = ConfigManifestSupport.validateSchema(schemaManifest.spec(), parsed.name(), scratch,
                            ResourceTypes.APP_TYPE_SCHEMA, resourceService);
                    if (schemaError != null) {
                        return new ValidationResult(id, ValidationStatus.FAILED, schemaError);
                    }
                }
                case AdminCatalogSchemaManifest catalogSchemaManifest -> {
                    String schemaError = ConfigManifestSupport.validateSchema(catalogSchemaManifest.spec(), parsed.name(), scratch,
                            ResourceTypes.CATALOG_SCHEMA, resourceService);
                    if (schemaError != null) {
                        return new ValidationResult(id, ValidationStatus.FAILED, schemaError);
                    }
                }
            }
        } catch (IllegalArgumentException | ConstraintViolationException | HttpException ex) {
            return new ValidationResult(id, ValidationStatus.FAILED, ex.getMessage());
        }
        return new ValidationResult(id, ValidationStatus.VALID, null);
    }
}
