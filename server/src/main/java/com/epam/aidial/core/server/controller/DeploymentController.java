package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.AliasPresentation;
import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.KnownInterface;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.ModelType;
import com.epam.aidial.core.config.RoleBasedEntity;
import com.epam.aidial.core.config.Router;
import com.epam.aidial.core.config.ToolSet;
import com.epam.aidial.core.metaschemas.MetaSchemaHolder;
import com.epam.aidial.core.openapi.annotations.ApiOperation;
import com.epam.aidial.core.openapi.annotations.ApiParameter;
import com.epam.aidial.core.openapi.annotations.ApiResponse;
import com.epam.aidial.core.openapi.annotations.ApiSchema;
import com.epam.aidial.core.openapi.annotations.OpenApiDescriptions;
import com.epam.aidial.core.openapi.annotations.ParameterIn;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.controller.extraction.ApplicationDeploymentExtractor;
import com.epam.aidial.core.server.data.ApplicationData;
import com.epam.aidial.core.server.data.DeploymentData;
import com.epam.aidial.core.server.data.DeploymentNameData;
import com.epam.aidial.core.server.data.ListData;
import com.epam.aidial.core.server.data.RouterData;
import com.epam.aidial.core.server.data.ToolSetData;
import com.epam.aidial.core.server.service.ApplicationSchemaService;
import com.epam.aidial.core.server.service.ApplicationService;
import com.epam.aidial.core.server.service.DeploymentGrants;
import com.epam.aidial.core.server.service.DeploymentService;
import com.epam.aidial.core.server.service.PermissionDeniedException;
import com.epam.aidial.core.server.service.ToolSetService;
import com.epam.aidial.core.server.util.DeploymentEndpointUtil;
import com.epam.aidial.core.server.util.FieldSelection;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.exception.ResourceNotFoundException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.fasterxml.jackson.databind.node.ArrayNode;
import io.vertx.core.CompositeFuture;
import io.vertx.core.Future;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.tuple.Pair;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.annotation.Nullable;

import static com.epam.aidial.core.server.controller.ModelController.createModel;

@Slf4j
public class DeploymentController {

    private static final String CHAT_IFACE = "chat";
    private static final String EMBEDDING_IFACE = "embedding";
    private static final String MCP_IFACE = "mcp";
    private static final String CUSTOM_UI_IFACE = "custom_ui";
    private static final String ALL_IFACE = "all";
    private static final String MODEL_TYPE = "model";
    private static final String APPLICATION_TYPE = "application";
    private static final String TOOLSET_TYPE = "toolset";
    private static final String ROUTER_TYPE = "router";
    private static final Set<String> DEPLOYMENT_NAME_TYPES = Set.of(MODEL_TYPE, APPLICATION_TYPE, TOOLSET_TYPE, ROUTER_TYPE);
    private static final Set<String> ALWAYS_LISTED_FIELDS = Set.of("id", "object");
    private final Proxy proxy;
    private final ProxyContext context;
    private final DeploymentService.DeploymentExtractor appExtractor;
    private final DeploymentService deploymentService;
    private final ApplicationService applicationService;
    private final ToolSetService toolSetService;
    private final ApplicationSchemaService applicationSchemaService;

    public DeploymentController(Proxy proxy, ProxyContext context) {
        this.proxy = proxy;
        this.context = context;
        this.appExtractor = new ApplicationDeploymentExtractor(proxy.getAccessService(),
                proxy.getApplicationService(), proxy.getApplicationSchemaService());
        this.deploymentService = proxy.getDeploymentService();
        this.applicationService = proxy.getApplicationService();
        this.toolSetService = proxy.getToolSetService();
        this.applicationSchemaService = proxy.getApplicationSchemaService();

    }

    @ApiOperation(
            method = "GET",
            path = "/openai/deployments/{deployment_name}",
            operationId = "getDeployment",
            tags = {"Deployment listing"},
            parameters = {
                    @ApiParameter(name = "deployment_name", in = ParameterIn.PATH, required = true,
                            description = OpenApiDescriptions.DEPLOYMENT_NAME)
            },
            responses = {
                    @ApiResponse(code = 200, description = "Success", body = @ApiSchema(implementation = DeploymentData.class)),
                    @ApiResponse(code = 403),
                    @ApiResponse(code = 404)
            }
    )
    public Future<?> getDeployment(String deploymentId) {
        Config config = context.getConfig();
        Model model = config.getModels().get(deploymentId);
        if (model == null && AliasListings.isAliasId(config, deploymentId)) {
            AliasListings.respondModel(context, deploymentId, view -> true, ModelController::createModel);
            return Future.succeededFuture();
        }

        if (model == null) {
            return context.respond(HttpStatus.NOT_FOUND);
        }

        DeploymentService.grantByHolderLink(context, model.getName());
        if (!model.hasAccess(context.getUserRoles()) && !DeploymentGrants.isGrantedByLink(context, model)) {
            return context.respond(HttpStatus.FORBIDDEN);
        }

        DeploymentData data = createModel(model);
        context.respond(HttpStatus.OK, data);
        return Future.succeededFuture();
    }

    @ApiOperation(
            method = "GET",
            path = "/openai/deployments",
            operationId = "getDeployments",
            tags = {"Deployment listing"},
            responses = {
                    @ApiResponse(code = 200, description = "Success", body = @ApiSchema(implementation = ListData.class, typeArguments = {DeploymentData.class})),
                    @ApiResponse(code = 500)
            }
    )
    public Future<?> getDeployments() {
        getModels(List.of(), deploymentService.storedAliasesOnce()).onSuccess(deployments -> {
            ListData<DeploymentData> list = new ListData<>();
            list.setData(deployments);
            context.respond(HttpStatus.OK, list);
        }).onFailure(error -> {
            log.error("Error occurred on listing models", error);
            context.respond(HttpStatus.INTERNAL_SERVER_ERROR, error.getMessage());
        });
        return Future.succeededFuture();
    }

    @ApiOperation(
            method = "GET",
            path = "/v1/deployments",
            operationId = "listDeployments",
            tags = {"Deployment listing"},
            parameters = {
                    @ApiParameter(name = "interface_type", in = ParameterIn.QUERY,
                            schema = String[].class,
                            description = OpenApiDescriptions.INTERFACE_TYPE,
                            allowableValues = {"chat", "embedding", "mcp", "custom_ui", "all"}),
                    @ApiParameter(name = "fields", in = ParameterIn.QUERY,
                            schema = String.class,
                            description = OpenApiDescriptions.DEPLOYMENT_FIELDS,
                            example = "display_name,features(rate,tokenize)")
            },
            responses = {
                    @ApiResponse(code = 200, description = "Success", body = @ApiSchema(implementation = List.class, typeArguments = {DeploymentData.class})),
                    @ApiResponse(code = 400),
                    @ApiResponse(code = 500)
            }
    )
    public Future<?> listDeployments() {
        String[] interfaces = getDeploymentInterfaces();

        ExecutionPlan plan;
        try {
            plan = build(interfaces);
        } catch (Exception e) {
            context.respond(HttpStatus.BAD_REQUEST, e.getMessage());
            return Future.succeededFuture();
        }

        FieldSelection selection;
        try {
            selection = FieldSelection.parse(context.getRequest().getParam("fields"), ALWAYS_LISTED_FIELDS);
        } catch (IllegalArgumentException e) {
            context.respond(HttpStatus.BAD_REQUEST, e.getMessage());
            return Future.succeededFuture();
        }

        CompositeFuture future = execute(plan);

        future.onSuccess(result -> {
            List<DeploymentData> deployments = new ArrayList<>();
            for (int i = 0; i < result.size(); i++) {
                deployments.addAll(result.resultAt(i));
            }
            respondListing(deployments, selection);
        }).onFailure(this::respondListingError);

        return Future.succeededFuture();
    }

    void respondListing(List<DeploymentData> deployments, @Nullable FieldSelection selection) {
        if (selection == null) {
            context.respond(HttpStatus.OK, deployments);
            return;
        }
        try {
            proxy.getTaskExecutor()
                    .submit(() -> project(selection, deployments))
                    .onSuccess(projected -> context.respond(HttpStatus.OK, projected))
                    .onFailure(this::respondListingError);
        } catch (Exception e) {
            respondListingError(e);
        }
    }

    private static ArrayNode project(FieldSelection selection, List<DeploymentData> deployments) {
        ArrayNode projected = ProxyUtil.MAPPER.createArrayNode();
        for (DeploymentData deployment : deployments) {
            projected.add(selection.project(ProxyUtil.MAPPER.valueToTree(deployment)));
        }
        return projected;
    }

    private void respondListingError(Throwable error) {
        log.error("Error occurred on listing deployments", error);
        context.respond(error, "Internal error");
    }


    @ApiOperation(
            method = "GET",
            path = "/v1/deployment-names",
            operationId = "listDeploymentNames",
            tags = {"Deployment listing"},
            parameters = {
                    @ApiParameter(name = "type", in = ParameterIn.QUERY,
                            schema = String[].class,
                            description = OpenApiDescriptions.DEPLOYMENT_NAME_TYPES,
                            allowableValues = {"model", "application", "toolset", "router"})
            },
            responses = {
                    @ApiResponse(code = 200, description = "Success", body = @ApiSchema(implementation = List.class, typeArguments = {DeploymentNameData.class})),
                    @ApiResponse(code = 400),
                    @ApiResponse(code = 500)
            }
    )
    public Future<?> listDeploymentNames() {
        Set<String> types = new LinkedHashSet<>(List.of(context.getRequest().getParam("type", "all").split(",")));
        if (types.remove(ALL_IFACE)) {
            types.addAll(DEPLOYMENT_NAME_TYPES);
        }
        if (!DEPLOYMENT_NAME_TYPES.containsAll(types)) {
            context.respond(HttpStatus.BAD_REQUEST, "Unknown deployment type in: " + types);
            return Future.succeededFuture();
        }

        proxy.getTaskExecutor().submit(() -> listDeploymentNames(types))
                .onSuccess(names -> context.respond(HttpStatus.OK, names))
                .onFailure(error -> {
                    log.error("Error occurred on listing deployment names", error);
                    context.respond(HttpStatus.INTERNAL_SERVER_ERROR, error.getMessage());
                });

        return Future.succeededFuture();
    }

    private List<DeploymentNameData> listDeploymentNames(Set<String> types) {
        Config config = context.getConfig();
        List<DeploymentNameData> names = new ArrayList<>();
        Supplier<List<Alias>> stored = deploymentService.storedAliasesOnce();
        if (types.contains(MODEL_TYPE)) {
            addAccessibleNames(names, config.getModels().values(), MODEL_TYPE);
            addNames(names, deploymentService.listAliasNames(context, AliasPresentation.MODEL, stored), MODEL_TYPE);
        }
        if (types.contains(APPLICATION_TYPE)) {
            addAccessibleNames(names, config.getApplications().values(), APPLICATION_TYPE);
            if (applicationService.isIncludeCustomApps()) {
                addNames(names, deploymentService.listDeploymentNames(context, ResourceTypes.APPLICATION, Application::new), APPLICATION_TYPE);
            }
            addNames(names, deploymentService.listAliasNames(context, AliasPresentation.APPLICATION, stored), APPLICATION_TYPE);
        }
        if (types.contains(TOOLSET_TYPE)) {
            addAccessibleNames(names, config.getToolsets().values(), TOOLSET_TYPE);
            addNames(names, deploymentService.listDeploymentNames(context, ResourceTypes.TOOL_SET, ToolSet::new), TOOLSET_TYPE);
            addNames(names, deploymentService.listAliasNames(context, AliasPresentation.TOOLSET, stored), TOOLSET_TYPE);
        }
        if (types.contains(ROUTER_TYPE)) {
            addAccessibleNames(names, config.getRouters().values(), ROUTER_TYPE);
            // only config aliases have the type router
            addNames(names, deploymentService.listAliasNames(context, AliasPresentation.ROUTER, List::of), ROUTER_TYPE);
        }
        return names;
    }

    private void addAccessibleNames(List<DeploymentNameData> names, Iterable<? extends RoleBasedEntity> entities, String object) {
        for (RoleBasedEntity entity : entities) {
            if (entity.hasAccess(context.getUserRoles())) {
                names.add(new DeploymentNameData(entity.getName(), object));
            }
        }
    }

    private static void addNames(List<DeploymentNameData> names, Iterable<? extends RoleBasedEntity> entities, String object) {
        for (RoleBasedEntity entity : entities) {
            names.add(new DeploymentNameData(entity.getName(), object));
        }
    }

    @ApiOperation(
            method = "GET",
            path = "/v1/deployments/{deployment_name}",
            operationId = "getDeploymentInfo",
            tags = {"Deployment listing"},
            parameters = {
                    @ApiParameter(name = "deployment_name", in = ParameterIn.PATH, required = true,
                            description = OpenApiDescriptions.DEPLOYMENT_NAME)
            },
            responses = {
                    @ApiResponse(code = 200, description = "Success", body = @ApiSchema(implementation = DeploymentData.class)),
                    @ApiResponse(code = 400),
                    @ApiResponse(code = 403),
                    @ApiResponse(code = 404),
                    @ApiResponse(code = 500)
            }
    )
    public Future<?> getDeploymentInfo(String deploymentId) {
        proxy.getTaskExecutor()
                .submit(() -> toDeploymentData(deploymentService.findViewedDeployment(context, deploymentId)))
                .onSuccess(deployment -> context.respond(HttpStatus.OK, deployment))
                .onFailure(error -> respondError(deploymentId, error));

        return Future.succeededFuture();
    }

    private DeploymentData toDeploymentData(Deployment deployment) {
        return switch (deployment) {
            case Model model -> to(model);
            case Application application -> to(resolveLocalApplication(application));
            case ToolSet toolSet -> to(toolSet);
            case Router router -> RouterData.toData(router);
            case Alias alias -> {
                Deployment view = deploymentService.toAliasView(context, alias);
                if (view == null) {
                    throw new ResourceNotFoundException("Deployment is not found: " + alias.getName());
                }
                yield toDeploymentData(view);
            }
            // interceptors are deployments as well, but the deployment listing never exposes them
            default -> throw new ResourceNotFoundException("Deployment is not found: " + deployment.getName());
        };
    }

    private void respondError(String deploymentId, Throwable error) {
        switch (error) {
            case IllegalArgumentException ignored -> context.respond(HttpStatus.BAD_REQUEST, error.getMessage());
            case PermissionDeniedException ignored -> context.respond(HttpStatus.FORBIDDEN, error.getMessage());
            case ResourceNotFoundException ignored -> context.respond(HttpStatus.NOT_FOUND, error.getMessage());
            case null, default -> {
                log.error("Error occurred on getting deployment {}", deploymentId, error);
                context.respond(error, "Internal error");
            }
        }
    }

    private String[] getDeploymentInterfaces() {
        String interfacesParam = context.getRequest().getParam("interface_type", "all");
        return interfacesParam.split(",");
    }

    private CompositeFuture execute(ExecutionPlan plan) {
        List<Future<List<DeploymentData>>> futures = new ArrayList<>();
        // the three parts run concurrently and share one listing of the stored aliases
        Supplier<List<Alias>> stored = deploymentService.storedAliasesOnce();
        if (plan.useModels) {
            futures.add(getModels(plan.modelFilters, stored));
        }
        if (plan.useApplications) {
            futures.add(getApplications(plan.appFilters, stored));
        }
        if (plan.useToolsets) {
            futures.add(getToolSets(stored));
        }
        if (plan.useRouters) {
            futures.add(getRouters(plan.routerFilters));
        }
        return Future.all(futures);
    }

    private ExecutionPlan build(String[] interfaces) {
        ExecutionPlan plan = new ExecutionPlan();
        for (String iface : interfaces) {
            switch (iface) {
                case CHAT_IFACE: {
                    plan.useModels = true;
                    plan.useApplications = true;
                    plan.appFilters.add(app -> DeploymentEndpointUtil.isInterfaceDeclared(app, InterfaceType.OPENAI_CHAT_COMPLETIONS));
                    plan.modelFilters.add(model -> ModelType.isServedAsChat(model.getType()));
                    plan.useRouters = true;
                    plan.routerFilters.add(router -> DeploymentEndpointUtil.isInterfaceDeclared(router, InterfaceType.OPENAI_CHAT_COMPLETIONS));
                    break;
                }
                case EMBEDDING_IFACE: {
                    plan.useModels = true;
                    plan.modelFilters.add(model -> model.getType() == ModelType.EMBEDDING);
                    // unlike applications: a router that serves embeddings answers this filter
                    plan.useRouters = true;
                    plan.routerFilters.add(router -> DeploymentEndpointUtil.isInterfaceDeclared(router, InterfaceType.OPENAI_EMBEDDINGS));
                    break;
                }
                case MCP_IFACE: {
                    plan.useApplications = true;
                    plan.useToolsets = true;
                    plan.appFilters.add(app -> app.getMcp() != null);
                    break;
                }
                case CUSTOM_UI_IFACE: {
                    plan.useApplications = true;
                    plan.appFilters.add(app -> app.getViewerUrl() != null);
                    break;
                }
                case ALL_IFACE: {
                    plan.useApplications = true;
                    plan.useToolsets = true;
                    plan.useModels = true;
                    plan.useRouters = true;
                    plan.appFilters.clear();
                    plan.modelFilters.clear();
                    plan.routerFilters.clear();
                    return plan;
                }
                default: {
                    throw new IllegalArgumentException("Unsupported deployment interface is provided: " + iface);
                }
            }
        }
        return plan;
    }

    private Future<List<DeploymentData>> getApplications(List<Predicate<Application>> filters, Supplier<List<Alias>> stored) {
        return proxy.getTaskExecutor().submit(() -> {
            Config config = context.getConfig();
            List<DeploymentData> deployments = new ArrayList<>();
            for (Application application : config.getApplications().values()) {
                if (application.hasAccess(context.getUserRoles())) {
                    try {
                        Application resolved = resolveLocalApplication(application);
                        if (match(filters, resolved)) {
                            deployments.add(to(resolved));
                        }
                    } catch (Exception e) {
                        log.warn("Can't resolve application {} due to the error", application.getName(), e);
                    }
                }
            }
            List<Application> resourceApps = List.of();
            if (applicationService.isIncludeCustomApps()) {
                resourceApps = deploymentService.listDeployments(context, ResourceTypes.APPLICATION, appExtractor);
            }
            for (Application app : resourceApps) {
                if (match(filters, app)) {
                    deployments.add(to(app));
                }
            }
            for (Deployment view : deploymentService.listAliasViews(context, AliasPresentation.APPLICATION, stored)) {
                if (match(filters, (Application) view)) {
                    deployments.add(to((Application) view));
                }
            }
            return deployments;
        });
    }

    private Application resolveLocalApplication(Application application) {
        boolean applicationRequestInfoAboutItSelf = Objects.equals(context.getDecodedSourceDeployment(), application.getName());
        application = applicationSchemaService.modifySchemaRichApplication(application, !applicationRequestInfoAboutItSelf);
        if (Boolean.TRUE.equals(application.getInvalid())) {
            return application;
        }
        if (application.hasApplicationTypeSchemaId()) {
            try {
                application.setMcp(applicationSchemaService.getMcp(application));
                application.setViewerUrl(applicationSchemaService.getStringProperty(application,
                        MetaSchemaHolder.APPLICATION_TYPE_VIEWER_URL));
            } catch (Exception e) {
                log.warn("Failed to resolve mcp/viewerUrl for application {} due to schema error", application.getName(), e);
                application.setInvalid(true);
            }
        }
        return application;
    }

    private Future<List<DeploymentData>> getToolSets(Supplier<List<Alias>> stored) {
        return proxy.getTaskExecutor().submit(() -> {
            List<DeploymentData> deployments = new ArrayList<>();
            List<ToolSet> resourceToolsets = deploymentService.listDeployments(context, ResourceTypes.TOOL_SET, new DeploymentService.DeploymentExtractor() {
                @SuppressWarnings("unchecked")
                @Override
                public <T extends Deployment> List<T> extract(List<Pair<ResourceItemMetadata, String>> items, ProxyContext context) {
                    List<T> result = new ArrayList<>();
                    for (Pair<ResourceItemMetadata, String> item : items) {
                        try {
                            result.add((T) toolSetService.extractFrom(item.getValue(), item.getKey()));
                        } catch (Exception e) {
                            log.warn("Can't extract toolset {} due to the error", item.getKey().getUrl(), e);
                        }
                    }
                    return result;
                }
            });
            for (ToolSet toolSet : resourceToolsets) {
                deployments.add(to(toolSet));
            }
            Config config = context.getConfig();
            for (ToolSet toolSet : config.getToolsets().values()) {
                if (toolSet.hasAccess(context.getUserRoles())) {
                    deployments.add(to(toolSet));
                }
            }
            for (Deployment view : deploymentService.listAliasViews(context, AliasPresentation.TOOLSET, stored)) {
                deployments.add(to((ToolSet) view));
            }
            return deployments;
        });
    }

    private Future<List<DeploymentData>> getRouters(List<Predicate<Router>> filters) {
        List<DeploymentData> deployments = new ArrayList<>();
        for (Router router : context.getConfig().getRouters().values()) {
            if (router.hasAccess(context.getUserRoles()) && match(filters, router)) {
                deployments.add(RouterData.toData(router));
            }
        }
        // only config aliases have the type router, and their router target is read from the config: no storage read
        for (Deployment view : deploymentService.listAliasViews(context, AliasPresentation.ROUTER, List::of)) {
            if (match(filters, (Router) view)) {
                deployments.add(RouterData.toData((Router) view));
            }
        }
        return Future.succeededFuture(deployments);
    }

    private Future<List<DeploymentData>> getModels(List<Predicate<Model>> filters, Supplier<List<Alias>> stored) {
        List<DeploymentData> deployments = new ArrayList<>();
        Config config = context.getConfig();
        for (Model model : config.getModels().values()) {
            if (model.hasAccess(context.getUserRoles()) && match(filters, model)) {
                deployments.add(to(model));
            }
        }
        return AliasListings.listModels(context, stored).map(views -> {
            for (Model view : views) {
                if (match(filters, view)) {
                    deployments.add(to(view));
                }
            }
            return deployments;
        });
    }

    private static DeploymentData to(Model model) {
        DeploymentData deployment = createModel(model);
        List<String> interfaces = new ArrayList<>();
        if (ModelType.isServedAsChat(model.getType())) {
            interfaces.add(CHAT_IFACE);
        } else {
            interfaces.add(EMBEDDING_IFACE);
        }
        interfaces.addAll(supportedInterfaces(model));
        deployment.setInterfaces(interfaces);
        return deployment;
    }

    private static ApplicationData to(Application app) {
        ApplicationData applicationData = ApplicationData.mapApplication(app);
        List<String> interfaces = new ArrayList<>();
        if (app.getMcp() != null) {
            interfaces.add(MCP_IFACE);
        }
        if (DeploymentEndpointUtil.isInterfaceDeclared(app, InterfaceType.OPENAI_CHAT_COMPLETIONS)) {
            interfaces.add(CHAT_IFACE);
        }
        if (app.getViewerUrl() != null) {
            interfaces.add(CUSTOM_UI_IFACE);
        }
        interfaces.addAll(supportedInterfaces(app));
        applicationData.setInterfaces(interfaces);
        return applicationData;
    }

    private static ToolSetData to(ToolSet toolSet) {
        ToolSetData toolSetData = ToolSetData.toData(toolSet);
        // don't return login status because of performance reasons
        toolSetData.setAuthSettings(null);
        toolSetData.setInterfaces(List.of(MCP_IFACE));
        return toolSetData;
    }

    private static List<String> supportedInterfaces(Deployment deployment) {
        List<String> result = new ArrayList<>();
        for (KnownInterface type : KnownInterface.values()) {
            if (DeploymentEndpointUtil.isInterfaceDeclared(deployment, type)) {
                result.add(type.getValue());
            }
        }
        return result;
    }

    private static class ExecutionPlan {
        List<Predicate<Model>> modelFilters = new ArrayList<>();
        List<Predicate<Application>> appFilters = new ArrayList<>();
        List<Predicate<Router>> routerFilters = new ArrayList<>();
        boolean useToolsets;
        boolean useRouters;
        boolean useApplications;
        boolean useModels;
    }

    private static <T extends Deployment> boolean match(List<Predicate<T>> filters, T app) {
        boolean matched = filters.isEmpty();
        for (Predicate<T> filter : filters) {
            if (filter.test(app)) {
                matched = true;
                break;
            }
        }
        return matched;
    }

}