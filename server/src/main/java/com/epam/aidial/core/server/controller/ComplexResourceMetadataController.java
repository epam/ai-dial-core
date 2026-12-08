package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.openapi.annotations.ApiExtension;
import com.epam.aidial.core.openapi.annotations.ApiOperation;
import com.epam.aidial.core.openapi.annotations.ApiParameter;
import com.epam.aidial.core.openapi.annotations.ApiResponse;
import com.epam.aidial.core.openapi.annotations.ApiSchema;
import com.epam.aidial.core.openapi.annotations.OpenApiDescriptions;
import com.epam.aidial.core.openapi.annotations.ParameterIn;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.security.AccessService;
import com.epam.aidial.core.server.service.resource.ComplexResourceService;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.data.ComplexResourceItemMetadata;
import com.epam.aidial.core.storage.data.MetadataBase;
import com.epam.aidial.core.storage.data.ResourceFolderMetadata;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.google.common.collect.Sets;
import io.vertx.core.Future;
import io.vertx.core.http.HttpHeaders;
import lombok.extern.slf4j.Slf4j;

import java.util.Map;
import java.util.Set;

/**
 * Metadata listing for the v2 complex resource API. In children mode it lists the classified, enriched
 * immediate children of a grouping level; in files mode it lists the files of a resource's current version.
 */
@Slf4j
public class ComplexResourceMetadataController extends AccessControlBaseController {

    private final ComplexResourceService complexResourceService;
    // True to list files of a skill's current version; false to list the children of a grouping level.
    private final boolean filesMode;
    // Optional subfolder inside the version, for files mode.
    private final String subPath;
    // The folder shape of a children-mode path, which a grouping level's listing is filtered by.
    private ResourceDescriptor folderShape;

    public ComplexResourceMetadataController(Proxy proxy, ProxyContext context, boolean filesMode, String subPath) {
        super(proxy, context, false);
        this.complexResourceService = proxy.getComplexResourceService();
        this.filesMode = filesMode;
        this.subPath = subPath;
    }

    private String getContentType() {
        String acceptType = context.getRequest().getHeader(HttpHeaders.ACCEPT);
        return acceptType != null && acceptType.contains(MetadataBase.MIME_TYPE)
                ? MetadataBase.MIME_TYPE
                : "application/json";
    }

    @Override
    @ApiOperation(
            method = "GET",
            path = "/v2/metadata/skills/{bucket}/{path}",
            operationId = "listSkillMetadata",
            tags = {"Skills"},
            parameters = {
                    @ApiParameter(name = "bucket", in = ParameterIn.PATH, description = "The target bucket.", required = true),
                    @ApiParameter(name = "path", in = ParameterIn.PATH, required = true,
                            description = "The grouping folder path within the bucket; empty lists the bucket root."),
                    @ApiParameter(name = "token", in = ParameterIn.QUERY,
                            description = "Continuation token from a previous page; omit for the first page."),
                    @ApiParameter(name = "limit", in = ParameterIn.QUERY, schema = Integer.class,
                            description = "Maximum number of items per page (0-1000, default 100)."),
                    @ApiParameter(name = "recursive", in = ParameterIn.QUERY, schema = Boolean.class,
                            description = "If true, lists the whole subtree; otherwise only immediate children.")
            },
            responses = {
                    @ApiResponse(code = 200, description = "The complex resources and grouping folders at this level",
                            body = @ApiSchema(oneOf = {ResourceFolderMetadata.class, ComplexResourceItemMetadata.class})),
                    @ApiResponse(code = 400, description = "Bad request - limit out of range"),
                    @ApiResponse(code = 403, description = OpenApiDescriptions.FORBIDDEN_OR_CONSENT_ASKED),
                    @ApiResponse(code = 404, description = "Grouping folder not found"),
                    @ApiResponse(code = 500)
            },
            extensions = {
                    @ApiExtension(name = "x-preview", value = "true")
            }
    )
    @ApiOperation(
            method = "GET",
            path = "/v2/metadata/projects/{bucket}/{path}",
            operationId = "listProjectMetadata",
            tags = {"Projects"},
            parameters = {
                    @ApiParameter(name = "bucket", in = ParameterIn.PATH, description = "The target bucket.", required = true),
                    @ApiParameter(name = "path", in = ParameterIn.PATH, required = true,
                            description = "The grouping folder path within the bucket; empty lists the bucket root."),
                    @ApiParameter(name = "token", in = ParameterIn.QUERY,
                            description = "Continuation token from a previous page; omit for the first page."),
                    @ApiParameter(name = "limit", in = ParameterIn.QUERY, schema = Integer.class,
                            description = "Maximum number of items per page (0-1000, default 100)."),
                    @ApiParameter(name = "recursive", in = ParameterIn.QUERY, schema = Boolean.class,
                            description = "If true, lists the whole subtree; otherwise only immediate children.")
            },
            responses = {
                    @ApiResponse(code = 200, description = "The complex resources and grouping folders at this level",
                            body = @ApiSchema(oneOf = {ResourceFolderMetadata.class, ComplexResourceItemMetadata.class})),
                    @ApiResponse(code = 400, description = "Bad request - limit out of range"),
                    @ApiResponse(code = 403, description = OpenApiDescriptions.FORBIDDEN_OR_CONSENT_ASKED),
                    @ApiResponse(code = 404, description = "Grouping folder not found"),
                    @ApiResponse(code = 500)
            },
            extensions = {
                    @ApiExtension(name = "x-preview", value = "true")
            }
    )
    @ApiOperation(
            method = "GET",
            path = "/v2/metadata/skills/{bucket}/{path}/files/{filePath}",
            operationId = "listSkillFileMetadata",
            tags = {"Skills"},
            parameters = {
                    @ApiParameter(name = "bucket", in = ParameterIn.PATH, description = "The target bucket.", required = true),
                    @ApiParameter(name = "path", in = ParameterIn.PATH, required = true,
                            description = "The resource path within the bucket."),
                    @ApiParameter(name = "filePath", in = ParameterIn.PATH, required = true,
                            description = "The relative path of a subfolder inside the resource to scope the listing."),
                    @ApiParameter(name = "token", in = ParameterIn.QUERY,
                            description = "Continuation token from a previous page; omit for the first page."),
                    @ApiParameter(name = "limit", in = ParameterIn.QUERY, schema = Integer.class,
                            description = "Maximum number of items per page (0-1000, default 100)."),
                    @ApiParameter(name = "recursive", in = ParameterIn.QUERY, schema = Boolean.class,
                            description = "If true, lists all files of the current version; otherwise only immediate entries.")
            },
            responses = {
                    @ApiResponse(code = 200, description = "The files of the resource's current version",
                            body = @ApiSchema(implementation = MetadataBase.class)),
                    @ApiResponse(code = 400, description = "Bad request - limit out of range"),
                    @ApiResponse(code = 403, description = OpenApiDescriptions.FORBIDDEN_OR_CONSENT_ASKED),
                    @ApiResponse(code = 404, description = "Resource not found"),
                    @ApiResponse(code = 500)
            },
            extensions = {
                    @ApiExtension(name = "x-preview", value = "true")
            }
    )
    @ApiOperation(
            method = "GET",
            path = "/v2/metadata/projects/{bucket}/{path}/files/{filePath}",
            operationId = "listProjectFileMetadata",
            tags = {"Projects"},
            parameters = {
                    @ApiParameter(name = "bucket", in = ParameterIn.PATH, description = "The target bucket.", required = true),
                    @ApiParameter(name = "path", in = ParameterIn.PATH, required = true,
                            description = "The resource path within the bucket."),
                    @ApiParameter(name = "filePath", in = ParameterIn.PATH, required = true,
                            description = "The relative path of a subfolder inside the resource to scope the listing."),
                    @ApiParameter(name = "token", in = ParameterIn.QUERY,
                            description = "Continuation token from a previous page; omit for the first page."),
                    @ApiParameter(name = "limit", in = ParameterIn.QUERY, schema = Integer.class,
                            description = "Maximum number of items per page (0-1000, default 100)."),
                    @ApiParameter(name = "recursive", in = ParameterIn.QUERY, schema = Boolean.class,
                            description = "If true, lists all files of the current version; otherwise only immediate entries.")
            },
            responses = {
                    @ApiResponse(code = 200, description = "The files of the resource's current version",
                            body = @ApiSchema(implementation = MetadataBase.class)),
                    @ApiResponse(code = 400, description = "Bad request - limit out of range"),
                    @ApiResponse(code = 403, description = OpenApiDescriptions.FORBIDDEN_OR_CONSENT_ASKED),
                    @ApiResponse(code = 404, description = "Resource not found"),
                    @ApiResponse(code = 500)
            },
            extensions = {
                    @ApiExtension(name = "x-preview", value = "true")
            }
    )
    protected Future<?> handle(ResourceDescriptor resource, boolean hasWriteAccess) {
        String token = context.getRequest().getParam("token");
        int limit = Integer.parseInt(context.getRequest().getParam("limit", "100"));
        boolean recursive = Boolean.parseBoolean(context.getRequest().getParam("recursive", "false"));
        if (limit < 0 || limit > 1000) {
            return context.respond(HttpStatus.BAD_REQUEST, "Limit is out of allowed range: [0, 1000]");
        }

        proxy.getTaskExecutor().submit(() -> filesMode
                        ? complexResourceService.listFiles(resource, subPath, token, limit, recursive)
                        : complexResourceService.getMetadata(resource, token, limit, recursive))
                .onSuccess(result -> {
                    if (result == null) {
                        context.respond(HttpStatus.NOT_FOUND);
                    } else {
                        // a path without the trailing slash names a grouping level as an item, which filters nothing
                        boolean grouping = result instanceof ResourceFolderMetadata && !resource.isFolder() && folderShape != null;
                        proxy.getAccessService().filterForbidden(context, grouping ? folderShape : resource, result);
                        context.respond(HttpStatus.OK, getContentType(), result);
                    }
                })
                .onFailure(error -> {
                    log.warn("Failed to list metadata: {}", resource.getUrl(), error);
                    context.respond(error, "Failed to list metadata: " + resource.getUrl());
                });

        return Future.succeededFuture();
    }

    /**
     * Entry point for the children-listing metadata route, where the target path may name either a
     * specific skill or a grouping folder - the client has no way to know which up front, so a share
     * could be recorded against either shape. Both candidates are checked and their permissions unioned;
     * the item-shaped resource is used for the actual lookup afterward, since
     * {@link ComplexResourceService#getMetadata} resolves the real shape itself via the marker check.
     */
    public Future<?> handle(String itemResourceUrl, String folderResourceUrl) {
        ResourceDescriptor itemResource;
        ResourceDescriptor folderResource;

        try {
            itemResource = ResourceDescriptorFactory.fromAnyUrl(itemResourceUrl, proxy.getEncryptionService());
            folderResource = ResourceDescriptorFactory.fromAnyUrl(folderResourceUrl, proxy.getEncryptionService());
        } catch (Exception e) {
            String errorMessage = e.getMessage() != null ? e.getMessage() : ("Invalid resource url provided: " + itemResourceUrl);
            return context.respond(HttpStatus.BAD_REQUEST, errorMessage);
        }

        ResourceDescriptor finalItemResource = itemResource;
        ResourceDescriptor finalFolderResource = folderResource;
        folderShape = folderResource.isFolder() ? folderResource : null;
        Set<ResourceDescriptor> resourcesToCheck = itemResource.equals(folderResource)
                ? Set.of(itemResource)
                : Set.of(itemResource, folderResource);

        return proxy.getTaskExecutor()
                .submit(() -> {
                    AccessService service = proxy.getAccessService();
                    Map<ResourceDescriptor, Set<ResourceAccessType>> permissions = service.lookupPermissions(resourcesToCheck, context);
                    Set<ResourceAccessType> granted = Sets.union(
                            permissions.getOrDefault(finalItemResource, Set.of()),
                            permissions.getOrDefault(finalFolderResource, Set.of())).immutableCopy();
                    return new Lookup(granted, !granted.contains(ResourceAccessType.READ)
                            && service.isConsentAskable(finalItemResource, Set.of(ResourceAccessType.READ), context));
                })
                .compose(lookup -> {
                    if (lookup.permissions().contains(ResourceAccessType.READ)) {
                        return handle(finalItemResource, lookup.permissions().contains(ResourceAccessType.WRITE));
                    } else {
                        respondForbidden(itemResourceUrl, lookup.consentAskable());
                        return Future.succeededFuture();
                    }
                });
    }
}
