package com.epam.aidial.core.server.service;

import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.http.HttpHeaders;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.Map;

/**
 * A refusal that the user's consent to the star of these applications would fix: the user's own call, before any of them
 * starts, or a key's single-resource refusal during the call. It is thrown in the first case; in the second the refusal is
 * built and answered without being thrown. Its message is the answer's body in the OpenAI shape; routes with another
 * error shape build theirs from {@link #getReason()} and {@link #getApplications()}.
 */
@Slf4j
@Getter
public class ResourceConsentRequiredException extends HttpException {

    public static final String CODE = "resource_consent_required";
    public static final String ERROR_TYPE = "permission_error";

    /** The id each application was reached by, the one {@code POST /v1/consent/{id}} takes. */
    private final List<String> applications;
    private final String reason;

    public ResourceConsentRequiredException(List<String> applications) {
        this(applications, buildReason(applications));
    }

    private ResourceConsentRequiredException(List<String> applications, String reason) {
        super(HttpStatus.FORBIDDEN, buildBody(applications, reason), Map.of(HttpHeaders.CONTENT_TYPE.toString(), "application/json"));
        this.applications = List.copyOf(applications);
        this.reason = reason;
    }

    /** The log line of the refusal: an expected answer, logged without a stack. */
    public void logRefusal(String deploymentId) {
        log.info("Resource consent required for deployment {}: {}", deploymentId, applications);
    }

    private static String buildReason(List<String> applications) {
        return "The user's resource consent is required: " + String.join(", ", applications);
    }

    private static String buildBody(List<String> applications, String reason) {
        ObjectNode body = ProxyUtil.MAPPER.createObjectNode();
        ObjectNode error = body.putObject("error");
        error.put("message", reason).put("type", ERROR_TYPE).put("code", CODE);
        applications.forEach(error.putArray("applications")::add);
        return body.toString();
    }
}
