package com.epam.aidial.core.server.service;

import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ResourceConsentRequiredExceptionTest {

    @Test
    void getMessage_isTheOpenAiBodyNamingTheApplications() throws Exception {
        ResourceConsentRequiredException refusal = new ResourceConsentRequiredException(List.of("aliases/public/x", "applications/public/b"));

        assertEquals(HttpStatus.FORBIDDEN, refusal.getStatus());
        assertEquals("application/json", refusal.getHeaders().get("Content-Type"));
        assertEquals("The user's resource consent is required: aliases/public/x, applications/public/b", refusal.getReason());
        JsonNode body = ProxyUtil.MAPPER.readTree(refusal.getMessage());
        assertEquals(1, body.size());
        JsonNode error = body.get("error");
        assertEquals(refusal.getReason(), error.get("message").asText());
        assertEquals("permission_error", error.get("type").asText());
        assertEquals("resource_consent_required", error.get("code").asText());
        assertEquals(ProxyUtil.MAPPER.readTree("[\"aliases/public/x\", \"applications/public/b\"]"), error.get("applications"));
        assertEquals(4, error.size());
    }
}
