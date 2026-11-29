package com.epam.aidial.core.server.service;

import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Interceptor;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.config.Router;
import com.epam.aidial.core.config.ToolSet;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.ApiKeyData;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DeploymentServiceGrantTest {

    @Test
    void callIsGrantedByThePlatformUrlOfConfigDeployment() {
        Model target = model("gpt-4");
        Model other = model("other");
        ApiKeyData apiKeyData = new ApiKeyData();
        ProxyContext context = context(apiKeyData, target, other);

        apiKeyData.setGrantedDeployment("models/platform/gpt-4");
        assertFalse(DeploymentService.isGranted(context, target), "a grant without a per-request key");

        apiKeyData.setPerRequestKey("key");
        assertTrue(DeploymentService.isGranted(context, target));
        assertFalse(DeploymentService.isGranted(context, other));
    }

    @Test
    void readEntryAloneIsNotTheRightToCall() {
        Model target = model("gpt-4");
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("key");
        ProxyContext context = context(apiKeyData, target);

        // as a share through the per-request permission API or a resource dependency writes it
        apiKeyData.grant("models/platform/gpt-4", ResourceAccessType.READ_ONLY);
        assertFalse(DeploymentService.isGranted(context, target), "READ from another source is not the grant of Core");
        apiKeyData.setGrantedDeployment("models/platform/");
        assertFalse(DeploymentService.isGranted(context, target), "a folder opens no deployment");
        apiKeyData.setGrantedDeployment("gpt-4");
        assertFalse(DeploymentService.isGranted(context, target), "a config deployment is granted by its platform url");
    }

    @Test
    void resourceDeploymentIsGrantedByItsUrl() {
        Model target = model("applications/bucket/my%20app");
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("key");
        apiKeyData.setGrantedDeployment("applications/bucket/my%20app");

        assertTrue(DeploymentService.isGranted(context(apiKeyData), target));
    }

    @Test
    void urlOfConfigDeploymentIsThePlatformUrlOfItsType() {
        Config config = new Config();
        config.setModels(Map.of("m", new Model()));
        config.setApplications(Map.of("a", new Application()));
        config.setToolsets(Map.of("t", new ToolSet()));
        config.setRouters(Map.of("r", new Router()));
        config.setInterceptors(Map.of("i", new Interceptor()));
        config.setAliases(Map.of("al", new Alias()));

        assertEquals("models/platform/m", DeploymentGrants.urlOf(config, "m"));
        assertEquals("applications/platform/a", DeploymentGrants.urlOf(config, "a"));
        assertEquals("toolsets/platform/t", DeploymentGrants.urlOf(config, "t"));
        assertEquals("routers/platform/r", DeploymentGrants.urlOf(config, "r"));
        assertEquals("interceptors/platform/i", DeploymentGrants.urlOf(config, "i"));
        assertEquals("aliases/platform/al", DeploymentGrants.urlOf(config, "al"));
        assertNull(DeploymentGrants.urlOf(config, null));
    }

    @Test
    void urlOfResourceDeploymentIsItsEncodedUrl() {
        Config config = new Config();

        // a resource deployment is named by its encoded url; the deployments-POST path names it by the decoded one
        assertEquals("applications/bucket/my%20app", DeploymentGrants.urlOf(config, "applications/bucket/my%20app"));
        assertEquals("applications/bucket/my%20app", DeploymentGrants.urlOf(config, "applications/bucket/my app"));
        assertEquals("applications/bucket/50%25%20off", DeploymentGrants.urlOf(config, "applications/bucket/50% off"),
                "a decoded name with a '%' that starts no escape");
    }

    private static Model model(String name) {
        Model model = new Model();
        model.setName(name);
        return model;
    }

    private static ProxyContext context(ApiKeyData apiKeyData, Model... configModels) {
        Config config = new Config();
        Map<String, Model> models = new HashMap<>();
        for (Model model : configModels) {
            models.put(model.getName(), model);
        }
        config.setModels(models);
        ProxyContext context = mock(ProxyContext.class);
        when(context.getApiKeyData()).thenReturn(apiKeyData);
        when(context.getConfig()).thenReturn(config);
        return context;
    }
}
