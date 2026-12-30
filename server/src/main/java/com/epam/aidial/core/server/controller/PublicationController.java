package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.openapi.annotations.ApiOperation;
import com.epam.aidial.core.openapi.annotations.ApiParameter;
import com.epam.aidial.core.openapi.annotations.ApiResponse;
import com.epam.aidial.core.openapi.annotations.ApiSchema;
import com.epam.aidial.core.openapi.annotations.ParameterIn;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.ListPublishedResourcesRequest;
import com.epam.aidial.core.server.data.Publication;
import com.epam.aidial.core.server.data.Publications;
import com.epam.aidial.core.server.data.RejectPublicationRequest;
import com.epam.aidial.core.server.data.ResourceLink;
import com.epam.aidial.core.server.data.Rules;
import com.epam.aidial.core.server.security.AccessService;
import com.epam.aidial.core.server.security.EncryptionService;
import com.epam.aidial.core.server.service.OrgUnitService;
import com.epam.aidial.core.server.service.PermissionDeniedException;
import com.epam.aidial.core.server.service.PublicationService;
import com.epam.aidial.core.server.service.RuleService;
import com.epam.aidial.core.server.util.BucketBuilder;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.server.validation.ApplicationTypeSchemaValidationException;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.data.MetadataBase;
import com.epam.aidial.core.storage.exception.ResourceNotFoundException;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.LockService;
import io.vertx.core.Future;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.Collection;
import java.util.List;

@Slf4j
@RequiredArgsConstructor
public class PublicationController {

    private final AsyncTaskExecutor taskExecutor;
    private final LockService lockService;
    private final AccessService accessService;
    private final EncryptionService encryptService;
    private final PublicationService publicationService;
    private final RuleService ruleService;
    private final OrgUnitService orgUnitService;
    private final ProxyContext context;

    public PublicationController(Proxy proxy, ProxyContext context) {
        this.taskExecutor = proxy.getTaskExecutor();
        this.lockService = proxy.getLockService();
        this.accessService = proxy.getAccessService();
        this.encryptService = proxy.getEncryptionService();
        this.publicationService = proxy.getPublicationService();
        this.ruleService = proxy.getRuleService();
        this.orgUnitService = proxy.getOrgUnitService();
        this.context = context;
    }

    @ApiOperation(
            method = "POST",
            path = "/v1/ops/publication/list",
            operationId = "getPublications",
            tags = {"Publications"},
            requestBody = @ApiSchema(implementation = ResourceLink.class),
            responses = {
                @ApiResponse(code = 200, description = "Success", body = @ApiSchema(implementation = List.class, typeArguments = {Publication.class})),
                @ApiResponse(code = 400),
                @ApiResponse(code = 403),
                @ApiResponse(code = 404),
                @ApiResponse(code = 500)
            }
    )
    public Future<?> listPublications() {
        context.getRequest()
                .body()
                .compose(body -> {
                    String url = ProxyUtil.convertToObject(body, ResourceLink.class).url();
                    ResourceDescriptor resource = decodePublication(url, true);
                    if (resource.isPublic() && orgUnitService.isEnabled() && !isAdmin()) {
                        return taskExecutor.submit(() -> publicationService.listPublicationsToApprove(context, resource));
                    }
                    checkAccess(resource, resource.isPrivate());
                    return taskExecutor.submit(() -> publicationService.listPublications(resource));
                })
                .onSuccess(publications -> context.respond(HttpStatus.OK, new Publications(publications)))
                .onFailure(error -> respondError("Can't list publications", error));

        return Future.succeededFuture();
    }

    @ApiOperation(
            method = "POST",
            path = "/v1/ops/publication/get",
            operationId = "getPublication",
            requestBody = @ApiSchema(implementation = ResourceLink.class),
            tags = {"Publications"},
            responses = {
                    @ApiResponse(code = 200, description = "Success", body = @ApiSchema(implementation = Publication.class)),
                    @ApiResponse(code = 400),
                    @ApiResponse(code = 403),
                    @ApiResponse(code = 404),
                    @ApiResponse(code = 500)
            }
    )
    public Future<?> getPublication() {
        context.getRequest()
                .body()
                .compose(body -> {
                    String url = ProxyUtil.convertToObject(body, ResourceLink.class).url();
                    ResourceDescriptor resource = decodePublication(url, false);
                    if (orgUnitService.isEnabled() && !hasAccess(resource, true)) {
                        return taskExecutor.submit(() -> publicationService.getPublicationToReview(context, resource));
                    }
                    checkAccess(resource, true);
                    return taskExecutor.submit(() -> publicationService.getPublication(resource));
                })
                .onSuccess(publication -> context.respond(HttpStatus.OK, publication))
                .onFailure(error -> respondError("Can't get publication", error));

        return Future.succeededFuture();
    }

    @ApiOperation(
            method = "POST",
            path = "/v1/ops/publication/create",
            operationId = "createPublication",
            requestBody = @ApiSchema(implementation = Publication.class),
            tags = {"Publications"},
            responses = {
                    @ApiResponse(code = 200, description = "Success", body = @ApiSchema(implementation = Publication.class)),
                    @ApiResponse(code = 400),
                    @ApiResponse(code = 403),
                    @ApiResponse(code = 404),
                    @ApiResponse(code = 409, description = "A skill or project target is an org unit's folder"),
                    @ApiResponse(code = 500)
            }
    )
    public Future<?> createPublication() {
        context.getRequest()
                .body()
                .compose(body -> {
                    Publication publication = ProxyUtil.convertToObject(body, Publication.class);
                    return taskExecutor.submit(() -> publicationService.createPublication(context, publication));
                })
                .onSuccess(publication -> context.respond(HttpStatus.OK, publication))
                .onFailure(error -> respondError("Can't create publication", error));

        return Future.succeededFuture();
    }

    @ApiOperation(
            method = "POST",
            path = "/v1/ops/publication/delete",
            operationId = "deletePublication",
            requestBody = @ApiSchema(implementation = ResourceLink.class),
            tags = {"Publications"},
            responses = {
                    @ApiResponse(code = 200, description = "Success"),
                    @ApiResponse(code = 400),
                    @ApiResponse(code = 403),
                    @ApiResponse(code = 404),
                    @ApiResponse(code = 500)
            }
    )
    public Future<?> deletePublication() {
        context.getRequest()
                .body()
                .compose(body -> {
                    String url = ProxyUtil.convertToObject(body, ResourceLink.class).url();
                    ResourceDescriptor resource = decodePublication(url, false);
                    checkAccess(resource, true);
                    return taskExecutor.submit(() -> publicationService.deletePublication(context, resource));
                })
                .onSuccess(publication -> context.respond(HttpStatus.OK))
                .onFailure(error -> respondError("Can't delete publication", error));

        return Future.succeededFuture();
    }

    @ApiOperation(
            method = "POST",
            path = "/v1/ops/publication/update",
            operationId = "updatePublication",
            requestBody = @ApiSchema(implementation = Publication.class),
            tags = {"Publications"},
            responses = {
                    @ApiResponse(code = 200, description = "Success", body = @ApiSchema(implementation = Publication.class)),
                    @ApiResponse(code = 400),
                    @ApiResponse(code = 403),
                    @ApiResponse(code = 404),
                    @ApiResponse(code = 500)
            }
    )
    public Future<?> updatePublication() {
        context.getRequest()
                .body()
                .compose(body -> {
                    Publication publication = ProxyUtil.convertToObject(body, Publication.class);
                    if (!isAdmin()) {
                        throw new HttpException(HttpStatus.FORBIDDEN, "Only admin can update publications");
                    }
                    return taskExecutor.submit(() -> publicationService.updatePublication(context, publication));
                })
                .onSuccess(publication -> context.respond(HttpStatus.OK, publication))
                .onFailure(error -> respondError("Can't update publication", error));

        return Future.succeededFuture();
    }

    @ApiOperation(
            method = "POST",
            path = "/v1/ops/publication/approve",
            operationId = "approvePublication",
            requestBody = @ApiSchema(implementation = ResourceLink.class),
            tags = {"Publications"},
            responses = {
                    @ApiResponse(code = 200, description = "Success", body = @ApiSchema(implementation = Publication.class)),
                    @ApiResponse(code = 400),
                    @ApiResponse(code = 403),
                    @ApiResponse(code = 404),
                    @ApiResponse(code = 409, description = "A skill or project target is an org unit's folder"),
                    @ApiResponse(code = 500)
            }
    )
    public Future<?> approvePublication() {
        context.getRequest()
                .body()
                .compose(body -> {
                    String url = ProxyUtil.convertToObject(body, ResourceLink.class).url();
                    ResourceDescriptor resource = decodePublication(url, false);
                    if (!orgUnitService.isEnabled()) {
                        checkAccess(resource, false);
                    }
                    return taskExecutor.submit(() -> {
                        publicationService.requireAdminOrApprover(context, resource);
                        return lockService.underBucketLock(ResourceDescriptor.PUBLIC_LOCATION,
                                () -> publicationService.approvePublication(context, resource));
                    });
                })
                .onSuccess(publication -> context.respond(HttpStatus.OK, publication))
                .onFailure(error -> respondError("Can't approve publication", error));

        return Future.succeededFuture();
    }

    @ApiOperation(
            method = "POST",
            path = "/v1/ops/publication/reject",
            operationId = "rejectPublication",
            requestBody = @ApiSchema(implementation = RejectPublicationRequest.class),
            tags = {"Publications"},
            responses = {
                    @ApiResponse(code = 200, description = "Success", body = @ApiSchema(implementation = Publication.class)),
                    @ApiResponse(code = 400),
                    @ApiResponse(code = 403),
                    @ApiResponse(code = 404),
                    @ApiResponse(code = 500)
            }
    )
    public Future<?> rejectPublication() {
        context.getRequest()
                .body()
                .compose(body -> {
                    RejectPublicationRequest request = ProxyUtil.convertToObject(body, RejectPublicationRequest.class);
                    String url = request.url();
                    ResourceDescriptor resource = decodePublication(url, false);
                    if (!orgUnitService.isEnabled()) {
                        checkAccess(resource, false);
                    }
                    return taskExecutor.submit(() -> publicationService.rejectPublication(context, resource, request));
                })
                .onSuccess(publication -> context.respond(HttpStatus.OK, publication))
                .onFailure(error -> respondError("Can't reject publication", error));

        return Future.succeededFuture();
    }

    @ApiOperation(
            method = "POST",
            path = "/v1/ops/publication/rule/list",
            operationId = "getPublicationRules",
            requestBody = @ApiSchema(implementation = ResourceLink.class),
            tags = {"Publications"},
            responses = {
                    @ApiResponse(code = 200, description = "Success", body = @ApiSchema(implementation = Rules.class)),
                    @ApiResponse(code = 400),
                    @ApiResponse(code = 403),
                    @ApiResponse(code = 404),
                    @ApiResponse(code = 500)
            }
    )
    public Future<?> listRules() {
        context.getRequest()
                .body()
                .compose(body -> {
                    String url = ProxyUtil.convertToObject(body, ResourceLink.class).url();
                    ResourceDescriptor rule = decodeRule(url);
                    return taskExecutor.submit(() -> {
                        checkRuleAccess(rule);
                        return ruleService.listRules(rule);
                    });
                })
                .onSuccess(rules -> context.respond(HttpStatus.OK, new Rules(rules)))
                .onFailure(error -> respondError("Can't list rules", error));

        return Future.succeededFuture();
    }

    @ApiOperation(
            method = "POST",
            path = "/v1/ops/publication/resource/list",
            operationId = "listPublishedResources",
            requestBody = @ApiSchema(implementation = ListPublishedResourcesRequest.class),
            tags = {"Publications"},
            parameters = {
                    @ApiParameter(name = "permissions", in = ParameterIn.QUERY)
            },
            responses = {
                    @ApiResponse(code = 200, description = "Success", body = @ApiSchema(implementation = Collection.class, typeArguments = {MetadataBase.class})),
                    @ApiResponse(code = 400),
                    @ApiResponse(code = 403),
                    @ApiResponse(code = 404),
                    @ApiResponse(code = 500)
            }
    )
    public Future<?> listPublishedResources() {
        context.getRequest()
                .body()
                .compose(body -> {
                    ListPublishedResourcesRequest request = ProxyUtil.convertToObject(body, ListPublishedResourcesRequest.class);
                    String bucketLocation = BucketBuilder.buildInitiatorBucket(context);
                    String bucket = encryptService.encrypt(bucketLocation);
                    return taskExecutor.submit(() -> {
                        Collection<MetadataBase> metadata =
                                publicationService.listPublishedResources(request, bucket, bucketLocation);
                        if (context.getBooleanRequestQueryParam("permissions")) {
                            accessService.populatePermissions(context, metadata);
                        }
                        return metadata;
                    });
                })
                .onSuccess(metadata -> context.respond(HttpStatus.OK, metadata))
                .onFailure(error -> respondError("Can't list published resources", error));

        return Future.succeededFuture();
    }

    private void respondError(String message, Throwable error) {
        HttpStatus status = HttpStatus.INTERNAL_SERVER_ERROR;
        String body = null;

        if (error instanceof HttpException e) {
            status = e.getStatus();
            body = e.getMessage();
        } else if (error instanceof ResourceNotFoundException) {
            status = HttpStatus.NOT_FOUND;
            body = error.getMessage();
        } else if (error instanceof IllegalArgumentException e) {
            status = HttpStatus.BAD_REQUEST;
            body = e.getMessage();
        } else if (error instanceof ApplicationTypeSchemaValidationException e) {
            status = HttpStatus.BAD_REQUEST;
            body = "Custom application validation failed " + e.getValidationMessages();
        } else if (error instanceof PermissionDeniedException e) {
            status = HttpStatus.FORBIDDEN;
            body = e.getMessage();
        }

        context.respond(status, body);
        
        if (!(error instanceof HttpException)
                && !(error instanceof ResourceNotFoundException)
                && !(error instanceof IllegalArgumentException)
                && !(error instanceof ApplicationTypeSchemaValidationException)
                && !(error instanceof PermissionDeniedException)) {
            log.warn(message, error);
        }
    }

    private ResourceDescriptor decodePublication(String path, boolean allowPublic) {
        ResourceDescriptor resource;
        try {
            resource = ResourceDescriptorFactory.fromAnyUrl(path, encryptService);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid resource: " + path, e);
        }

        if (resource.getType() != ResourceTypes.PUBLICATION) {
            throw new IllegalArgumentException("Invalid resource: " + path);
        }

        if (!allowPublic && resource.isPublic()) {
            throw new IllegalArgumentException("Invalid resource: " + path);
        }

        return resource;
    }

    private ResourceDescriptor decodeRule(String path) {
        try {
            if (!path.startsWith(ResourceDescriptor.PUBLIC_LOCATION)) {
                throw new IllegalArgumentException();
            }

            String folder = path.substring(ResourceDescriptor.PUBLIC_LOCATION.length());
            ResourceDescriptor resource = ResourceDescriptorFactory.fromEncoded(ResourceTypes.RULES, ResourceDescriptor.PUBLIC_BUCKET, ResourceDescriptor.PUBLIC_LOCATION, folder);

            if (!resource.isFolder()) {
                throw new IllegalArgumentException();
            }

            return resource;
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid resource: " + path, e);
        }
    }

    private void checkAccess(ResourceDescriptor resource, boolean allowUser) {
        if (!hasAccess(resource, allowUser)) {
            throw new HttpException(HttpStatus.FORBIDDEN, "Forbidden resource: " + resource.getUrl());
        }
    }

    private boolean hasAccess(ResourceDescriptor resource, boolean allowUser) {
        boolean hasAccess = isAdmin();

        if (!hasAccess && allowUser) {
            String bucket = BucketBuilder.buildInitiatorBucket(context);
            hasAccess = resource.getBucketLocation().equals(bucket);
        }

        return hasAccess;
    }

    private boolean isAdmin() {
        return accessService.hasAdminAccess(context);
    }

    /**
     * Whoever may read the rules may list them. Inside a unit rules grant nothing, so readers of the folder there list
     * them too: Chat loads them when a folder is picked to publish into. A role in a unit below opens the folder only to
     * list the way down, not its rules.
     */
    private void checkRuleAccess(ResourceDescriptor rule) {
        ResourceDescriptor folder = ResourceDescriptorFactory.fromPublicUrl(
                ResourceTypes.FILE.urlSegment() + rule.getUrl().substring(ResourceTypes.RULES.urlSegment().length()));
        if (!accessService.hasReadAccess(rule, context)
                && !(accessService.isInUnit(folder) && accessService.hasReadAccessBesidesRolesBelow(folder, context))) {
            throw new HttpException(HttpStatus.FORBIDDEN, "Forbidden resource: " + rule.getUrl());
        }
    }
}