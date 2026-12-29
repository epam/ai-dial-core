package com.epam.aidial.core.server.service;

import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.AliasPresentation;
import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.config.ResourceDependency;
import com.epam.aidial.core.config.Route;
import com.epam.aidial.core.config.Router;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.RouterDecision;
import com.epam.aidial.core.server.util.ProxyUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DeploymentServiceGrantTest {

    @Test
    void callIsGrantedByReadOnThePlatformUrlOfConfigDeployment() {
        Model target = model("gpt-4");
        Model other = model("other");
        ApiKeyData apiKeyData = new ApiKeyData();
        ProxyContext context = context(apiKeyData, target, other);

        apiKeyData.grant("models/platform/gpt-4", ResourceAccessType.READ_ONLY);
        assertFalse(DeploymentService.isGranted(context, target), "a grant without a per-request key");

        apiKeyData.setPerRequestKey("key");
        assertTrue(DeploymentService.isGranted(context, target));
        assertFalse(DeploymentService.isGranted(context, other));
    }

    @Test
    void grantMatchesTheExactUrlWithRead() {
        Model target = model("gpt-4");
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("key");
        ProxyContext context = context(apiKeyData, target);

        apiKeyData.grant("models/platform/", ResourceAccessType.READ_ONLY);
        assertFalse(DeploymentService.isGranted(context, target), "a folder grant opens no deployment");
        apiKeyData.grant("models/platform/gpt-4", Set.of(ResourceAccessType.WRITE));
        assertFalse(DeploymentService.isGranted(context, target), "only READ is the right to call");
        apiKeyData.grant("gpt-4", ResourceAccessType.READ_ONLY);
        assertFalse(DeploymentService.isGranted(context, target), "a config deployment is granted by its platform url");
    }

    @Test
    void resourceDeploymentIsGrantedByItsUrl() {
        Model target = model("applications/bucket/app");
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("key");
        apiKeyData.grant("applications/bucket/app", ResourceAccessType.READ_ONLY);

        assertTrue(DeploymentService.isGranted(context(apiKeyData), target));
        assertEquals("applications/bucket/app", DeploymentGrants.urlOf(new Config(), "applications/bucket/app"));
    }

    @Test
    void passGrantedByLinkOnRootRequest() {
        Model target = model("hidden-model");
        Model other = model("private-model");
        // a root request has no per-request key
        ProxyContext context = context(new ApiKeyData(), target, other);
        when(context.getLinkGrant()).thenReturn("models/platform/hidden-model");

        assertTrue(DeploymentService.isGranted(context, target));
        assertFalse(DeploymentService.isGranted(context, other), "a candidate the router has no link to");
        assertFalse(DeploymentService.isGrantedByKey(context, target), "the key's entry alone");
    }

    @Test
    void linkGrantNamesOneLinkedDeployment() {
        Config config = context(new ApiKeyData(), model("hidden-model"), model("broken")).getConfig();
        List<ResourceDependency> links = List.of(link("models/platform/hidden-model"),
                link("models/platform/broken").setAccess(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE)));

        assertEquals("models/platform/hidden-model", DeploymentGrants.linkGrant(config, links, "hidden-model"));
        assertNull(DeploymentGrants.linkGrant(config, links, "private-model"));
        assertNull(DeploymentGrants.linkGrant(config, links, "broken"), "a link that breaks the rules grants nothing");
        assertNull(DeploymentGrants.linkGrant(config, null, "hidden-model"));
        assertNull(DeploymentGrants.linkGrant(config, links, "bad%zz"), "a name with a broken percent sequence");

        // a link may encode a name otherwise than Core does: lowercase hex, or a character Core leaves as it is
        Config named = context(new ApiKeyData(), model("café"), model("v1:0")).getConfig();
        assertEquals("models/platform/caf%C3%A9", DeploymentGrants.linkGrant(named, List.of(link("models/platform/caf%c3%a9")), "café"));
        assertEquals("models/platform/v1:0", DeploymentGrants.linkGrant(named, List.of(link("models/platform/v1%3A0")), "v1:0"));
    }

    @Test
    void linkToToolsetAliasGrantsNothing() {
        Alias tools = new Alias();
        tools.setName("aliases/public/tools-v1");
        tools.setPresentAs(AliasPresentation.TOOLSET);
        ProxyContext context = context(new ApiKeyData());
        when(context.getLinkGrant()).thenReturn("aliases/public/tools-v1");

        assertFalse(DeploymentService.isGranted(context, tools));
        tools.setPresentAs(AliasPresentation.MODEL);
        assertTrue(DeploymentService.isGranted(context, tools));
    }

    // ---- the links of the key's holder (delegated-links D6) and the key of an alias's pass (D12) ----

    @Test
    void holderLinkGrantsTheDeploymentTheRequestNames() {
        Config config = holderConfig();
        assertEquals("models/platform/hidden-model", DeploymentService.holderLinkGrant(keyOf(config, "linked-app"), "hidden-model"));
        assertEquals("routers/platform/r-linked", DeploymentService.holderLinkGrant(keyOf(config, "linked-app"), "r-linked"));
        assertEquals("models/platform/hidden-model", DeploymentService.holderLinkGrant(keyOf(config, "r-proxy"), "hidden-model"));

        assertNull(DeploymentService.holderLinkGrant(keyOf(config, "linked-app"), "private-model"), "a deployment without a link");
        assertNull(DeploymentService.holderLinkGrant(keyOf(config, "r-decide"), "hidden-model"), "a router in decision mode");
        assertNull(DeploymentService.holderLinkGrant(keyOf(config, "gone"), "hidden-model"), "a holder that is gone");
        assertNull(DeploymentService.holderLinkGrant(keyOf(config, "shared-name"), "hidden-model"), "a holder whose name a route has");
        assertNull(DeploymentService.holderLinkGrant(keyOf(config, "broken-app"), "hidden-model"), "an entry that breaks the link rules");
        assertNull(DeploymentService.holderLinkGrant(keyOf(config, null), "hidden-model"), "a key without a holder");
        ProxyContext root = keyOf(config, "linked-app");
        root.getApiKeyData().setPerRequestKey(null);
        assertNull(DeploymentService.holderLinkGrant(root, "hidden-model"), "a root request");
    }

    @Test
    void holderLinkIsNotReadWhileThePassHasDecision() {
        ProxyContext context = keyOf(holderConfig(), "linked-app");
        when(context.getDecision()).thenReturn(mock(RouterDecision.class));
        DeploymentService.grantByHolderLink(context, "hidden-model");
        verify(context, never()).setLinkGrant(any());

        when(context.getDecision()).thenReturn(null);
        DeploymentService.grantByHolderLink(context, "hidden-model");
        verify(context).setLinkGrant("models/platform/hidden-model");
    }

    @Test
    void aliasPassGrantReachesTheAliasTheKeyNamesAsItsHolder() {
        Config config = holderConfig();
        assertEquals("aliases/platform/hidden-alias", DeploymentService.aliasPassGrant(keyOf(config, "hidden-alias"), "hidden-alias"));
        assertEquals("aliases/public/job-v1", DeploymentService.aliasPassGrant(keyOf(config, "aliases/public/job-v1"), "aliases/public/job-v1"));

        assertNull(DeploymentService.aliasPassGrant(keyOf(config, "hidden-model"), "hidden-model"), "a model");
        assertNull(DeploymentService.aliasPassGrant(keyOf(config, "linked-app"), "linked-app"), "an application");
        assertNull(DeploymentService.aliasPassGrant(keyOf(config, "shared-alias"), "shared-alias"), "a name a config route has");
        assertNull(DeploymentService.aliasPassGrant(keyOf(config, "hidden-alias"), "other-alias"), "a mapping of another deployment");
        ProxyContext root = keyOf(config, "hidden-alias");
        root.getApiKeyData().setPerRequestKey(null);
        assertNull(DeploymentService.aliasPassGrant(root, "hidden-alias"), "a key Core did not issue");
    }

    /** A request with a per-request key issued to {@code holder}. */
    private static ProxyContext keyOf(Config config, String holder) {
        ApiKeyData key = new ApiKeyData();
        key.setPerRequestKey("prk");
        key.setSourceDeployment(holder);
        ProxyContext context = mock(ProxyContext.class);
        when(context.getApiKeyData()).thenReturn(key);
        when(context.getConfig()).thenReturn(config);
        return context;
    }

    private static Config holderConfig() {
        Config config = new Config();
        config.setModels(Map.of("hidden-model", model("hidden-model"), "private-model", model("private-model")));
        Application linked = new Application();
        linked.setResourceDependencies(List.of(link("models/platform/hidden-model"), link("routers/platform/r-linked")));
        Application broken = new Application();
        broken.setResourceDependencies(List.of(link("models/platform/hidden-model").setAccess(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE))));
        Application shared = new Application();
        shared.setResourceDependencies(List.of(link("models/platform/hidden-model")));
        config.setApplications(Map.of("linked-app", linked, "broken-app", broken, "shared-name", shared));
        Router proxy = new Router();
        proxy.setResourceDependencies(List.of(link("models/platform/hidden-model")));
        Router decide = new Router();
        decide.setMode(Router.Mode.DECISION);
        decide.setResourceDependencies(List.of(link("models/platform/hidden-model")));
        config.setRouters(Map.of("r-proxy", proxy, "r-decide", decide, "r-linked", new Router()));
        config.setAliases(Map.of("hidden-alias", new Alias(), "other-alias", new Alias(), "shared-alias", new Alias()));
        config.getRoutes().put("shared-name", new Route());
        config.getRoutes().put("shared-alias", new Route());
        return config;
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "false", "true", "null", "\"legacy\"", "1", "{\"legacy\":true}", "[true,\"legacy\"]"})
    void testLegacyLinkReadByHolderAuthority(String value) {
        Config config = holderConfig();
        String section = "\"resource_dependencies\":[" + legacyLinkJson(value) + "]";
        Application holder = ProxyUtil.convertToObject("{" + section + "}", Application.class);
        Router proxy = ProxyUtil.convertToObject("{" + section + "}", Router.class);
        Router decision = ProxyUtil.convertToObject("{\"mode\":\"decision\"," + section + "}", Router.class);
        config.setApplications(Map.of("linked-app", holder, "shared-name", holder));
        config.setRouters(Map.of("r-proxy", proxy, "r-decide", decision));

        for (String name : List.of("linked-app", "r-proxy")) {
            ProxyContext context = keyOf(config, name);
            assertEquals("models/platform/hidden-model", DeploymentService.holderLinkGrant(context, "hidden-model"));
            assertNull(DeploymentService.holderLinkGrant(context, "private-model"));
            assertNull(DeploymentService.holderLinkGrant(context, "files/public/a.txt"));
            assertTrue(context.getApiKeyData().getPerRequestSharedResources().isEmpty(), "a link is not a user-resource grant");
        }
        assertNull(DeploymentService.holderLinkGrant(keyOf(config, "r-decide"), "hidden-model"));
        assertNull(DeploymentService.holderLinkGrant(keyOf(config, "shared-name"), "hidden-model"));
        assertNull(DeploymentService.holderLinkGrant(keyOf(config, "applications/public/untrusted"), "hidden-model"));
        assertFalse(ProxyUtil.convertToString(holder).contains("\"required\""));
        assertFalse(ProxyUtil.convertToString(proxy).contains("\"required\""));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "false", "true", "null", "\"legacy\"", "1", "{\"legacy\":true}", "[true,\"legacy\"]"})
    void testLegacyDuplicateLinkIdRuntimeParity(String value) {
        Config config = holderConfig();
        Application holder = ProxyUtil.convertToObject("{\"resource_dependencies\":[" + legacyLinkJson(value) + ","
                + legacyLinkJson(value) + "]}", Application.class);
        config.setApplications(Map.of("linked-app", holder));
        ProxyContext context = keyOf(config, "linked-app");

        assertEquals("models/platform/hidden-model", DeploymentService.holderLinkGrant(context, "hidden-model"));
        assertNull(DeploymentService.holderLinkGrant(context, "private-model"));
        assertNull(DeploymentService.holderLinkGrant(context, "files/public/a.txt"));
        assertTrue(ResourceDependencyValidator.findShapeError(holder, true).contains("duplicate linkId"));
        assertTrue(ResourceDependencyValidator.findRouterError(holder.getResourceDependencies()).contains("duplicate linkId"));
    }

    private static String legacyLinkJson(String value) {
        String legacy = value.isEmpty() ? "" : ",\"required\":" + value;
        return "{\"kind\":\"dial.resourceLink\",\"link_id\":\"l1\",\"target\":{\"url\":\"models/platform/hidden-model\"},"
                + "\"access\":[\"read\"],\"delegate\":true" + legacy + "}";
    }

    private static ResourceDependency link(String url) {
        return new ResourceDependency().setKind(ResourceDependency.KIND).setLinkId(url).setDelegate(true)
                .setTarget(new ResourceDependency.Target().setUrl(url)).setAccess(ResourceAccessType.READ_ONLY);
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
