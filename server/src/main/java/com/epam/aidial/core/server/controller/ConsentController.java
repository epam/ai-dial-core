package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.openapi.annotations.ApiOperation;
import com.epam.aidial.core.openapi.annotations.ApiParameter;
import com.epam.aidial.core.openapi.annotations.ApiResponse;
import com.epam.aidial.core.openapi.annotations.ApiSchema;
import com.epam.aidial.core.openapi.annotations.OpenApiDescriptions;
import com.epam.aidial.core.openapi.annotations.ParameterIn;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.consent.AcceptConsentRequest;
import com.epam.aidial.core.server.data.consent.AdminConsentStatus;
import com.epam.aidial.core.server.data.consent.Consent;
import com.epam.aidial.core.server.data.consent.ConsentGrant;
import com.epam.aidial.core.server.data.consent.GrantAdminConsentRequest;
import com.epam.aidial.core.server.data.consent.ResourceConsentList;
import com.epam.aidial.core.server.data.consent.ReviewConsentResponse;
import com.epam.aidial.core.server.log.ResourceDependencyAuditLog;
import com.epam.aidial.core.server.service.PermissionDeniedException;
import com.epam.aidial.core.server.service.ResourceDependencyValidator;
import com.epam.aidial.core.server.service.UserResourceConsentService;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.storage.exception.ResourceNotFoundException;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import io.vertx.core.Future;
import io.vertx.core.buffer.Buffer;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.function.Supplier;

@AllArgsConstructor
@Slf4j
public class ConsentController {

    private static final String ONLY_A_USER = "Only a user can consent to resources";

    private ProxyContext context;
    private Proxy proxy;

    @ApiOperation(
            method = "GET",
            path = "/v1/consent/{deployment_id}",
            operationId = "requestUserConsent",
            tags = {"User Consent"},
            parameters = {
                    @ApiParameter(name = "deployment_id", in = ParameterIn.PATH, required = true,
                            description = OpenApiDescriptions.DEPLOYMENT_ID)
            },
            responses = {
                    @ApiResponse(code = 200, description = "Success", body = @ApiSchema(implementation = ReviewConsentResponse.class)),
                    @ApiResponse(code = 403),
                    @ApiResponse(code = 404),
                    @ApiResponse(code = 500)
            }
    )
    public Future<?> requestConsent(String deploymentId) {
        proxy.getTaskExecutor().submit(() -> proxy.getConsentService().buildConsent(context, deploymentId)).onSuccess(consent -> {
            context.respond(HttpStatus.OK, consent);
        }).onFailure(error -> handleRequestError(deploymentId, error));
        return Future.succeededFuture();
    }

    @ApiOperation(
            method = "POST",
            path = "/v1/consent/{deployment_id}",
            operationId = "acceptUserConsent",
            requestBody = @ApiSchema(implementation = AcceptConsentRequest.class),
            tags = {"User Consent"},
            parameters = {
                    @ApiParameter(name = "deployment_id", in = ParameterIn.PATH, required = true,
                            description = OpenApiDescriptions.DEPLOYMENT_ID)
            },
            responses = {
                    @ApiResponse(code = 200, description = "Success"),
                    @ApiResponse(code = 400),
                    @ApiResponse(code = 403),
                    @ApiResponse(code = 404),
                    @ApiResponse(code = 500)
            }
    )
    public Future<?> acceptConsent(String deploymentId) {
        if (context.getApiKeyData().getPerRequestKey() != null) {
            context.respond(HttpStatus.FORBIDDEN, "User consent is not allowed for per-request keys");
            return Future.succeededFuture();
        }
        context.getRequest()
                .body()
                .compose(buffer -> {
                    AcceptConsentRequest request;
                    try {
                        request = ProxyUtil.convertToObject(buffer, AcceptConsentRequest.class);
                    } catch (Exception e) {
                        log.warn("Invalid request body provided", e);
                        context.respond(HttpStatus.BAD_REQUEST, "Invalid request body provided");
                        return Future.succeededFuture();
                    }

                    boolean decline = request != null && Boolean.TRUE.equals(request.getResourceDecline());
                    if (request == null || (request.getConsent() == null && request.getResourceConsent() == null && !decline)) {
                        context.respond(HttpStatus.BAD_REQUEST, "User consent is missed");
                        return Future.succeededFuture();
                    }
                    if (decline && request.getResourceConsent() != null) {
                        context.respond(HttpStatus.BAD_REQUEST, "A resource consent and a resource decline can't be sent together");
                        return Future.succeededFuture();
                    }
                    if ((request.getResourceConsent() != null || decline) && !isUser()) {
                        context.respond(HttpStatus.FORBIDDEN, ONLY_A_USER);
                        return Future.succeededFuture();
                    }

                    Future<Void> accepted = proxy.getTaskExecutor().submit(() -> {
                        UserResourceConsentService resourceConsents = proxy.getUserResourceConsentService();
                        // both parts are checked before either is written
                        UserResourceConsentService.Decision decision = request.getResourceConsent() == null ? null
                                : resourceConsents.checkDecision(context, deploymentId, request.getResourceConsent());
                        String declinedApplication = decline ? resourceConsents.checkDecline(context, deploymentId) : null;
                        if (request.getConsent() != null) {
                            proxy.getConsentService().acceptConsent(context, deploymentId, request.getConsent());
                        }
                        if (decision != null) {
                            // the No is for the star: a decision on other entries leaves it
                            if (decision.entries().stream().anyMatch(entry -> ResourceDependencyValidator.STAR.equals(entry.getUrl()))) {
                                proxy.getResourceConsentDeclineService().clear(context, decision.applicationName());
                            }
                            resourceConsents.applyDecision(context, decision);
                        }
                        if (declinedApplication != null) {
                            proxy.getResourceConsentDeclineService().decline(context, declinedApplication);
                        }
                        return null;
                    });
                    if (request.getResourceConsent() != null) {
                        accepted.onComplete(result -> ResourceDependencyAuditLog.userConsent(context, deploymentId, "DECIDE",
                                request.getResourceConsent().getEntries(), result.cause()));
                    }
                    if (decline) {
                        accepted.onComplete(result -> ResourceDependencyAuditLog.userConsent(context, deploymentId, "DECLINE", null, result.cause()));
                    }
                    return accepted;
                })
                .onSuccess(ignored -> context.respond(HttpStatus.OK))
                .onFailure(error -> handleRequestError(deploymentId, error));
        return Future.succeededFuture();
    }

    @ApiOperation(
            method = "GET",
            path = "/v1/consent",
            operationId = "listUserResourceConsents",
            tags = {"User Consent"},
            responses = {
                    @ApiResponse(code = 200, description = "Success", body = @ApiSchema(implementation = ResourceConsentList.class)),
                    @ApiResponse(code = 403),
                    @ApiResponse(code = 500)
            }
    )
    public Future<?> listResourceConsents() {
        if (!isUser()) {
            context.respond(HttpStatus.FORBIDDEN, ONLY_A_USER);
            return Future.succeededFuture();
        }
        proxy.getTaskExecutor().submit(() -> proxy.getUserResourceConsentService().listConsents(context))
                .onSuccess(list -> context.respond(HttpStatus.OK, list))
                .onFailure(error -> handleRequestError("", error));
        return Future.succeededFuture();
    }

    @ApiOperation(
            method = "DELETE",
            path = "/v1/consent/{deployment_id}",
            operationId = "revokeUserResourceConsent",
            tags = {"User Consent"},
            parameters = {
                    @ApiParameter(name = "deployment_id", in = ParameterIn.PATH, required = true,
                            description = "The application's name as `GET /v1/consent` lists it, URL-encoded as a path segment; "
                                    + "an id with no record answers 200 and removes nothing"),
                    @ApiParameter(name = "url", in = ParameterIn.QUERY,
                            description = "Only this entry, `*` for the star")
            },
            responses = {
                    @ApiResponse(code = 200, description = "Success"),
                    @ApiResponse(code = 403),
                    @ApiResponse(code = 500)
            }
    )
    public Future<?> revokeResourceConsent(String recordName) {
        if (!isUser()) {
            context.respond(HttpStatus.FORBIDDEN, ONLY_A_USER);
            return Future.succeededFuture();
        }
        String url = context.getRequest().getParam("url");
        proxy.getTaskExecutor().submit(() -> proxy.getUserResourceConsentService().revokeConsent(context, recordName, url))
                .onComplete(result -> ResourceDependencyAuditLog.userConsent(context, recordName, "REVOKE",
                        result.succeeded() ? result.result() : null, result.cause()))
                .onSuccess(ignored -> context.respond(HttpStatus.OK))
                .onFailure(error -> handleRequestError(recordName, error));
        return Future.succeededFuture();
    }

    /** A user's JWT: neither a project API key nor a per-request key. */
    private boolean isUser() {
        return context.getApiKeyData().getPerRequestKey() == null && context.getExtractedClaims() != null && context.getUserId() != null;
    }

    @ApiOperation(
            method = "GET",
            path = "/v1/admin-consent/{deployment_id}",
            operationId = "getApplicationAdminConsentStatus",
            tags = {"Admin Consent"},
            parameters = {
                    @ApiParameter(name = "deployment_id", in = ParameterIn.PATH, required = true,
                            description = OpenApiDescriptions.DEPLOYMENT_ID)
            },
            responses = {
                    @ApiResponse(code = 200, description = "Success", body = @ApiSchema(implementation = AdminConsentStatus.class)),
                    @ApiResponse(code = 403),
                    @ApiResponse(code = 404),
                    @ApiResponse(code = 500)
            }
    )
    public Future<?> getAdminConsentStatus(String deploymentId) {
        asAdmin(() -> proxy.getAdminConsentService().describeAdminConsent(context, deploymentId))
                .onSuccess(status -> context.respond(HttpStatus.OK, status))
                .onFailure(error -> handleAdminConsentError(deploymentId, error));
        return Future.succeededFuture();
    }

    @ApiOperation(
            method = "POST",
            path = "/v1/admin-consent/{deployment_id}",
            operationId = "grantApplicationAdminConsent",
            requestBody = @ApiSchema(implementation = GrantAdminConsentRequest.class),
            tags = {"Admin Consent"},
            parameters = {
                    @ApiParameter(name = "deployment_id", in = ParameterIn.PATH, required = true,
                            description = OpenApiDescriptions.DEPLOYMENT_ID)
            },
            responses = {
                    @ApiResponse(code = 200, description = "Success"),
                    @ApiResponse(code = 400),
                    @ApiResponse(code = 403),
                    @ApiResponse(code = 404),
                    @ApiResponse(code = 409),
                    @ApiResponse(code = 500)
            }
    )
    public Future<?> grantAdminConsent(String deploymentId) {
        context.getRequest().body()
                .onSuccess(body -> adminConsentOperation(deploymentId, AdminConsentAction.GRANT,
                        () -> proxy.getAdminConsentService().grantAdminConsent(context, deploymentId, reviewedResources(body))))
                .onFailure(error -> handleAdminConsentError(deploymentId, error));
        return Future.succeededFuture();
    }

    private static List<Consent.ResourceEntry> reviewedResources(Buffer body) {
        GrantAdminConsentRequest request;
        try {
            request = ProxyUtil.convertToObject(body, GrantAdminConsentRequest.class);
        } catch (IllegalArgumentException e) {
            throw new HttpException(HttpStatus.BAD_REQUEST, "Invalid request body provided");
        }
        if (request == null || request.getResources() == null) {
            throw new HttpException(HttpStatus.BAD_REQUEST, "The reviewed resources are missing");
        }
        return request.getResources();
    }

    @ApiOperation(
            method = "DELETE",
            path = "/v1/admin-consent/{deployment_id}",
            operationId = "withdrawApplicationAdminConsent",
            tags = {"Admin Consent"},
            parameters = {
                    @ApiParameter(name = "deployment_id", in = ParameterIn.PATH, required = true,
                            description = OpenApiDescriptions.DEPLOYMENT_ID)
            },
            responses = {
                    @ApiResponse(code = 200, description = "Success"),
                    @ApiResponse(code = 403),
                    @ApiResponse(code = 404),
                    @ApiResponse(code = 500)
            }
    )
    public Future<?> withdrawAdminConsent(String deploymentId) {
        return adminConsentOperation(deploymentId, AdminConsentAction.WITHDRAW,
                () -> proxy.getAdminConsentService().withdrawAdminConsent(context, deploymentId));
    }

    /** What an administrator did to an application's approval; the audit line carries the name. */
    private enum AdminConsentAction {
        GRANT, WITHDRAW
    }

    /** Audited on success and on failure. */
    private Future<?> adminConsentOperation(String deploymentId, AdminConsentAction action, Supplier<ConsentGrant> operation) {
        asAdmin(operation)
                .onComplete(result -> ResourceDependencyAuditLog.consent(context, deploymentId, action.name(),
                        result.succeeded() ? snapshotOf(result.result()) : null, result.cause()))
                .onSuccess(ignored -> context.respond(HttpStatus.OK))
                .onFailure(error -> handleAdminConsentError(deploymentId, error));
        return Future.succeededFuture();
    }

    private static List<Consent.ResourceEntry> snapshotOf(ConsentGrant grant) {
        return grant == null || grant.getConsent() == null ? null : grant.getConsent().getResources();
    }

    /** Admin only, checked before the deployment is resolved. */
    private <T> Future<T> asAdmin(Supplier<T> operation) {
        return proxy.getTaskExecutor().submit(() -> {
            requireAdmin();
            return operation.get();
        });
    }

    private void requireAdmin() {
        // fail-closed: with no admin rules configured nobody is an administrator here
        if (!proxy.getAccessService().hasExplicitAdminAccess(context)) {
            throw new PermissionDeniedException("Only administrators may manage application admin consent");
        }
    }

    private void handleRequestError(String deploymentId, Throwable error) {
        handleConsentError("user", deploymentId, error);
    }

    private void handleAdminConsentError(String deploymentId, Throwable error) {
        if (error instanceof IllegalArgumentException) {
            log.warn("Invalid admin consent request for deployment {}: {}", deploymentId, error.getMessage());
            context.respond(HttpStatus.BAD_REQUEST, error.getMessage());
        } else {
            handleConsentError("admin", deploymentId, error);
        }
    }

    private void handleConsentError(String kind, String deploymentId, Throwable error) {
        if (error instanceof HttpException httpException) {
            log.warn("Consent rejected for deployment {} status={}", deploymentId, httpException.getStatus());
            context.respond(httpException);
        } else if (error instanceof PermissionDeniedException) {
            log.warn("Forbidden deployment {}", deploymentId);
            context.respond(HttpStatus.FORBIDDEN, error.getMessage());
        } else if (error instanceof ResourceNotFoundException) {
            log.warn("Deployment not found {}", deploymentId, error);
            context.respond(HttpStatus.NOT_FOUND, error.getMessage());
        } else {
            log.error("Failed to process {} consent", kind, error);
            context.respond(HttpStatus.INTERNAL_SERVER_ERROR,
                    "Failed to process %s consent for deployment=%s".formatted(kind, deploymentId));
        }
    }

}
