package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.config.ServiceAccount;
import com.epam.aidial.core.openapi.annotations.ApiExtension;
import com.epam.aidial.core.openapi.annotations.ApiHeader;
import com.epam.aidial.core.openapi.annotations.ApiOperation;
import com.epam.aidial.core.openapi.annotations.ApiOperations;
import com.epam.aidial.core.openapi.annotations.ApiParameter;
import com.epam.aidial.core.openapi.annotations.ApiResponse;
import com.epam.aidial.core.openapi.annotations.ApiSchema;
import com.epam.aidial.core.openapi.annotations.OpenApiDescriptions;
import com.epam.aidial.core.openapi.annotations.ParameterIn;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.config.InvalidEntityException;
import com.epam.aidial.core.server.config.MergedConfigStore;
import com.epam.aidial.core.server.security.ConfigAuthorizationService;
import com.epam.aidial.core.server.security.EntityBucketBinding;
import com.epam.aidial.core.server.security.Operation;
import com.epam.aidial.core.server.service.ServiceAccountService;
import com.epam.aidial.core.server.service.config.ConfigEntityCodec;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.LockService;
import com.epam.aidial.core.storage.util.EtagHeader;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.Future;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpMethod;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.tuple.Pair;

import java.nio.charset.StandardCharsets;

/**
 * Serves {@code /v1/service_accounts/platform}: {@code POST} creates a service account with a generated id,
 * {@code GET} and {@code PUT} on {@code /<sa-id>} read and update it. A record is never deleted (it is closed with
 * {@code disabled: true}) and a {@code PUT} never creates one. Admin only. A write also updates the merged config of
 * this pod; the other pods follow through the replica event.
 */
@Slf4j
public class ServiceAccountController implements Controller {

    private static final String ALLOW_HEADER = "GET, PUT";
    private static final ResourceTypes TYPE = ResourceTypes.SERVICE_ACCOUNT;

    private final ProxyContext context;
    private final ConfigAuthorizationService authorizationService;
    private final AsyncTaskExecutor taskExecutor;
    private final LockService lockService;
    private final MergedConfigStore mergedConfigStore;
    private final ServiceAccountService service;
    private final String bucket;
    private final String path;

    /**
     * @param path the id, or empty for the collection
     */
    public ServiceAccountController(Proxy proxy, ProxyContext context, String bucket, String path) {
        this.context = context;
        this.authorizationService = proxy.getConfigAuthService();
        this.taskExecutor = proxy.getTaskExecutor();
        this.lockService = proxy.getLockService();
        this.mergedConfigStore = (MergedConfigStore) proxy.getConfigStore();
        this.service = new ServiceAccountService(proxy.getResourceService());
        this.bucket = bucket;
        this.path = path == null ? "" : path;
    }

    @Override
    @ApiOperations({
            @ApiOperation(
                    method = "POST",
                    path = "/v1/service_accounts/{bucket}",
                    operationId = "createServiceAccount",
                    requestBody = @ApiSchema(implementation = ServiceAccount.class),
                    tags = {"Service Accounts"},
                    parameters = {
                            @ApiParameter(name = "bucket", in = ParameterIn.PATH, required = true, description = OpenApiDescriptions.BUCKET)
                    },
                    responses = {
                            @ApiResponse(code = 201, description = "The service account, with its generated id", body = @ApiSchema(implementation = ServiceAccount.class),
                                    headers = {@ApiHeader(name = "ETag", description = "Entity tag for the service account", required = true)}),
                            @ApiResponse(code = 400, description = "Malformed JSON, a body that is not a record (an unknown field, a wrong type), or a body that sets id"),
                            @ApiResponse(code = 403),
                            @ApiResponse(code = 500)
                    },
                    extensions = {@ApiExtension(name = "x-preview", value = "true")}),
            @ApiOperation(
                    method = "GET",
                    path = "/v1/service_accounts/{bucket}/{id}",
                    operationId = "getServiceAccount",
                    tags = {"Service Accounts"},
                    parameters = {
                            @ApiParameter(name = "bucket", in = ParameterIn.PATH, required = true, description = OpenApiDescriptions.BUCKET),
                            @ApiParameter(name = "id", in = ParameterIn.PATH, required = true, description = "The service account id, sa-<UUID>"),
                            @ApiParameter(name = "If-None-Match", in = ParameterIn.HEADER, description = "ETag of the cached copy; answers 304 when it is still current")
                    },
                    responses = {
                            @ApiResponse(code = 200, description = "Success", body = @ApiSchema(implementation = ServiceAccount.class),
                                    headers = {@ApiHeader(name = "ETag", description = "Entity tag for the service account", required = true)}),
                            @ApiResponse(code = 304),
                            @ApiResponse(code = 400),
                            @ApiResponse(code = 403),
                            @ApiResponse(code = 404),
                            @ApiResponse(code = 500)
                    },
                    extensions = {@ApiExtension(name = "x-preview", value = "true")}),
            @ApiOperation(
                    method = "PUT",
                    path = "/v1/service_accounts/{bucket}/{id}",
                    operationId = "saveServiceAccount",
                    requestBody = @ApiSchema(implementation = ServiceAccount.class),
                    tags = {"Service Accounts"},
                    parameters = {
                            @ApiParameter(name = "bucket", in = ParameterIn.PATH, required = true, description = OpenApiDescriptions.BUCKET),
                            @ApiParameter(name = "id", in = ParameterIn.PATH, required = true, description = "The service account id, sa-<UUID>"),
                            @ApiParameter(name = "If-Match", in = ParameterIn.HEADER, description = OpenApiDescriptions.IF_MATCH)
                    },
                    responses = {
                            @ApiResponse(code = 200, description = "Success", body = @ApiSchema(implementation = ConfigResourceController.ConfigWriteResponse.class),
                                    headers = {@ApiHeader(name = "ETag", description = "Entity tag for the saved service account", required = true)}),
                            @ApiResponse(code = 400, description = "Malformed id or JSON, a body that is not a record, or a body whose id differs from the path"),
                            @ApiResponse(code = 403),
                            @ApiResponse(code = 404, description = "No service account is stored under the id: a PUT never creates one"),
                            @ApiResponse(code = 412),
                            @ApiResponse(code = 500)
                    },
                    extensions = {@ApiExtension(name = "x-preview", value = "true")}),
            @ApiOperation(
                    method = "DELETE",
                    path = "/v1/service_accounts/{bucket}/{id}",
                    operationId = "deleteServiceAccount",
                    tags = {"Service Accounts"},
                    parameters = {
                            @ApiParameter(name = "bucket", in = ParameterIn.PATH, required = true, description = OpenApiDescriptions.BUCKET),
                            @ApiParameter(name = "id", in = ParameterIn.PATH, required = true, description = "The service account id, sa-<UUID>")
                    },
                    responses = {
                            @ApiResponse(code = 403),
                            @ApiResponse(code = 405, description = "A service account is closed with disabled: true, never deleted")
                    },
                    extensions = {@ApiExtension(name = "x-preview", value = "true")})
    })
    public Future<?> handle() {
        if (!EntityBucketBinding.isAllowed(TYPE.group(), bucket)) {
            // Body-less 404, indistinguishable from "not found", as on ConfigResourceController.
            context.respond(HttpStatus.NOT_FOUND);
            return Future.succeededFuture();
        }

        HttpMethod method = context.getRequest().method();
        Operation operation = method == HttpMethod.GET || method == HttpMethod.HEAD ? Operation.READ : Operation.WRITE;
        if (!authorizationService.isAuthorized(context, TYPE.group(), path, bucket, operation)) {
            context.respond(HttpStatus.FORBIDDEN, "Forbidden");
            return Future.succeededFuture();
        }

        if (method == HttpMethod.POST && path.isEmpty()) {
            return handleCreate();
        }
        if (method == HttpMethod.GET || method == HttpMethod.HEAD) {
            return handleGet();
        }
        if (method == HttpMethod.PUT) {
            return handlePut();
        }
        context.putHeader("Allow", ALLOW_HEADER);
        if (method == HttpMethod.DELETE) {
            context.respond(HttpStatus.METHOD_NOT_ALLOWED, "A service account is closed with disabled: true, not deleted");
        } else {
            context.respond(HttpStatus.METHOD_NOT_ALLOWED, "Not implemented");
        }
        return Future.succeededFuture();
    }

    private Future<?> handleCreate() {
        String author = context.getUserDisplayName();
        context.getRequest().body().compose(body -> {
            ServiceAccount account = parse(body);
            if (account.getId() != null) {
                throw new HttpException(HttpStatus.BAD_REQUEST, "The id of a service account is generated: the body must not set it");
            }
            return taskExecutor.submit(() -> lockService.underBucketLocks(MergedConfigStore.ADMIN_BUCKET_LOCATIONS, () -> {
                account.setId(ServiceAccount.newId());
                ResourceItemMetadata meta = service.create(account, author);
                applyStoredWrite(account);
                warnWithoutRoles(account);
                return Pair.of(meta.getEtag(), account);
            }));
        }).onSuccess(result -> context.putHeader(HttpHeaders.ETAG, result.getKey()).respond(HttpStatus.CREATED, result.getValue()))
                .onFailure(this::handleError);
        return Future.succeededFuture();
    }

    private Future<?> handleGet() {
        EtagHeader etag = ProxyUtil.etag(context.getRequest());
        taskExecutor.submit(() -> {
            // the id is checked before the storage is read; a conditional header is validated by the read itself
            ServiceAccountService.describe(path);
            Pair<ResourceItemMetadata, ServiceAccount> stored = service.get(path, etag);
            return stored == null ? null : Pair.of(stored.getKey().getEtag(), stored.getValue());
        }).onSuccess(result -> {
            if (result == null) {
                context.respond(HttpStatus.NOT_FOUND);
            } else {
                context.putHeader(HttpHeaders.ETAG, result.getKey()).respond(HttpStatus.OK, result.getValue());
            }
        }).onFailure(this::handleError);
        return Future.succeededFuture();
    }

    private Future<?> handlePut() {
        EtagHeader etag = ProxyUtil.etag(context.getRequest());
        String author = context.getUserDisplayName();
        context.getRequest().body().compose(body -> {
            // the id of the path is the more basic error
            ServiceAccountService.describe(path);
            ServiceAccount account = parse(body);
            if (account.getId() != null && !account.getId().equals(path)) {
                throw new HttpException(HttpStatus.BAD_REQUEST, "The id of the body differs from the id of the path");
            }
            return taskExecutor.submit(() -> lockService.underBucketLocks(MergedConfigStore.ADMIN_BUCKET_LOCATIONS, () -> {
                ResourceItemMetadata meta = service.update(path, account, etag, author);
                applyStoredWrite(account);
                warnWithoutRoles(account);
                return meta;
            }));
        }).onSuccess(meta -> context.putHeader(HttpHeaders.ETAG, meta.getEtag())
                .respond(HttpStatus.OK, ProxyUtil.MAPPER.createObjectNode().put("name", path)))
                .onFailure(this::handleError);
        return Future.succeededFuture();
    }

    /**
     * Applies a record already stored to the merged config of this pod. When the merged config rejects it, the stored
     * record wins and this pod catches up with a full rebuild.
     */
    private void applyStoredWrite(ServiceAccount account) {
        try {
            mergedConfigStore.applyEntityWrite(TYPE, account.getId(), account);
        } catch (InvalidEntityException e) {
            log.warn("Stored service account '{}', but the merged config of this pod rejected it, requesting a full rebuild: {}",
                    account.getId(), e.getMessage());
            mergedConfigStore.requestRebuild();
        }
    }

    private static void warnWithoutRoles(ServiceAccount account) {
        if (account.getRoles() == null || account.getRoles().isEmpty()) {
            log.warn("Service account {} has no roles: it admits no deployment", account.getId());
        }
    }

    private static ServiceAccount parse(Buffer body) {
        String text = body == null ? "" : body.toString(StandardCharsets.UTF_8);
        if (text.isBlank()) {
            throw new HttpException(HttpStatus.BAD_REQUEST, "Request body must not be empty");
        }
        JsonNode node;
        try {
            node = ConfigEntityCodec.readBlobBody(text);
        } catch (JsonProcessingException e) {
            String location = e.getLocation() == null
                    ? "unknown location"
                    : "line " + e.getLocation().getLineNr() + ", column " + e.getLocation().getColumnNr();
            throw new HttpException(HttpStatus.BAD_REQUEST, "Invalid JSON at " + location);
        }
        if (!node.isObject()) {
            throw new HttpException(HttpStatus.BAD_REQUEST, "Request body must be a JSON object");
        }
        return ConfigEntityCodec.treeToStrictEntity(node, ServiceAccount.class);
    }

    private void handleError(Throwable error) {
        if (error instanceof HttpException exception) {
            context.respond(exception);
        } else if (error instanceof IllegalArgumentException exception) {
            context.respond(HttpStatus.BAD_REQUEST, exception.getMessage());
        } else {
            log.warn("Can't process service account: {}", path, error);
            context.respond(HttpStatus.INTERNAL_SERVER_ERROR, error.getMessage());
        }
    }
}
