package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.openapi.annotations.ApiOperation;
import com.epam.aidial.core.openapi.annotations.ApiResponse;
import com.epam.aidial.core.openapi.annotations.ApiSchema;
import com.epam.aidial.core.openapi.annotations.OpenApiDescriptions;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.CopyResourcesRequest;
import com.epam.aidial.core.server.data.FileTarget;
import com.epam.aidial.core.server.data.MoveResourcesRequest;
import com.epam.aidial.core.server.data.SubscribeResourcesRequest;
import com.epam.aidial.core.server.security.AccessService;
import com.epam.aidial.core.server.security.EncryptionService;
import com.epam.aidial.core.server.service.AdminManagedFieldsWriteMode;
import com.epam.aidial.core.server.service.ApplicationSchemaService;
import com.epam.aidial.core.server.service.ApplicationService;
import com.epam.aidial.core.server.service.CatalogSchemaService;
import com.epam.aidial.core.server.service.FileOperationService;
import com.epam.aidial.core.server.service.HeartbeatService;
import com.epam.aidial.core.server.service.OrgUnitService;
import com.epam.aidial.core.server.service.PermissionDeniedException;
import com.epam.aidial.core.server.service.ResourceOperationService;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.server.validation.ApplicationTypeSchemaValidationException;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.data.ResourceEvent;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceType;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.LockService;
import com.epam.aidial.core.storage.service.ResourceService;
import com.epam.aidial.core.storage.service.ResourceTopic;
import io.vertx.core.Future;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpServerResponse;
import lombok.extern.slf4j.Slf4j;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

@Slf4j
public class ResourceOperationController {

    static final Set<ResourceType> SUBSCRIPTION_ALLOWED_TYPES = Set.of(
            ResourceTypes.FILE, ResourceTypes.CONVERSATION, ResourceTypes.PROMPT, ResourceTypes.APPLICATION, ResourceTypes.TOOL_SET,
            ResourceTypes.SKILL, ResourceTypes.PROJECT);

    private final ProxyContext context;
    private final AsyncTaskExecutor taskExecutor;
    private final EncryptionService encryptionService;
    private final ResourceOperationService resourceOperationService;
    private final FileOperationService fileOperationService;
    private final LockService lockService;
    private final AccessService accessService;
    private final HeartbeatService heartbeatService;
    private final OrgUnitService orgUnitService;
    private final ApplicationSchemaService applicationSchemaService;
    private final CatalogSchemaService catalogSchemaService;
    private final ApplicationService applicationService;
    private final ResourceService resourceService;

    public ResourceOperationController(Proxy proxy, ProxyContext context) {
        this.context = context;
        this.taskExecutor = proxy.getTaskExecutor();
        this.encryptionService = proxy.getEncryptionService();
        this.resourceOperationService = proxy.getResourceOperationService();
        this.lockService = proxy.getLockService();
        this.accessService = proxy.getAccessService();
        this.heartbeatService = proxy.getHeartbeatService();
        this.orgUnitService = proxy.getOrgUnitService();
        this.applicationSchemaService = proxy.getApplicationSchemaService();
        this.catalogSchemaService = proxy.getCatalogSchemaService();
        this.applicationService = proxy.getApplicationService();
        this.resourceService = proxy.getResourceService();
        this.fileOperationService = new FileOperationService(resourceService, proxy.getComplexResourceService(), lockService,
                proxy.getInvitationService(), proxy.getShareService(), orgUnitService);
    }

    @ApiOperation(
            method = "POST",
            path = "/v1/ops/resource/move",
            operationId = "moveResource",
            requestBody = @ApiSchema(implementation = MoveResourcesRequest.class,
                    description = "When either URL names a file inside a skill or project, both URLs must name distinct files. "
                            + "Source READ/WRITE and destination WRITE are required at complex roots; SHARE is not required. "
                            + "Example: {\"sourceUrl\":\"skills/public/source/files/refs/a.md\","
                            + "\"destinationUrl\":\"projects/public/destination/files/a.md\",\"overwrite\":false}. "
                            + "A rename inside one resource commits once. Across resources the destination commits first; "
                            + "failed source deletion retains both files and can be retried with overwrite=true. "
                            + "Root shares/publications stay put; plain source shares are revoked only after deletion. Legacy operations are unchanged."),
            tags = {"Files", "Conversations", "Prompts", "Applications", "Toolsets", "Skills", "Projects"},
            responses = {
                    @ApiResponse(code = 200, description = "Success; empty response body"),
                    @ApiResponse(code = 400, description = "Invalid targets, missing source or rejected file mutation; legacy operation errors are unchanged"),
                    @ApiResponse(code = 403),
                    @ApiResponse(code = 404, description = "Complex destination is absent or deleting; create it with PUT /v2/{group}/{bucket}/{resource}. "
                            + "Internal complex paths are hidden."),
                    @ApiResponse(code = 409, description = "For complex file operations, destination file exists and overwrite=false; or a move inside the shared space "
                            + "would change the owning org unit. Whole-resource moves cannot put a skill or project on an org unit's folder."),
                    @ApiResponse(code = 413, description = "A complex file operation exceeds a configured file or total byte limit"),
                    @ApiResponse(code = 500)
            }
    )
    public Future<?> move() {
        context.getRequest()
                .body()
                .compose(buffer -> {
                    MoveResourcesRequest request;
                    try {
                        request = ProxyUtil.convertToObject(buffer, MoveResourcesRequest.class);
                    } catch (Exception e) {
                        log.warn("Invalid request body provided", e);
                        throw new IllegalArgumentException("Can't initiate move resource request. Incorrect body provided");
                    }

                    String sourceUrl = request.getSourceUrl();
                    if (sourceUrl == null) {
                        throw new IllegalArgumentException("sourceUrl must be provided");
                    }

                    String destinationUrl = request.getDestinationUrl();
                    if (destinationUrl == null) {
                        throw new IllegalArgumentException("destinationUrl must be provided");
                    }

                    FileTarget sourceTarget = ResourceDescriptorFactory.fromFileUrl(sourceUrl, encryptionService);
                    FileTarget destinationTarget = ResourceDescriptorFactory.fromFileUrl(destinationUrl, encryptionService);
                    if (sourceTarget.isComplexFile() || destinationTarget.isComplexFile()) {
                        return operateFiles(sourceTarget, destinationTarget, true, request.isOverwrite());
                    }

                    ResourceDescriptor source = sourceTarget.descriptor();
                    ResourceDescriptor destination = destinationTarget.descriptor();

                    if (!source.getType().equals(destination.getType())) {
                        throw new IllegalArgumentException("source and destination resources must be the same type");
                    }
                    rejectAlias(source);

                    if (source.getUrl().equals(destination.getUrl())) {
                        throw new IllegalArgumentException("source and destination resources cannot be the same");
                    }

                    return taskExecutor.submit(() -> {
                        Set<ResourceDescriptor> resources = Set.of(source, destination);
                        Map<ResourceDescriptor, Set<ResourceAccessType>> permissions =
                                accessService.lookupPermissions(resources, context);

                        if (!permissions.get(source).containsAll(ResourceAccessType.ALL)) {
                            throw new PermissionDeniedException("No read and write access to source resource");
                        }

                        if (!permissions.get(destination).contains(ResourceAccessType.WRITE)) {
                            throw new PermissionDeniedException("No write access to destination resource");
                        }

                        // only a DIAL admin's move keeps analyticsSecured: anyone else could carry it into a bucket they control
                        AdminManagedFieldsWriteMode adminManagedFieldsWriteMode = accessService.hasAdminAccess(context)
                                ? AdminManagedFieldsWriteMode.ADMIN_MOVE
                                : AdminManagedFieldsWriteMode.INHERIT_ONLY;
                        List<String> buckets = List.of(source.getBucketLocation(), destination.getBucketLocation());
                        return lockService.underBucketLocks(buckets, () -> {
                            orgUnitService.requireSameUnit(source, destination);
                            resourceOperationService.moveResourceLocked(context, source, destination, request.isOverwrite(),
                                    adminManagedFieldsWriteMode, deployment -> checkSharedCopy(deployment, source, destination));
                            return null;
                        });
                    });
                })
                .onSuccess(ignore -> context.respond(HttpStatus.OK))
                .onFailure(this::handleServiceError);

        return Future.succeededFuture();
    }

    @ApiOperation(
            method = "POST",
            path = "/v1/ops/resource/copy",
            operationId = "copyResource",
            requestBody = @ApiSchema(implementation = CopyResourcesRequest.class,
                    description = "When either URL names a file inside a skill or project, both URLs must name distinct files; all file groups may be combined. "
                            + "Source READ and destination WRITE are checked at complex roots. "
                            + "Example: {\"sourceUrl\":\"files/public/a.md\",\"destinationUrl\":\"skills/public/existing/files/refs/a.md\",\"overwrite\":false}. "
                            + "Complex destinations must already exist. Shares and publications are not copied. Legacy operations are unchanged."),
            tags = {"Files", "Conversations", "Prompts", "Applications", "Toolsets", "Skills", "Projects"},
            responses = {
                    @ApiResponse(code = 200, description = "Success; empty response body"),
                    @ApiResponse(code = 400, description = "Invalid targets, missing source or rejected file mutation; legacy operation errors are unchanged"),
                    @ApiResponse(code = 403),
                    @ApiResponse(code = 404, description = "Complex destination is absent or deleting; create it with PUT /v2/{group}/{bucket}/{resource}. "
                            + "Internal complex paths are hidden."),
                    @ApiResponse(code = 409, description = "For complex file operations, destination file exists and overwrite=false; "
                            + "or a whole-resource copy would put a skill or project on an org unit's folder"),
                    @ApiResponse(code = 413, description = "A complex file operation exceeds a configured file or total byte limit"),
                    @ApiResponse(code = 500)
            }
    )
    public Future<?> copy() {
        context.getRequest()
                .body()
                .compose(buffer -> {
                    CopyResourcesRequest request;
                    try {
                        request = ProxyUtil.convertToObject(buffer, CopyResourcesRequest.class);
                    } catch (Exception e) {
                        throw new IllegalArgumentException("bad request body");
                    }

                    String sourceUrl = request.getSourceUrl();
                    if (sourceUrl == null) {
                        throw new IllegalArgumentException("sourceUrl must be provided");
                    }

                    String destinationUrl = request.getDestinationUrl();
                    if (destinationUrl == null) {
                        throw new IllegalArgumentException("destinationUrl must be provided");
                    }

                    FileTarget sourceTarget = ResourceDescriptorFactory.fromFileUrl(sourceUrl, encryptionService);
                    FileTarget destinationTarget = ResourceDescriptorFactory.fromFileUrl(destinationUrl, encryptionService);
                    if (sourceTarget.isComplexFile() || destinationTarget.isComplexFile()) {
                        return operateFiles(sourceTarget, destinationTarget, false, request.isOverwrite());
                    }

                    ResourceDescriptor source = sourceTarget.descriptor();
                    ResourceDescriptor destination = destinationTarget.descriptor();

                    if (!source.getType().equals(destination.getType())) {
                        throw new IllegalArgumentException("source and destination resources must have same type");
                    }
                    rejectAlias(source);

                    if (source.getUrl().equals(destination.getUrl())) {
                        throw new IllegalArgumentException("source and destination resources must have different urls");
                    }

                    return taskExecutor.submit(() -> {
                        Set<ResourceDescriptor> resources = Set.of(source, destination);
                        Map<ResourceDescriptor, Set<ResourceAccessType>> permissions =
                                accessService.lookupPermissions(resources, context);

                        if (!permissions.get(source).contains(ResourceAccessType.READ)) {
                            throw new PermissionDeniedException("No read access to source resource");
                        }

                        if (!permissions.get(destination).contains(ResourceAccessType.WRITE)) {
                            throw new PermissionDeniedException("No write access to destination resource");
                        }

                        if (source.getType() == ResourceTypes.APPLICATION || source.getType() == ResourceTypes.TOOL_SET) {
                            if (!permissions.get(source).contains(ResourceAccessType.WRITE)) {
                                throw new PermissionDeniedException("No write access to source resource");
                            }
                        }

                        resourceOperationService.copyResource(context, source, destination, request.isOverwrite(),
                                deployment -> checkSharedCopy(deployment, source, destination));
                        return null;
                    });
                })
                .onSuccess(ignore -> context.respond(HttpStatus.OK))
                .onFailure(this::handleServiceError);

        return Future.succeededFuture();
    }

    private Future<?> operateFiles(FileTarget source, FileTarget destination, boolean move, boolean overwrite) {
        return taskExecutor.submit(() -> {
            Set<ResourceDescriptor> roots = new HashSet<>(List.of(source.resource(), destination.resource()));
            Map<ResourceDescriptor, Set<ResourceAccessType>> permissions = accessService.lookupPermissions(roots, context);
            Set<ResourceAccessType> sourcePermissions = move
                    ? Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE) : Set.of(ResourceAccessType.READ);
            if (!permissions.get(source.resource()).containsAll(sourcePermissions)) {
                throw new PermissionDeniedException("You don't have an access to: " + source.resource().getUrl());
            }
            if (!permissions.get(destination.resource()).contains(ResourceAccessType.WRITE)) {
                throw new PermissionDeniedException("You don't have an access to: " + destination.resource().getUrl());
            }
            fileOperationService.copyFile(source, destination, move, overwrite, context.getUserDisplayName());
            return null;
        });
    }

    @ApiOperation(
            method = "POST",
            path = "/v1/ops/resource/subscribe",
            operationId = "subscribeToResources",
            requestBody = @ApiSchema(implementation = SubscribeResourcesRequest.class),
            contentType = "text/event-stream",
            tags = {"Notifications"},
            responses = {
                    @ApiResponse(code = 200, description = OpenApiDescriptions.RESPONSE_SUCCESS,
                            body = @ApiSchema(implementation = ResourceEvent.class), contentTypes = {"text/event-stream"}),
                    @ApiResponse(code = 400, description = OpenApiDescriptions.RESPONSE_BAD_REQUEST),
                    @ApiResponse(code = 401, description = OpenApiDescriptions.RESPONSE_UNAUTHORIZED),
                    @ApiResponse(code = 500, description = OpenApiDescriptions.RESPONSE_SERVER_ERROR)
            }
    )
    public Future<?> subscribe() {
        HttpServerResponse response = context.getResponse();
        Consumer<ResourceEvent> subscriber = this::sendSubscriptionEvent;
        Runnable heartbeat = () -> sendHeartbeat(response);

        context.getRequest()
                .body()
                .compose(buffer -> taskExecutor.submit(() -> parseAndVerifySubscriptionRequest(buffer)))
                .compose(resources -> {
                    response.setChunked(true)
                            .setStatusCode(200)
                            .putHeader(HttpHeaders.CONTENT_TYPE, "text/event-stream")
                            .write(""); // to force writing header

                    return taskExecutor.submit(() -> {
                        ResourceTopic.Subscription subscription =
                                resourceOperationService.subscribeResources(resources, subscriber);
                        heartbeatService.subscribe(heartbeat);
                        return subscription;
                    });
                })
                .onSuccess(subscription -> response.closeHandler(event -> {
                    heartbeatService.unsubscribe(heartbeat);
                    subscription.close();
                }))
                .onFailure(this::handleServiceError);

        return Future.succeededFuture();
    }

    /**
     * A copy into the shared space duplicates the files an application's or toolset's schemas point to. Only DIAL admins
     * could copy there before org units; anyone else must be able to read every such file. A folder is copied with
     * everything below it, which rules or child units may close to the caller even when the folder is readable, so
     * they can't refer to one. A copy into or out of the shared space doesn't keep forwarding callers' tokens either.
     */
    private void checkSharedCopy(Deployment deployment, ResourceDescriptor source, ResourceDescriptor destination) {
        if (!orgUnitService.isEnabled() || accessService.hasAdminAccess(context)) {
            return;
        }
        if (source.isPublic() || destination.isPublic()) {
            // only DIAL admins may let a resource receive callers' tokens, as on a write through a unit role
            deployment.setForwardAuthToken(false);
        }
        if (!destination.isPublic()) {
            return;
        }
        if (deployment instanceof Application application) {
            requireInterceptorsKept(application, source, destination);
        }

        Set<ResourceDescriptor> files = new HashSet<>(catalogSchemaService.getFiles(deployment));
        if (deployment instanceof Application application) {
            files.addAll(applicationSchemaService.getFiles(application));
        }
        Map<ResourceDescriptor, Set<ResourceAccessType>> permissions = accessService.lookupPermissions(files, context);
        for (ResourceDescriptor file : files) {
            if (file.isFolder() || !permissions.get(file).contains(ResourceAccessType.READ)) {
                throw new PermissionDeniedException("No read access to %s, which the resource refers to".formatted(file.getUrl()));
            }
        }
    }

    /**
     * Only DIAL admins set interceptors: a copy or move replacing an application keeps the interceptors it has, and a
     * new one brings them only from the shared space.
     */
    private void requireInterceptorsKept(Application application, ResourceDescriptor source, ResourceDescriptor destination) {
        if (resourceService.hasResource(destination)) {
            ApplicationService.requireSameInterceptors(application, applicationService.getApplication(destination).getValue());
        } else if (!source.isPublic() && !ApplicationService.interceptorsOf(application).isEmpty()) {
            throw new PermissionDeniedException(ApplicationService.ONLY_ADMINS_SET_INTERCEPTORS);
        }
    }

    private Set<ResourceDescriptor> parseAndVerifySubscriptionRequest(Buffer buffer) {
        SubscribeResourcesRequest request;
        try {
            request = ProxyUtil.convertToObject(buffer, SubscribeResourcesRequest.class);
        } catch (Throwable e) {
            throw new IllegalArgumentException("Invalid body provided");
        }

        if (request.getResources() == null || request.getResources().isEmpty()) {
            throw new IllegalArgumentException("resources list must be provided");
        }

        Set<ResourceDescriptor> resources = request.getResources().stream()
                .map(link -> ResourceDescriptorFactory.fromAnyUrl(link.url(), encryptionService))
                .peek(resource -> {
                    if (resource.isFolder()) {
                        throw new IllegalArgumentException("resource folder is not supported: " + resource.getUrl());
                    }

                    if (!SUBSCRIPTION_ALLOWED_TYPES.contains(resource.getType())) {
                        throw new IllegalArgumentException("resource type is not supported: " + resource.getUrl());
                    }
                })
                .collect(Collectors.toSet());

        accessService.lookupPermissions(resources, context).forEach((resource, permissions) -> {
            if (!permissions.contains(ResourceAccessType.READ)) {
                throw new PermissionDeniedException("Resource is not allowed: " + resource.getUrl());
            }
        });

        return resources;
    }

    private void sendSubscriptionEvent(ResourceEvent event) {
        HttpServerResponse response = context.getResponse();

        try {
            ResourceDescriptor resource = ResourceDescriptorFactory.fromAnyUrl(event.getUrl(), encryptionService);

            if (accessService.hasReadAccess(resource, context)) {
                String json = ProxyUtil.convertToString(event);
                response.write("data: " + json + "\n\n");
            }
        } catch (Throwable e) {
            log.warn("Can't send resource event", e);
            response.reset();
        }
    }

    private static void sendHeartbeat(HttpServerResponse response) {
        try {
            response.write(": heartbeat\n\n");
        } catch (Throwable e) {
            log.warn("Can't send a heartbeat", e);
            response.reset();
        }
    }

    /**
     * An alias is written only through its management API, which checks its name, its target and its bucket; a copy or
     * a move would skip those checks. Called once the source and the destination are known to have the same type.
     */
    private static void rejectAlias(ResourceDescriptor source) {
        if (source.getType() == ResourceTypes.ALIAS) {
            throw new IllegalArgumentException("Aliases cannot be copied or moved");
        }
    }

    private void handleServiceError(Throwable error) {
        if (error instanceof IllegalArgumentException) {
            context.respond(HttpStatus.BAD_REQUEST, error.getMessage());
        } else if (error instanceof ApplicationTypeSchemaValidationException e) {
            context.respond(HttpStatus.BAD_REQUEST, "Custom application validation failed " + e.getValidationMessages());
        } else if (error instanceof PermissionDeniedException httpException) {
            context.respond(HttpStatus.FORBIDDEN, httpException.getMessage());
        } else if (error instanceof HttpException httpException) {
            context.respond(httpException.getStatus(), httpException.getMessage());
        } else {
            context.respond(HttpStatus.INTERNAL_SERVER_ERROR, error.getMessage());
        }
    }
}