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
 * A refusal that the user's consent to the star of these applications would fix: a key's single-resource refusal during the
 * call. It is built and answered without being thrown. Its message is the answer's body in the OpenAI shape.
 */
@Slf4j
@Getter
public class ResourceConsentRequiredException extends HttpException {

    public static final String CODE = "resource_consent_required";
    private static final String ERROR_TYPE = "permission_error";

    /** The id each application was reached by, the one {@code POST /v1/consent/{id}} takes. */
    private final List<String> applications;

    public ResourceConsentRequiredException(List<String> applications) {
        super(HttpStatus.FORBIDDEN, buildBody(applications), Map.of(HttpHeaders.CONTENT_TYPE.toString(), "application/json"));
        this.applications = List.copyOf(applications);
    }

    /** The log line of the refusal: an expected answer, logged without a stack. */
    public void logRefusal(String deploymentId) {
        log.info("Resource consent required for deployment {}: {}", deploymentId, applications);
    }

    private static String buildBody(List<String> applications) {
        ObjectNode body = ProxyUtil.MAPPER.createObjectNode();
        ObjectNode error = body.putObject("error");
        error.put("message", "The user's resource consent is required: " + String.join(", ", applications)).put("type", ERROR_TYPE).put("code", CODE);
        applications.forEach(error.putArray("applications")::add);
        return body.toString();
    }
}
