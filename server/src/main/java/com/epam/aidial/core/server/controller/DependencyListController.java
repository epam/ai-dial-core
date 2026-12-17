package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.openapi.annotations.ApiExtension;
import com.epam.aidial.core.openapi.annotations.ApiOperation;
import com.epam.aidial.core.openapi.annotations.ApiResponse;
import com.epam.aidial.core.openapi.annotations.ApiSchema;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.config.MergedConfigStore;
import com.epam.aidial.core.server.security.AccessService;
import com.epam.aidial.core.server.security.ConfigAuthorizationService;
import com.epam.aidial.core.server.security.EncryptionService;
import com.epam.aidial.core.server.service.dependency.AdminAccessPolicy;
import com.epam.aidial.core.server.service.dependency.DependencyAccessPolicy;
import com.epam.aidial.core.server.service.dependency.DependencyGraphResponse;
import com.epam.aidial.core.server.service.dependency.DependencyListSettings;
import com.epam.aidial.core.server.service.dependency.DependencyRequestBody;
import com.epam.aidial.core.server.service.dependency.DependencyRequestParser;
import com.epam.aidial.core.server.service.dependency.DependencyRequestParser.DependencyRequest;
import com.epam.aidial.core.server.service.dependency.DependencyWalker;
import com.epam.aidial.core.server.service.dependency.UserAccessPolicy;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpServerRequest;
import lombok.extern.slf4j.Slf4j;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * {@code POST /v1/ops/resource/list-dependencies}: the graph of the resources that the roots named in the body reach (an Application, a Model, an
 * Interceptor or a ToolSet), with the places where one resource names another.
 *
 * <p>Every authenticated caller is served and the policy decides what the answer holds. A caller that holds a per-request key (an
 * application, not a person) is refused before the body is read. A body larger than {@link DependencyRequestParser#MAX_BODY_BYTES} is refused
 * with {@code 413} before it is parsed, and before it is read when its length is declared; a body without a declared length is counted as it arrives, so it is never kept
 * in memory past the limit. Every status is decided before the body of the answer.
 */
@Slf4j
public class DependencyListController implements Controller {

    private static final String BODY_TOO_LARGE = "The body must not exceed " + DependencyRequestParser.MAX_BODY_BYTES + " bytes";

    private final ProxyContext context;
    private final ConfigAuthorizationService authorizationService;
    private final AsyncTaskExecutor taskExecutor;
    private final EncryptionService encryptionService;
    private final AccessService accessService;
    private final Supplier<DependencyWalker> walkerSource;

    public DependencyListController(Proxy proxy, ProxyContext context) {
        this(context, proxy.getConfigAuthService(), proxy.getTaskExecutor(), proxy.getEncryptionService(), proxy.getAccessService(),
                () -> newWalker(proxy));
    }

    DependencyListController(ProxyContext context, ConfigAuthorizationService authorizationService, AsyncTaskExecutor taskExecutor,
                             EncryptionService encryptionService, AccessService accessService, Supplier<DependencyWalker> walkerSource) {
        this.context = context;
        this.authorizationService = authorizationService;
        this.taskExecutor = taskExecutor;
        this.encryptionService = encryptionService;
        this.accessService = accessService;
        this.walkerSource = walkerSource;
    }

    private static DependencyWalker newWalker(Proxy proxy) {
        MergedConfigStore store = (MergedConfigStore) proxy.getConfigStore();
        return new DependencyWalker(store::getState, proxy.getResourceService(), proxy.getApplicationSchemaService(),
                proxy.getCatalogSchemaService(), proxy.getEncryptionService(), proxy.getComplexResourceService(),
                proxy.getDependencyListSettings());
    }

    @Override
    @ApiOperation(
            method = "POST",
            path = "/v1/ops/resource/list-dependencies",
            operationId = "listDependencies",
            tags = {"Dependencies"},
            requestBody = @ApiSchema(implementation = DependencyRequestBody.class),
            responses = {
                    @ApiResponse(code = 200, description = "The graph of the resources that the selected resources reach: roots, nodes and edges with "
                            + "the JSON Pointers of the references",
                            body = @ApiSchema(implementation = DependencyGraphResponse.class), contentTypes = {"application/json"}),
                    @ApiResponse(code = 400, description = "The body is missing, holds a field other than resources, holds more than "
                            + DependencyRequestParser.MAX_ROOTS + " items, or is not a valid selection of Applications, Models, Interceptors or ToolSets; "
                            + "for an administrator, also a selected resource outside public/ and platform/, or in a location that does not hold its type; "
                            + "the request reaches more resources than dependencyList.maxResources allows ("
                            + DependencyListSettings.DEFAULT_MAX_RESOURCES + " by default) or holds more references than "
                            + "dependencyList.maxReferences allows (" + DependencyListSettings.DEFAULT_MAX_REFERENCES + " by default)"),
                    @ApiResponse(code = 403, description = "The caller authenticates with a per-request key, or is not an administrator and may not use a selected root"),
                    @ApiResponse(code = 404, description = "A selected resource does not exist"),
                    @ApiResponse(code = 413, description = "The body is larger than " + DependencyRequestParser.MAX_BODY_BYTES + " bytes"),
                    @ApiResponse(code = 500)
            },
            extensions = {
                    @ApiExtension(name = "x-preview", value = "true")
            }
    )
    public Future<?> handle() {
        if (context.getApiKeyData().getPerRequestKey() != null) {
            context.respond(HttpStatus.FORBIDDEN, "Forbidden");
            return Future.succeededFuture();
        }
        if (isDeclaredOverTheLimit()) {
            context.respond(HttpStatus.REQUEST_ENTITY_TOO_LARGE, BODY_TOO_LARGE);
            return Future.succeededFuture();
        }
        readBody()
                .recover(error -> Future.failedFuture(error instanceof HttpException
                        ? error : new HttpException(HttpStatus.BAD_REQUEST, "Failed to read the request body")))
                .compose(this::list)
                .onSuccess(response -> context.respond(HttpStatus.OK, response))
                .onFailure(error -> {
                    if (!(error instanceof HttpException)) {
                        // the class only: the message of a parser or of a binder can quote a value of a body
                        log.error("Dependency list failed: {}", error.getClass().getName());
                    }
                    context.respond(error, "Failed to build the dependency list");
                });
        return Future.succeededFuture();
    }

    /** A length that does not fit in an {@code int} is over the limit too, which {@link ProxyUtil#contentLength} would read as none. */
    private boolean isDeclaredOverTheLimit() {
        String declared = context.getRequest().headers().get(HttpHeaders.CONTENT_LENGTH);
        try {
            return declared != null && Long.parseLong(declared.trim()) > DependencyRequestParser.MAX_BODY_BYTES;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /**
     * Reads the body like {@code request.body()}, but counts the bytes as they come, so that a body without a declared length cannot grow in memory
     * past the limit. The rest of a refused body is dropped, and the connection is closed after the answer.
     */
    private Future<Buffer> readBody() {
        HttpServerRequest request = context.getRequest();
        Promise<Buffer> promise = Promise.promise();
        Buffer body = Buffer.buffer();
        request.handler(chunk -> {
            if (promise.future().isComplete()) {
                return;
            }
            if (body.length() + chunk.length() > DependencyRequestParser.MAX_BODY_BYTES) {
                request.response().putHeader(HttpHeaders.CONNECTION, HttpHeaders.CLOSE);
                promise.fail(new HttpException(HttpStatus.REQUEST_ENTITY_TOO_LARGE, BODY_TOO_LARGE));
                return;
            }
            body.appendBuffer(chunk);
        });
        request.endHandler(ignored -> promise.tryComplete(body));
        request.exceptionHandler(promise::tryFail);
        return promise.future();
    }

    private Future<DependencyGraphResponse> list(Buffer body) {
        DependencyRequest request = DependencyRequestParser.parse(body.toString(StandardCharsets.UTF_8), encryptionService);
        boolean isAdmin = authorizationService.isAdmin(context);
        DependencyWalker walker = walkerSource.get();
        return taskExecutor.submit(() -> buildList(walker, request, isAdmin));
    }

    /** Blocks: runs on a task thread. A root that does not exist ends the walk with 404. */
    private DependencyGraphResponse buildList(DependencyWalker walker, DependencyRequest request, boolean isAdmin) {
        DependencyAccessPolicy policy = isAdmin ? new AdminAccessPolicy() : newUserPolicy();
        List<ResourceDescriptor> roots = request.roots();
        Set<ResourceDescriptor> allowed = policy.selectAllowedRoots(new LinkedHashSet<>(roots));
        for (int i = 0; i < roots.size(); i++) {
            if (!allowed.contains(roots.get(i))) {
                // an admin is told what is wrong with the root; any other caller is told nothing that depends on whether it exists
                throw isAdmin ? new HttpException(HttpStatus.BAD_REQUEST, describeRefusedRoot(i, roots.get(i)))
                        : new HttpException(HttpStatus.FORBIDDEN, "Forbidden");
            }
        }
        return walker.walk(roots, policy);
    }

    /** A root in public/ or platform/ that the policy refuses is of a type that is not kept there, such as a Model in public/. */
    private static String describeRefusedRoot(int index, ResourceDescriptor root) {
        String location = root.getBucketLocation();
        boolean isEligibleLocation = ResourceDescriptor.PUBLIC_LOCATION.equals(location) || ResourceDescriptor.PLATFORM_LOCATION.equals(location);
        return "resources[" + index + (isEligibleLocation ? "] is in a location that does not hold its type" : "] must be in public/ or platform/");
    }

    private UserAccessPolicy newUserPolicy() {
        return new UserAccessPolicy(targets -> accessService.lookupInitiatorPermissions(targets, context), context.getUserRoles());
    }
}
