package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.LocalizedValue;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.ModelType;
import com.epam.aidial.core.config.Pricing;
import com.epam.aidial.core.config.TokenLimits;
import com.epam.aidial.core.openapi.annotations.ApiOperation;
import com.epam.aidial.core.openapi.annotations.ApiParameter;
import com.epam.aidial.core.openapi.annotations.ApiResponse;
import com.epam.aidial.core.openapi.annotations.ApiSchema;
import com.epam.aidial.core.openapi.annotations.OpenApiDescriptions;
import com.epam.aidial.core.openapi.annotations.ParameterIn;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.FeaturesData;
import com.epam.aidial.core.server.data.InterfaceConfigData;
import com.epam.aidial.core.server.data.ListData;
import com.epam.aidial.core.server.data.ModelData;
import com.epam.aidial.core.server.data.PricingData;
import com.epam.aidial.core.server.data.TokenLimitsData;
import com.epam.aidial.core.server.service.DeploymentGrants;
import com.epam.aidial.core.server.service.DeploymentService;
import com.epam.aidial.core.storage.http.HttpStatus;
import io.vertx.core.Future;
import lombok.RequiredArgsConstructor;

import java.util.ArrayList;
import java.util.List;

@RequiredArgsConstructor
public class ModelController {

    private final ProxyContext context;

    @ApiOperation(
            method = "GET",
            path = "/openai/models/{model_name}",
            operationId = "getModel",
            tags = {"Deployment listing"},
            parameters = {
                    @ApiParameter(name = "model_name", in = ParameterIn.PATH, required = true,
                            description = OpenApiDescriptions.MODEL_NAME)
            },
            responses = {
                    @ApiResponse(code = 200, description = "Success", body = @ApiSchema(implementation = ModelData.class)),
                    @ApiResponse(code = 403),
                    @ApiResponse(code = 404)
            }
    )
    public Future<?> getModel(String modelId) {
        Config config = context.getConfig();
        Model model = config.getModels().get(modelId);
        if (model == null && AliasListings.isAliasId(config, modelId)) {
            AliasListings.respondModel(context, modelId, view -> true, ModelController::createModel);
            return Future.succeededFuture();
        }

        if (model == null) {
            return context.respond(HttpStatus.NOT_FOUND);
        }

        DeploymentService.grantByHolderLink(context, model.getName());
        if (!model.hasAccess(context.getUserRoles()) && !DeploymentGrants.isGrantedByLink(context, model)) {
            return context.respond(HttpStatus.FORBIDDEN);
        }

        ModelData data = createModel(model);
        return context.respond(HttpStatus.OK, data);
    }

    @ApiOperation(
            method = "GET",
            path = "/openai/models",
            operationId = "getModels",
            tags = {"Deployment listing"},
            responses = {
                    @ApiResponse(code = 200, description = "Success", body = @ApiSchema(implementation = ListData.class, typeArguments = {ModelData.class}))
            }
    )
    public Future<?> getModels() {
        Config config = context.getConfig();
        List<ModelData> models = new ArrayList<>();

        for (Model model : config.getModels().values()) {
            if (model.hasAccess(context.getUserRoles())) {
                ModelData data = createModel(model);
                models.add(data);
            }
        }
        AliasListings.listModels(context).onSuccess(views -> {
            for (Model view : views) {
                models.add(createModel(view));
            }
            respond(models);
        }).onFailure(error -> AliasListings.respondError(context, error));
        return Future.succeededFuture();
    }

    private Future<?> respond(List<ModelData> models) {
        ListData<ModelData> list = new ListData<>();
        list.setData(models);
        return context.respond(HttpStatus.OK, list);
    }

    static ModelData createModel(Model model) {
        ModelData data = new ModelData();
        data.setId(model.getName());
        data.setModel(model.getName());
        if (model.getDisplayName() != null) {
            data.setDisplayName(model.getDisplayName());
        } else {
            data.setDisplayName(LocalizedValue.of(model.getName()));
        }
        data.setDisplayVersion(model.getDisplayVersion());
        data.setIconUrl(model.getIconUrl());
        data.setDescription(model.getDescription());
        data.setIntro(model.getIntro());
        data.setFeatures(FeaturesData.createDeploymentFeatures(model));
        data.setInputAttachmentTypes(model.getInputAttachmentTypes());
        data.setMaxInputAttachments(model.getMaxInputAttachments());
        data.setReference(model.getName());
        data.setDescriptionKeywords(model.getDescriptionKeywords());
        data.setMaxRetryAttempts(model.getMaxRetryAttempts());
        data.setCatalogSchemaId(model.getCatalogSchemaId());
        data.setCatalogProperties(model.getCatalogProperties());

        if (model.getType() == ModelType.EMBEDDING) {
            data.getCapabilities().setEmbeddings(true);
        } else if (model.getType() == ModelType.COMPLETION) {
            data.getCapabilities().setCompletion(true);
        } else if (ModelType.isServedAsChat(model.getType())) {
            data.getCapabilities().setChatCompletion(true);
            data.getCapabilities().setModeration(model.getType() == ModelType.MODERATION);
            data.getCapabilities().setTranscription(model.getType() == ModelType.TRANSCRIPTION);
        }

        data.setTokenizerModel(model.getTokenizerModel());
        data.setEmbeddingDimensions(model.getEmbeddingDimensions());
        data.setProvider(model.getProvider());
        data.setDeprecationDate(model.getDeprecationDate());
        data.setEndOfService(model.getEndOfService());
        data.setLimits(createLimits(model.getLimits()));
        data.setPricing(createPricing(model.getPricing()));
        data.setDefaults(model.getDefaults());
        data.setResponsesDefaults(model.getResponsesDefaults());
        data.setInterfaceConfigs(InterfaceConfigData.createInterfaceConfigs(model));
        if (model.getAuthor() != null) {
            data.setOwner(model.getAuthor());
        }
        if (model.getCreatedAt() != null) {
            data.setCreatedAt(model.getCreatedAt());
        }
        if (model.getUpdatedAt() != null) {
            data.setUpdatedAt(model.getUpdatedAt());
        }
        return data;
    }

    private static TokenLimitsData createLimits(TokenLimits limits) {
        if (limits == null) {
            return null;
        }
        TokenLimitsData data = new TokenLimitsData();
        data.setMaxPromptTokens(limits.getMaxPromptTokens());
        data.setMaxCompletionTokens(limits.getMaxCompletionTokens());
        data.setMaxTotalTokens(limits.getMaxTotalTokens());
        return data;
    }

    private static PricingData createPricing(Pricing pricing) {
        if (pricing == null) {
            return null;
        }
        PricingData data = new PricingData();
        data.setUnit(pricing.getUnit());
        data.setPrompt(pricing.getPrompt());
        data.setCompletion(pricing.getCompletion());
        data.setCacheRead(pricing.getCacheRead());
        data.setCacheWrite(pricing.getCacheWrite());
        return data;
    }
}