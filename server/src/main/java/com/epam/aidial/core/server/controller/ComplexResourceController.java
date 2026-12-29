package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.openapi.annotations.ApiExtension;
import com.epam.aidial.core.openapi.annotations.ApiHeader;
import com.epam.aidial.core.openapi.annotations.ApiOperation;
import com.epam.aidial.core.openapi.annotations.ApiParameter;
import com.epam.aidial.core.openapi.annotations.ApiResponse;
import com.epam.aidial.core.openapi.annotations.ApiSchema;
import com.epam.aidial.core.openapi.annotations.OpenApiDescriptions;
import com.epam.aidial.core.openapi.annotations.ParameterIn;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.folder.FolderResourceMarker;
import com.epam.aidial.core.server.service.ResourceOperationService;
import com.epam.aidial.core.server.service.resource.ComplexResourceHandler;
import com.epam.aidial.core.server.service.resource.ComplexResourceService;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.vertx.stream.InputStreamReader;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.service.ResourceService;
import com.epam.aidial.core.storage.util.EtagHeader;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.http.impl.HttpUtils;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.mutable.MutableObject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Whole-resource (folder-as-resource) controller for the v2 API. Handles the HTTP concerns (multipart
 * decoding for PUT, ZIP streaming for GET) and delegates the resource logic to {@link ComplexResourceService}
 * using a per-type handler keyed by URL group.
 */
@Slf4j
public class ComplexResourceController extends AccessControlBaseController {

    private final ComplexResourceService complexResourceService;
    private final ResourceOperationService resourceOperationService;
    // Relative path of a single file inside the resource; null for whole-resource operations.
    private final String filePath;
    // True for DIAL grouping-folder operations (trailing-slash route).
    private final boolean folderOp;

    public ComplexResourceController(Proxy proxy, ProxyContext context, boolean isWriteAccess) {
        this(proxy, context, isWriteAccess, null, false);
    }

    public ComplexResourceController(Proxy proxy, ProxyContext context, boolean isWriteAccess, String filePath) {
        this(proxy, context, isWriteAccess, filePath, false);
    }

    public ComplexResourceController(Proxy proxy, ProxyContext context, boolean isWriteAccess, boolean folderOp) {
        this(proxy, context, isWriteAccess, null, folderOp);
    }

    private ComplexResourceController(Proxy proxy, ProxyContext context, boolean isWriteAccess, String filePath, boolean folderOp) {
        super(proxy, context, isWriteAccess);
        this.complexResourceService = proxy.getComplexResourceService();
        this.resourceOperationService = proxy.getResourceOperationService();
        this.filePath = filePath;
        this.folderOp = folderOp;
    }

    @ApiOperation(
            method = "GET",
            path = "/v2/skills/{bucket}/{path}/",
            operationId = "downloadSkillGroupingFolder",
            tags = {"Skills"},
            parameters = {
                    @ApiParameter(name = "bucket", in = ParameterIn.PATH, description = "The target bucket.", required = true),
                    @ApiParameter(name = "path", in = ParameterIn.PATH, description = "The grouping folder path within the bucket.", required = true)
            },
            responses = {
                    @ApiResponse(code = 400, description = "Path is a folder; use metadata listing"),
                    @ApiResponse(code = 403, description = OpenApiDescriptions.FORBIDDEN_OR_CONSENT_ASKED),
                    @ApiResponse(code = 500)
            },
            extensions = {
                    @ApiExtension(name = "x-preview", value = "true")
            }
    )
    @ApiOperation(
            method = "GET",
            path = "/v2/projects/{bucket}/{path}/",
            operationId = "downloadProjectGroupingFolder",
            tags = {"Projects"},
            parameters = {
                    @ApiParameter(name = "bucket", in = ParameterIn.PATH, description = "The target bucket.", required = true),
                    @ApiParameter(name = "path", in = ParameterIn.PATH, description = "The grouping folder path within the bucket.", required = true)
            },
            responses = {
                    @ApiResponse(code = 400, description = "Path is a folder; use metadata listing"),
                    @ApiResponse(code = 403, description = OpenApiDescriptions.FORBIDDEN_OR_CONSENT_ASKED),
                    @ApiResponse(code = 500)
            },
            extensions = {
                    @ApiExtension(name = "x-preview", value = "true")
            }
    )
    @Override
    protected Future<?> handle(ResourceDescriptor resource, boolean hasWriteAccess) {
        ComplexResourceHandler handler = ComplexResourceService.handler(resource.getType());
        if (handler == null) {
            return context.respond(HttpStatus.BAD_REQUEST, "Unsupported folder resource type: " + resource.getType().group());
        }

        HttpMethod method = context.getRequest().method();
        if (folderOp) {
            if (HttpMethod.PUT.equals(method)) {
                return putFolderCreate(resource);
            }
            if (HttpMethod.DELETE.equals(method)) {
                return deleteFolderTarget(resource);
            }
            if (HttpMethod.GET.equals(method)) {
                // A trailing-slash GET is never a valid whole-resource retrieval.
                return context.respond(HttpStatus.BAD_REQUEST, "Path is a folder; use metadata listing: " + resource.getUrl());
            }
            return context.respond(HttpStatus.METHOD_NOT_ALLOWED);
        }
        if (filePath != null) {
            if (HttpMethod.PUT.equals(method)) {
                return putFile(resource, handler);
            }
            if (HttpMethod.GET.equals(method)) {
                return getFile(resource);
            }
            if (HttpMethod.DELETE.equals(method)) {
                return deleteFile(resource, handler);
            }
            return context.respond(HttpStatus.METHOD_NOT_ALLOWED);
        }
        if (HttpMethod.PUT.equals(method)) {
            return put(resource, handler);
        }
        if (HttpMethod.GET.equals(method)) {
            return get(resource);
        }
        if (HttpMethod.DELETE.equals(method)) {
            return delete(resource);
        }
        return context.respond(HttpStatus.METHOD_NOT_ALLOWED);
    }

    @ApiOperation(
            method = "PUT",
            path = "/v2/skills/{bucket}/{path}",
            operationId = "uploadSkillFolder",
            tags = {"Skills"},
            contentType = "multipart/form-data",
            parameters = {
                    @ApiParameter(name = "bucket", in = ParameterIn.PATH, description = "The target bucket.", required = true),
                    @ApiParameter(name = "path", in = ParameterIn.PATH, description = "The resource path within the bucket.", required = true),
                    @ApiParameter(name = "If-Match", in = ParameterIn.HEADER,
                        description = "ETag of the version to replace. Use * to overwrite any existing version, or omit to create only if not exists.")
            },
            requestBody = @ApiSchema(implementation = byte[].class),
            responses = {
                    @ApiResponse(code = 200, description = "Folder resource uploaded successfully",
                            headers = {
                                    @ApiHeader(name = "ETag", description = "The ETag of the uploaded resource version")
                            }),
                    @ApiResponse(code = 400, description = "Bad request - invalid content type or malformed request"),
                    @ApiResponse(code = 403, description = OpenApiDescriptions.FORBIDDEN_OR_CONSENT_ASKED),
                    @ApiResponse(code = 404),
                    @ApiResponse(code = 409, description = "An org unit holds this path"),
                    @ApiResponse(code = 412, description = "Precondition failed - ETag mismatch"),
                    @ApiResponse(code = 500)
            },
            extensions = {
                    @ApiExtension(name = "x-preview", value = "true")
            }
    )
    @ApiOperation(
            method = "PUT",
            path = "/v2/projects/{bucket}/{path}",
            operationId = "uploadProjectFolder",
            tags = {"Projects"},
            contentType = "multipart/form-data",
            parameters = {
                    @ApiParameter(name = "bucket", in = ParameterIn.PATH, description = "The target bucket.", required = true),
                    @ApiParameter(name = "path", in = ParameterIn.PATH, description = "The resource path within the bucket.", required = true),
                    @ApiParameter(name = "If-Match", in = ParameterIn.HEADER,
                        description = "ETag of the version to replace. Use * to overwrite any existing version, or omit to create only if not exists.")
            },
            requestBody = @ApiSchema(implementation = byte[].class),
            responses = {
                    @ApiResponse(code = 200, description = "Folder resource uploaded successfully",
                            headers = {
                                    @ApiHeader(name = "ETag", description = "The ETag of the uploaded resource version")
                            }),
                    @ApiResponse(code = 400, description = "Bad request - invalid content type or malformed request"),
                    @ApiResponse(code = 403, description = OpenApiDescriptions.FORBIDDEN_OR_CONSENT_ASKED),
                    @ApiResponse(code = 404),
                    @ApiResponse(code = 409, description = "An org unit holds this path"),
                    @ApiResponse(code = 412, description = "Precondition failed - ETag mismatch"),
                    @ApiResponse(code = 500)
            },
            extensions = {
                    @ApiExtension(name = "x-preview", value = "true")
            }
    )
    private Future<?> put(ResourceDescriptor resource, ComplexResourceHandler handler) {
        HttpServerRequest request = context.getRequest();
        String contentType = request.getHeader(HttpHeaderNames.CONTENT_TYPE);
        if (contentType == null || !HttpUtils.isValidMultipartContentType(contentType)) {
            return context.respond(HttpStatus.BAD_REQUEST, "Request must have a valid multipart/form-data content-type");
        }

        String author = context.getUserDisplayName();
        EtagHeader etag = ProxyUtil.etag(request);

        // Multipart parts arrive sequentially on the event loop; buffer each so the blocking commit can
        // run on a worker thread. The whole request is already size-capped by the proxy.
        Map<String, Buffer> uploads = new LinkedHashMap<>();
        Promise<Void> received = Promise.promise();
        request.setExpectMultipart(true)
                .uploadHandler(upload -> {
                    Buffer buffer = Buffer.buffer();
                    upload.handler(buffer::appendBuffer);
                    upload.endHandler(v -> uploads.put(upload.filename(), buffer));
                    upload.exceptionHandler(received::tryFail);
                })
                .endHandler(v -> received.tryComplete())
                .exceptionHandler(received::tryFail);

        received.future()
                .compose(v -> proxy.getTaskExecutor().submit(() -> complexResourceService.put(resource, handler, uploads, etag, author)))
                .compose(aggregateEtag -> context.putHeader(HttpHeaders.ETAG, aggregateEtag)
                        .exposeHeaders()
                        .respond(HttpStatus.OK)
                        .mapEmpty())
                .recover(error -> {
                    log.warn("Failed to upload resource: {}", resource.getUrl(), error);
                    return context.respond(error, "Failed to upload resource: " + resource.getUrl()).mapEmpty();
                });
        return Future.succeededFuture();
    }

    @ApiOperation(
            method = "PUT",
            path = "/v2/skills/{bucket}/{path}/",
            operationId = "createSkillGroupingFolder",
            tags = {"Skills"},
            parameters = {
                    @ApiParameter(name = "bucket", in = ParameterIn.PATH, description = "The target bucket.", required = true),
                    @ApiParameter(name = "path", in = ParameterIn.PATH, description = "The grouping folder path within the bucket.", required = true)
            },
            responses = {
                    @ApiResponse(code = 200, description = "Grouping folder created successfully",
                            headers = {
                                    @ApiHeader(name = "ETag", description = "The ETag of the created grouping folder")
                            }),
                    @ApiResponse(code = 400, description = "Bad request - the folder already exists or a resource/folder name collision was detected"),
                    @ApiResponse(code = 403, description = OpenApiDescriptions.FORBIDDEN_OR_CONSENT_ASKED),
                    @ApiResponse(code = 404),
                    @ApiResponse(code = 500)
            },
            extensions = {
                    @ApiExtension(name = "x-preview", value = "true")
            }
    )
    @ApiOperation(
            method = "PUT",
            path = "/v2/projects/{bucket}/{path}/",
            operationId = "createProjectGroupingFolder",
            tags = {"Projects"},
            parameters = {
                    @ApiParameter(name = "bucket", in = ParameterIn.PATH, description = "The target bucket.", required = true),
                    @ApiParameter(name = "path", in = ParameterIn.PATH, description = "The grouping folder path within the bucket.", required = true)
            },
            responses = {
                    @ApiResponse(code = 200, description = "Grouping folder created successfully",
                            headers = {
                                    @ApiHeader(name = "ETag", description = "The ETag of the created grouping folder")
                            }),
                    @ApiResponse(code = 400, description = "Bad request - the folder already exists or a resource/folder name collision was detected"),
                    @ApiResponse(code = 403, description = OpenApiDescriptions.FORBIDDEN_OR_CONSENT_ASKED),
                    @ApiResponse(code = 404),
                    @ApiResponse(code = 500)
            },
            extensions = {
                    @ApiExtension(name = "x-preview", value = "true")
            }
    )
    private Future<?> putFolderCreate(ResourceDescriptor resource) {
        String author = context.getUserDisplayName();
        proxy.getTaskExecutor().submit(() -> complexResourceService.createFolder(resource, author))
                .compose(etag -> context.putHeader(HttpHeaders.ETAG, etag)
                        .exposeHeaders()
                        .respond(HttpStatus.OK)
                        .mapEmpty())
                .recover(error -> {
                    log.warn("Failed to create folder: {}", resource.getUrl(), error);
                    return context.respond(error, "Failed to create folder: " + resource.getUrl()).mapEmpty();
                });
        return Future.succeededFuture();
    }

    @ApiOperation(
            method = "DELETE",
            path = "/v2/skills/{bucket}/{path}/",
            operationId = "deleteSkillGroupingFolder",
            tags = {"Skills"},
            parameters = {
                    @ApiParameter(name = "bucket", in = ParameterIn.PATH, description = "The target bucket.", required = true),
                    @ApiParameter(name = "path", in = ParameterIn.PATH, description = "The grouping folder path within the bucket.", required = true),
                    @ApiParameter(name = "If-Match", in = ParameterIn.HEADER,
                            description = "ETag of the folder to delete. Use * to delete regardless of the current ETag.")
            },
            responses = {
                    @ApiResponse(code = 200, description = "Grouping folder deleted successfully"),
                    @ApiResponse(code = 400),
                    @ApiResponse(code = 403, description = OpenApiDescriptions.FORBIDDEN_OR_CONSENT_ASKED),
                    @ApiResponse(code = 404, description = "Grouping folder not found"),
                    @ApiResponse(code = 409, description = "Conflict - the folder is not empty"),
                    @ApiResponse(code = 412, description = "Precondition failed - ETag mismatch"),
                    @ApiResponse(code = 500)
            },
            extensions = {
                    @ApiExtension(name = "x-preview", value = "true")
            }
    )
    @ApiOperation(
            method = "DELETE",
            path = "/v2/projects/{bucket}/{path}/",
            operationId = "deleteProjectGroupingFolder",
            tags = {"Projects"},
            parameters = {
                    @ApiParameter(name = "bucket", in = ParameterIn.PATH, description = "The target bucket.", required = true),
                    @ApiParameter(name = "path", in = ParameterIn.PATH, description = "The grouping folder path within the bucket.", required = true),
                    @ApiParameter(name = "If-Match", in = ParameterIn.HEADER,
                            description = "ETag of the folder to delete. Use * to delete regardless of the current ETag.")
            },
            responses = {
                    @ApiResponse(code = 200, description = "Grouping folder deleted successfully"),
                    @ApiResponse(code = 400),
                    @ApiResponse(code = 403, description = OpenApiDescriptions.FORBIDDEN_OR_CONSENT_ASKED),
                    @ApiResponse(code = 404, description = "Grouping folder not found"),
                    @ApiResponse(code = 409, description = "Conflict - the folder is not empty"),
                    @ApiResponse(code = 412, description = "Precondition failed - ETag mismatch"),
                    @ApiResponse(code = 500)
            },
            extensions = {
                    @ApiExtension(name = "x-preview", value = "true")
            }
    )
    private Future<?> deleteFolderTarget(ResourceDescriptor resource) {
        EtagHeader etag = ProxyUtil.etag(context.getRequest());
        proxy.getTaskExecutor().submit(() -> {
            complexResourceService.deleteFolder(resource, etag);
            return null;
        })
                .compose(v -> context.respond(HttpStatus.OK).mapEmpty())
                .recover(error -> {
                    log.warn("Failed to delete folder: {}", resource.getUrl(), error);
                    return context.respond(error, "Failed to delete folder: " + resource.getUrl()).mapEmpty();
                });
        return Future.succeededFuture();
    }

    @ApiOperation(
            method = "GET",
            path = "/v2/skills/{bucket}/{path}",
            operationId = "downloadSkillFolder",
            tags = {"Skills"},
            parameters = {
                    @ApiParameter(name = "bucket", in = ParameterIn.PATH, description = "The target bucket.", required = true),
                    @ApiParameter(name = "path", in = ParameterIn.PATH, description = "The resource path within the bucket.", required = true)
            },
            responses = {
                    @ApiResponse(code = 200, description = "Folder resource downloaded as ZIP archive",
                            body = @ApiSchema(implementation = byte[].class),
                            contentTypes = {"application/zip"},
                            headers = {
                                    @ApiHeader(name = "ETag", description = "The ETag of the resource version"),
                                    @ApiHeader(name = "Content-Length", description = "Size of the ZIP archive in bytes", schema = Integer.class)
                            }),
                    @ApiResponse(code = 400),
                    @ApiResponse(code = 403, description = OpenApiDescriptions.FORBIDDEN_OR_CONSENT_ASKED),
                    @ApiResponse(code = 404, description = "Folder resource not found"),
                    @ApiResponse(code = 500)
            },
            extensions = {
                    @ApiExtension(name = "x-preview", value = "true")
            }
    )
    @ApiOperation(
            method = "GET",
            path = "/v2/projects/{bucket}/{path}",
            operationId = "downloadProjectFolder",
            tags = {"Projects"},
            parameters = {
                    @ApiParameter(name = "bucket", in = ParameterIn.PATH, description = "The target bucket.", required = true),
                    @ApiParameter(name = "path", in = ParameterIn.PATH, description = "The resource path within the bucket.", required = true)
            },
            responses = {
                    @ApiResponse(code = 200, description = "Folder resource downloaded as ZIP archive",
                            body = @ApiSchema(implementation = byte[].class),
                            contentTypes = {"application/zip"},
                            headers = {
                                    @ApiHeader(name = "ETag", description = "The ETag of the resource version"),
                                    @ApiHeader(name = "Content-Length", description = "Size of the ZIP archive in bytes", schema = Integer.class)
                            }),
                    @ApiResponse(code = 400),
                    @ApiResponse(code = 403, description = OpenApiDescriptions.FORBIDDEN_OR_CONSENT_ASKED),
                    @ApiResponse(code = 404, description = "Folder resource not found"),
                    @ApiResponse(code = 500)
            },
            extensions = {
                    @ApiExtension(name = "x-preview", value = "true")
            }
    )
    private Future<?> get(ResourceDescriptor resource) {
        proxy.getTaskExecutor().submit(() -> complexResourceService.getResourceMarkerOrRejectFolder(resource))
                .compose(document -> {
                    if (document == null) {
                        return context.respond(HttpStatus.NOT_FOUND).mapEmpty();
                    }
                    downloadArchive(resource, document);
                    return Future.succeededFuture();
                })
                .recover(error -> {
                    log.warn("Failed to download resource: {}", resource.getUrl(), error);
                    return context.respond(error, "Failed to download resource: " + resource.getUrl()).mapEmpty();
                });
        return Future.succeededFuture();
    }

    @ApiOperation(
            method = "DELETE",
            path = "/v2/skills/{bucket}/{path}",
            operationId = "deleteSkillFolder",
            tags = {"Skills"},
            parameters = {
                    @ApiParameter(name = "bucket", in = ParameterIn.PATH, description = "The target bucket.", required = true),
                    @ApiParameter(name = "path", in = ParameterIn.PATH, description = "The resource path within the bucket.", required = true),
                    @ApiParameter(name = "If-Match", in = ParameterIn.HEADER,
                            description = "ETag of the version to delete. Use * to delete any existing version.")
            },
            responses = {
                    @ApiResponse(code = 200, description = "Folder resource deleted successfully"),
                    @ApiResponse(code = 400),
                    @ApiResponse(code = 403, description = OpenApiDescriptions.FORBIDDEN_OR_CONSENT_ASKED),
                    @ApiResponse(code = 404, description = "Folder resource not found"),
                    @ApiResponse(code = 412, description = "Precondition failed - ETag mismatch"),
                    @ApiResponse(code = 500)
            },
            extensions = {
                    @ApiExtension(name = "x-preview", value = "true")
            }
    )
    @ApiOperation(
            method = "DELETE",
            path = "/v2/projects/{bucket}/{path}",
            operationId = "deleteProjectFolder",
            tags = {"Projects"},
            parameters = {
                    @ApiParameter(name = "bucket", in = ParameterIn.PATH, description = "The target bucket.", required = true),
                    @ApiParameter(name = "path", in = ParameterIn.PATH, description = "The resource path within the bucket.", required = true),
                    @ApiParameter(name = "If-Match", in = ParameterIn.HEADER,
                            description = "ETag of the version to delete. Use * to delete any existing version.")
            },
            responses = {
                    @ApiResponse(code = 200, description = "Folder resource deleted successfully"),
                    @ApiResponse(code = 400),
                    @ApiResponse(code = 403, description = OpenApiDescriptions.FORBIDDEN_OR_CONSENT_ASKED),
                    @ApiResponse(code = 404, description = "Folder resource not found"),
                    @ApiResponse(code = 412, description = "Precondition failed - ETag mismatch"),
                    @ApiResponse(code = 500)
            },
            extensions = {
                    @ApiExtension(name = "x-preview", value = "true")
            }
    )
    private Future<?> delete(ResourceDescriptor resource) {
        EtagHeader etag = ProxyUtil.etag(context.getRequest());
        proxy.getTaskExecutor().submit(() -> resourceOperationService.deleteResource(context, resource, etag))
                .compose(deleted -> {
                    if (!deleted) {
                        return context.respond(HttpStatus.NOT_FOUND, "Resource not found: " + resource.getUrl()).mapEmpty();
                    }
                    return context.respond(HttpStatus.OK).mapEmpty();
                })
                .recover(error -> {
                    log.warn("Failed to delete resource: {}", resource.getUrl(), error);
                    return context.respond(error, "Failed to delete resource: " + resource.getUrl()).mapEmpty();
                });
        return Future.succeededFuture();
    }

    @ApiOperation(
            method = "PUT",
            path = "/v2/skills/{bucket}/{path}/files/{filePath}",
            operationId = "uploadSkillFile",
            tags = {"Skills"},
            contentType = "multipart/form-data",
            parameters = {
                    @ApiParameter(name = "bucket", in = ParameterIn.PATH, description = "The target bucket.", required = true),
                    @ApiParameter(name = "path", in = ParameterIn.PATH, description = "The resource path within the bucket.", required = true),
                    @ApiParameter(name = "filePath", in = ParameterIn.PATH, description = "The relative path of the file within the skill.", required = true),
                    @ApiParameter(name = "If-Match", in = ParameterIn.HEADER,
                            description = "ETag of the skill version. The file is added/replaced in the skill atomically.")
            },
            requestBody = @ApiSchema(implementation = byte[].class),
            responses = {
                    @ApiResponse(code = 200, description = "File uploaded successfully",
                            headers = {
                                    @ApiHeader(name = "ETag", description = "The new ETag of the skill after file upload")
                            }),
                    @ApiResponse(code = 400, description = "Bad request - invalid content type or malformed request"),
                    @ApiResponse(code = 403, description = OpenApiDescriptions.FORBIDDEN_OR_CONSENT_ASKED),
                    @ApiResponse(code = 404),
                    @ApiResponse(code = 412, description = "Precondition failed - ETag mismatch"),
                    @ApiResponse(code = 500)
            },
            extensions = {
                    @ApiExtension(name = "x-preview", value = "true")
            }
    )
    @ApiOperation(
            method = "PUT",
            path = "/v2/projects/{bucket}/{path}/files/{filePath}",
            operationId = "uploadProjectFile",
            tags = {"Projects"},
            contentType = "multipart/form-data",
            parameters = {
                    @ApiParameter(name = "bucket", in = ParameterIn.PATH, description = "The target bucket.", required = true),
                    @ApiParameter(name = "path", in = ParameterIn.PATH, description = "The resource path within the bucket.", required = true),
                    @ApiParameter(name = "filePath", in = ParameterIn.PATH, description = "The relative path of the file within the project.", required = true),
                    @ApiParameter(name = "If-Match", in = ParameterIn.HEADER,
                            description = "ETag of the project version. The file is added/replaced in the project atomically.")
            },
            requestBody = @ApiSchema(implementation = byte[].class),
            responses = {
                    @ApiResponse(code = 200, description = "File uploaded successfully",
                            headers = {
                                    @ApiHeader(name = "ETag", description = "The new ETag of the project after file upload")
                            }),
                    @ApiResponse(code = 400, description = "Bad request - invalid content type or malformed request"),
                    @ApiResponse(code = 403, description = OpenApiDescriptions.FORBIDDEN_OR_CONSENT_ASKED),
                    @ApiResponse(code = 404),
                    @ApiResponse(code = 412, description = "Precondition failed - ETag mismatch"),
                    @ApiResponse(code = 500)
            },
            extensions = {
                    @ApiExtension(name = "x-preview", value = "true")
            }
    )
    private Future<?> putFile(ResourceDescriptor resource, ComplexResourceHandler handler) {
        HttpServerRequest request = context.getRequest();
        String contentType = request.getHeader(HttpHeaderNames.CONTENT_TYPE);
        if (contentType == null || !HttpUtils.isValidMultipartContentType(contentType)) {
            return context.respond(HttpStatus.BAD_REQUEST, "Request must have a valid multipart/form-data content-type");
        }

        String author = context.getUserDisplayName();
        EtagHeader etag = ProxyUtil.etag(request);

        MutableObject<Buffer> bufferRef = new MutableObject<>();
        Promise<Void> received = Promise.promise();
        request.setExpectMultipart(true)
                .uploadHandler(upload -> {
                    Buffer buffer = Buffer.buffer();
                    upload.handler(buffer::appendBuffer);
                    upload.endHandler(v -> {
                        if (bufferRef.get() != null) {
                            throw new HttpException(HttpStatus.BAD_REQUEST, "Exactly one file part is required");
                        }
                        bufferRef.setValue(buffer);
                    });
                    upload.exceptionHandler(received::tryFail);
                })
                .endHandler(v -> received.tryComplete())
                .exceptionHandler(received::tryFail);

        received.future()
                .compose(v -> {
                    Buffer buffer = bufferRef.get();
                    if (buffer == null) {
                        throw new HttpException(HttpStatus.BAD_REQUEST, "Exactly one file part is required");
                    }
                    byte[] content = buffer.getBytes();
                    return proxy.getTaskExecutor().submit(() ->
                            complexResourceService.putFile(resource, handler, filePath, content, etag, author));
                })
                .compose(aggregateEtag -> context.putHeader(HttpHeaders.ETAG, aggregateEtag)
                        .exposeHeaders()
                        .respond(HttpStatus.OK)
                        .mapEmpty())
                .recover(error -> {
                    log.warn("Failed to upload file to resource: {}", resource.getUrl(), error);
                    return context.respond(error, "Failed to upload file to resource: " + resource.getUrl()).mapEmpty();
                });
        return Future.succeededFuture();
    }

    @ApiOperation(
            method = "GET",
            path = "/v2/skills/{bucket}/{path}/files/{filePath}",
            operationId = "downloadSkillFile",
            tags = {"Skills"},
            parameters = {
                    @ApiParameter(name = "bucket", in = ParameterIn.PATH, description = "The target bucket.", required = true),
                    @ApiParameter(name = "path", in = ParameterIn.PATH, description = "The resource path within the bucket.", required = true),
                    @ApiParameter(name = "filePath", in = ParameterIn.PATH, description = "The relative path of the file within the skill.", required = true)
            },
            responses = {
                    @ApiResponse(code = 200, description = "File downloaded successfully",
                            body = @ApiSchema(implementation = byte[].class),
                            headers = {
                                    @ApiHeader(name = "ETag", description = "The ETag of the skill version"),
                                    @ApiHeader(name = "Content-Type", description = "MIME type of the file"),
                                    @ApiHeader(name = "Content-Length", description = "Size of the file in bytes", schema = Long.class)
                            }),
                    @ApiResponse(code = 403, description = OpenApiDescriptions.FORBIDDEN_OR_CONSENT_ASKED),
                    @ApiResponse(code = 404, description = "File or skill not found"),
                    @ApiResponse(code = 500)
            },
            extensions = {
                    @ApiExtension(name = "x-preview", value = "true")
            }
    )
    @ApiOperation(
            method = "GET",
            path = "/v2/projects/{bucket}/{path}/files/{filePath}",
            operationId = "downloadProjectFile",
            tags = {"Projects"},
            parameters = {
                    @ApiParameter(name = "bucket", in = ParameterIn.PATH, description = "The target bucket.", required = true),
                    @ApiParameter(name = "path", in = ParameterIn.PATH, description = "The resource path within the bucket.", required = true),
                    @ApiParameter(name = "filePath", in = ParameterIn.PATH, description = "The relative path of the file within the project.", required = true)
            },
            responses = {
                    @ApiResponse(code = 200, description = "File downloaded successfully",
                            body = @ApiSchema(implementation = byte[].class),
                            headers = {
                                    @ApiHeader(name = "ETag", description = "The ETag of the project version"),
                                    @ApiHeader(name = "Content-Type", description = "MIME type of the file"),
                                    @ApiHeader(name = "Content-Length", description = "Size of the file in bytes", schema = Long.class)
                            }),
                    @ApiResponse(code = 403, description = OpenApiDescriptions.FORBIDDEN_OR_CONSENT_ASKED),
                    @ApiResponse(code = 404, description = "File or project not found"),
                    @ApiResponse(code = 500)
            },
            extensions = {
                    @ApiExtension(name = "x-preview", value = "true")
            }
    )
    private Future<?> getFile(ResourceDescriptor resource) {
        proxy.getTaskExecutor().submit(() -> complexResourceService.getFileStream(resource, filePath))
                .compose(stream -> {
                    if (stream == null) {
                        return context.respond(HttpStatus.NOT_FOUND).mapEmpty();
                    }
                    streamFile(stream);
                    return Future.succeededFuture();
                })
                .recover(error -> {
                    log.warn("Failed to download file from resource: {}", resource.getUrl(), error);
                    return context.respond(error, "Failed to download file from resource: " + resource.getUrl()).mapEmpty();
                });
        return Future.succeededFuture();
    }

    @ApiOperation(
            method = "DELETE",
            path = "/v2/skills/{bucket}/{path}/files/{filePath}",
            operationId = "deleteSkillFile",
            tags = {"Skills"},
            parameters = {
                    @ApiParameter(name = "bucket", in = ParameterIn.PATH, description = "The target bucket.", required = true),
                    @ApiParameter(name = "path", in = ParameterIn.PATH, description = "The resource path within the bucket.", required = true),
                    @ApiParameter(name = "filePath", in = ParameterIn.PATH, description = "The relative path of the file within the skill.", required = true),
                    @ApiParameter(name = "If-Match", in = ParameterIn.HEADER,
                            description = "ETag of the skill version. The file is removed from the skill atomically.")
            },
            responses = {
                    @ApiResponse(code = 200, description = "File deleted successfully",
                            headers = {
                                    @ApiHeader(name = "ETag", description = "The new ETag of the skill after file deletion")
                            }),
                    @ApiResponse(code = 400),
                    @ApiResponse(code = 403, description = OpenApiDescriptions.FORBIDDEN_OR_CONSENT_ASKED),
                    @ApiResponse(code = 404, description = "File or skill not found"),
                    @ApiResponse(code = 412, description = "Precondition failed - ETag mismatch"),
                    @ApiResponse(code = 500)
            },
            extensions = {
                    @ApiExtension(name = "x-preview", value = "true")
            }
    )
    @ApiOperation(
            method = "DELETE",
            path = "/v2/projects/{bucket}/{path}/files/{filePath}",
            operationId = "deleteProjectFile",
            tags = {"Projects"},
            parameters = {
                    @ApiParameter(name = "bucket", in = ParameterIn.PATH, description = "The target bucket.", required = true),
                    @ApiParameter(name = "path", in = ParameterIn.PATH, description = "The resource path within the bucket.", required = true),
                    @ApiParameter(name = "filePath", in = ParameterIn.PATH, description = "The relative path of the file within the project.", required = true),
                    @ApiParameter(name = "If-Match", in = ParameterIn.HEADER,
                            description = "ETag of the project version. The file is removed from the project atomically.")
            },
            responses = {
                    @ApiResponse(code = 200, description = "File deleted successfully",
                            headers = {
                                    @ApiHeader(name = "ETag", description = "The new ETag of the project after file deletion")
                            }),
                    @ApiResponse(code = 400),
                    @ApiResponse(code = 403, description = OpenApiDescriptions.FORBIDDEN_OR_CONSENT_ASKED),
                    @ApiResponse(code = 404, description = "File or project not found"),
                    @ApiResponse(code = 412, description = "Precondition failed - ETag mismatch"),
                    @ApiResponse(code = 500)
            },
            extensions = {
                    @ApiExtension(name = "x-preview", value = "true")
            }
    )
    private Future<?> deleteFile(ResourceDescriptor resource, ComplexResourceHandler handler) {
        String author = context.getUserDisplayName();
        EtagHeader etag = ProxyUtil.etag(context.getRequest());
        proxy.getTaskExecutor().submit(() -> complexResourceService.deleteFile(resource, handler, filePath, etag, author))
                .compose(aggregateEtag -> context.putHeader(HttpHeaders.ETAG, aggregateEtag)
                        .exposeHeaders()
                        .respond(HttpStatus.OK)
                        .mapEmpty())
                .recover(error -> {
                    log.warn("Failed to delete file from resource: {}", resource.getUrl(), error);
                    return context.respond(error, "Failed to delete file from resource: " + resource.getUrl()).mapEmpty();
                });
        return Future.succeededFuture();
    }

    private void streamFile(ResourceService.ResourceStream stream) {
        HttpServerResponse response = context.putHeader(HttpHeaders.CONTENT_TYPE, stream.contentType())
                .putHeader(HttpHeaders.CONTENT_LENGTH, Long.toString(stream.contentLength()))
                .putHeader(HttpHeaders.ETAG, stream.etag())
                .exposeHeaders()
                .getResponse();

        InputStreamReader reader = new InputStreamReader(proxy.getVertx(), proxy.getTaskExecutor(), stream.inputStream());
        reader.pipe()
                .endOnFailure(false)
                .to(response)
                .onFailure(error -> {
                    reader.close();
                    response.reset();
                });
    }

    private void downloadArchive(ResourceDescriptor resource, FolderResourceMarker document) {
        Buffer archive = complexResourceService.downloadArchive(resource, document.getCurrentVersion());

        context.putHeader(HttpHeaders.CONTENT_TYPE, "application/zip")
                .putHeader(HttpHeaders.ETAG, document.getEtag())
                .putHeader(HttpHeaders.CONTENT_LENGTH, Integer.toString(archive.length()))
                .exposeHeaders();

        context.respond(HttpStatus.OK.getCode(), archive);
    }
}
