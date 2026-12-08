package com.epam.aidial.core.server.data;

import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.Interceptor;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.config.ResourceDependency;
import com.epam.aidial.core.config.Route;
import com.epam.aidial.core.config.Router;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.alias.AliasPass;
import com.epam.aidial.core.server.data.permission.PerRequestSharedData;
import com.epam.aidial.core.server.security.ExtractedClaims;
import com.epam.aidial.core.server.util.ProxyUtil;
import io.vertx.core.MultiMap;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

class ApiKeyDataTest {

    private static final String RESOURCE_TARGET = "applications/bucket/my%20app";
    private static final String MODEL_URL = "models/platform/gpt-4";

    @Test
    void collectHeadersCaseInsensitive() {
        ApiKeyData apiKeyData = new ApiKeyData();
        MultiMap header = MultiMap.caseInsensitiveMultiMap()
                .add(Proxy.HEADER_CONVERSATION_ID.toLowerCase(), Proxy.HEADER_CONVERSATION_ID)
                .add(Proxy.HEADER_JOB_TITLE.toUpperCase(), Proxy.HEADER_JOB_TITLE);
        ProxyContext context = mock(ProxyContext.class, Mockito.RETURNS_DEEP_STUBS);
        when(context.getApiKeyData().getHttpHeaders()).thenReturn(Map.of());
        when(context.getRequest().headers()).thenReturn(header);

        ApiKeyData.initFromContext(apiKeyData, context);

        Map<String, String> httpHeaders = apiKeyData.getHttpHeaders();
        assertEquals(2, httpHeaders.size());
    }

    @Test
    void initFromContextKeepsTheCallerKeyForItsReceivers() {
        // the key store copies the caller's permissions for these receivers once more from the Redis master
        ApiKeyData caller = new ApiKeyData();
        caller.setPerRequestKey("caller-key");
        caller.setExecutionPath(List.of("caller-app"));
        ProxyContext context = context(caller);
        when(context.getDeployment().getName()).thenReturn("app");
        when(context.getInitialDeployment()).thenReturn("initial-app");
        ApiKeyData apiKeyData = new ApiKeyData();

        ApiKeyData.initFromContext(apiKeyData, context);

        assertEquals("caller-key", apiKeyData.getCallerKey());
        assertEquals(List.of("app", "initial-app"), apiKeyData.getCallerReceivers());
    }

    @Test
    void initFromContextKeepsNoCallerKeyWithoutPermissionsToCopy() {
        ApiKeyData projectKey = new ApiKeyData();
        ProxyContext projectContext = context(projectKey);
        when(projectContext.getDeployment().getName()).thenReturn("app");
        ApiKeyData fromProjectKey = new ApiKeyData();
        ApiKeyData caller = new ApiKeyData();
        caller.setPerRequestKey("caller-key");
        caller.setExecutionPath(List.of("caller-app"));
        ProxyContext contextWithoutReceiver = context(caller);
        when(contextWithoutReceiver.getDeployment()).thenReturn(null);
        when(contextWithoutReceiver.getRoute()).thenReturn(null);
        ApiKeyData withoutReceiver = new ApiKeyData();
        // a pass served in process has the caller's key from memory
        ProxyContext childPass = context(caller);
        when(childPass.getDeployment().getName()).thenReturn("app");
        when(childPass.isChildPass()).thenReturn(true);
        ApiKeyData inChildPass = new ApiKeyData();

        ApiKeyData.initFromContext(fromProjectKey, projectContext);
        ApiKeyData.initFromContext(withoutReceiver, contextWithoutReceiver);
        ApiKeyData.initFromContext(inChildPass, childPass);

        assertNull(fromProjectKey.getCallerKey());
        assertEquals(List.of(), fromProjectKey.getCallerReceivers());
        assertNull(withoutReceiver.getCallerKey());
        assertNull(inChildPass.getCallerKey());
        assertEquals(List.of(), withoutReceiver.getCallerReceivers());
    }

    @Test
    void aliasPassGrantsReadOnTheResourceTarget() {
        ApiKeyData outgoing = new ApiKeyData();
        ApiKeyData.initFromContext(outgoing, context(perRequestKey(), aliasPass("res-alias", RESOURCE_TARGET), null));

        assertEquals(Map.of(RESOURCE_TARGET, ResourceAccessType.READ_ONLY), permissions(outgoing));
        assertTrue(outgoing.getAttachedDeployments().isEmpty(), "the grant is in perRequestSharedResources only");
        assertEquals("res-alias", outgoing.getAliasName());
    }

    @Test
    void aliasPassGrantsReadOnThePlatformUrlOfConfigTarget() {
        ApiKeyData outgoing = new ApiKeyData();
        ApiKeyData.initFromContext(outgoing, context(perRequestKey(), aliasPass("model-alias", MODEL_URL), null));

        assertEquals(Map.of(MODEL_URL, ResourceAccessType.READ_ONLY), permissions(outgoing));
    }

    @Test
    void grantIsKeptWhenPlainShareOfTheSameUrlIsSharedOn() {
        ApiKeyData incoming = perRequestKey();
        // the caller shared the target url to the alias through the per-request permission API
        Map<String, PerRequestSharedData> shared = new HashMap<>();
        shared.put(RESOURCE_TARGET, new PerRequestSharedData(Set.of(ResourceAccessType.WRITE)));
        incoming.getPerRequestReceivers().put("res-alias", shared);

        ApiKeyData outgoing = new ApiKeyData();
        ApiKeyData.initFromContext(outgoing, context(incoming, aliasPass("res-alias", RESOURCE_TARGET), null));

        assertEquals(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE), permissions(outgoing).get(RESOURCE_TARGET));
        assertEquals(Set.of(ResourceAccessType.WRITE), shared.get(RESOURCE_TARGET).permissions(), "the shared entry is not changed");
    }

    @Test
    void interceptorOfTheTargetGetsTheGrantAndTheAliasName() {
        ApiKeyData incoming = grantedKey(RESOURCE_TARGET);
        Interceptor interceptor = new Interceptor();
        interceptor.setName("interceptor");

        // chat completions name the chain's deployment by its encoded url, deployments POST by the decoded one
        for (String initialDeployment : List.of(RESOURCE_TARGET, "applications/bucket/my app")) {
            ApiKeyData outgoing = new ApiKeyData();
            ApiKeyData.initFromContext(outgoing, context(incoming, interceptor, initialDeployment));
            assertEquals(Map.of(RESOURCE_TARGET, ResourceAccessType.READ_ONLY), permissions(outgoing), initialDeployment);
            assertEquals("assistant", outgoing.getAliasName(), initialDeployment);
        }

        ApiKeyData unrelated = new ApiKeyData();
        ApiKeyData.initFromContext(unrelated, context(incoming, interceptor, "applications/bucket/other"));
        assertTrue(unrelated.getPerRequestSharedResources().isEmpty(), "the grant covers the target only");
        assertNull(unrelated.getAliasName());
    }

    @Test
    void otherDeploymentDoesNotGetTheGrantOfTheInitialDeployment() {
        // only an interceptor's hop acts for the initial deployment; another deployment's pass acts for itself
        Model other = new Model();
        other.setName("other");

        ApiKeyData outgoing = new ApiKeyData();
        ApiKeyData.initFromContext(outgoing, context(grantedKey(RESOURCE_TARGET), other, RESOURCE_TARGET));

        assertTrue(outgoing.getPerRequestSharedResources().isEmpty());
        assertNull(outgoing.getAliasName());
    }

    @Test
    void callbackOfConfigTargetGetsTheGrantAndTheAliasName() {
        ApiKeyData incoming = grantedKey(MODEL_URL);
        Model target = new Model();
        target.setName("gpt-4");

        ApiKeyData outgoing = new ApiKeyData();
        ApiKeyData.initFromContext(outgoing, context(incoming, target, null));

        assertEquals(Map.of(MODEL_URL, ResourceAccessType.READ_ONLY), permissions(outgoing));
        assertEquals("assistant", outgoing.getAliasName());
    }

    @Test
    void keyWithUnknownFieldsDecodes() {
        // a key stored by another Core version, as 0.50 with lentDeployment, must not fail to decode mid-request
        String json = """
                {"perRequestKey":"prk","lentDeployment":"gpt-4","perRequestSharedResources":{"models/platform/gpt-4":{"permissions":["READ"]}}}
                """;
        ApiKeyData decoded = ProxyUtil.convertToObject(json, ApiKeyData.class);

        assertNotNull(decoded);
        assertEquals(Map.of(MODEL_URL, ResourceAccessType.READ_ONLY), permissions(decoded));
        assertFalse(ProxyUtil.convertToString(decoded).contains("lentDeployment"));
    }

    @Test
    void keyCopiesTheRootOfTheIncomingKey() {
        ApiKeyData caller = perRequestKey();
        caller.setRootDeployment("tier");
        ProxyContext context = context(caller);
        when(context.getDeployment().getName()).thenReturn("m");
        ApiKeyData key = new ApiKeyData();

        ApiKeyData.initFromContext(key, context);

        assertEquals("tier", key.getRootDeployment());
    }

    @Test
    void rootRequestKeyTakesTheFirstEntryOfItsPath() {
        ProxyContext direct = context(new ApiKeyData());
        when(direct.getDeployment().getName()).thenReturn("m");
        assertEquals("m", rootOfKeyMintedBy(direct));

        // the client called the router; the pass serves the deployment it chose
        ProxyContext decided = context(new ApiKeyData());
        when(decided.getDeployment().getName()).thenReturn("m");
        RouterDecision decision = mock(RouterDecision.class);
        when(decision.getRouterName()).thenReturn("r1");
        when(decided.getDecision()).thenReturn(decision);
        assertEquals("r1", rootOfKeyMintedBy(decided));

        ProxyContext routed = context(new ApiKeyData(), null);
        Route route = new Route();
        route.setName("plain");
        when(routed.getRoute()).thenReturn(route);
        assertEquals("plain", rootOfKeyMintedBy(routed));
    }

    @Test
    void rootIsStoredAndKeyWithoutItDecodesWithNone() {
        ApiKeyData key = perRequestKey();
        key.setRootDeployment("tier");

        assertEquals("tier", ProxyUtil.convertToObject(ProxyUtil.convertToString(key), ApiKeyData.class).getRootDeployment());
        // a key without a root keeps the stored shape an older Core reads
        assertFalse(ProxyUtil.convertToString(perRequestKey()).contains("rootDeployment"));
        assertNull(ProxyUtil.convertToObject("{\"perRequestKey\":\"prk\"}", ApiKeyData.class).getRootDeployment());
    }

    // ---- the grant of a delegated link (delegated-links D7) ----

    @Test
    void keyOfLinkGrantedDeploymentGetsTheGrantAndNoAliasName() {
        // the incoming key names the alias in front of the holder, not of the deployment the link granted
        ApiKeyData incoming = perRequestKey();
        incoming.setAliasName("front");
        Model target = new Model();
        target.setName("gpt-4");
        ProxyContext origin = context(incoming, target, null);
        when(origin.getLinkGrant()).thenReturn(MODEL_URL);

        ApiKeyData outgoing = new ApiKeyData();
        ApiKeyData.initFromContext(outgoing, origin);
        assertEquals(Map.of(MODEL_URL, ResourceAccessType.READ_ONLY), permissions(outgoing));
        assertNull(outgoing.getAliasName());

        Interceptor interceptor = new Interceptor();
        interceptor.setName("i2");
        ProxyContext hop = context(new ApiKeyData(), interceptor, "gpt-4");
        when(hop.getLinkGrant()).thenReturn(MODEL_URL);
        ApiKeyData interceptorKey = new ApiKeyData();
        ApiKeyData.initFromContext(interceptorKey, hop);
        assertEquals(Map.of(MODEL_URL, ResourceAccessType.READ_ONLY), permissions(interceptorKey), "a root request too");
    }

    @Test
    void keyOfAnotherDeploymentGetsNoLinkGrant() {
        Model other = new Model();
        other.setName("other");
        ProxyContext context = context(perRequestKey(), other, null);
        when(context.getLinkGrant()).thenReturn(MODEL_URL);

        ApiKeyData outgoing = new ApiKeyData();
        ApiKeyData.initFromContext(outgoing, context);
        assertTrue(outgoing.getPerRequestSharedResources().isEmpty());
    }

    @Test
    void decideKeyGetsNoCandidateGrant() {
        // the decide request key is minted for the router while the pass holds its candidate's grant
        Router router = new Router();
        router.setName("r1");
        ProxyContext context = context(perRequestKey(), router, null);
        when(context.getLinkGrant()).thenReturn(MODEL_URL);

        ApiKeyData decideKey = new ApiKeyData();
        ApiKeyData.initFromContext(decideKey, context);
        assertTrue(decideKey.getPerRequestSharedResources().isEmpty());

        // a holder's link granted the router before its decision: the decide request key holds the router's grant
        context.getConfig().setRouters(Map.of("r1", router));
        when(context.getLinkGrant()).thenReturn("routers/platform/r1");
        ApiKeyData grantedRouterKey = new ApiKeyData();
        ApiKeyData.initFromContext(grantedRouterKey, context);
        assertEquals(Map.of("routers/platform/r1", ResourceAccessType.READ_ONLY), permissions(grantedRouterKey));
        assertNull(grantedRouterKey.getAliasName());
    }

    @Test
    void aliasPassGrantedByRouterRecordsItsNameAndMintsTheTargetGrantOnly() {
        ProxyContext context = context(perRequestKey(), aliasPass("hidden-alias", MODEL_URL), null);
        // the url the alias pass would get, were the branch of a link grant not kept out of it
        when(context.getLinkGrant()).thenReturn("hidden-alias");

        ApiKeyData outgoing = new ApiKeyData();
        ApiKeyData.initFromContext(outgoing, context);
        assertEquals(Map.of(MODEL_URL, ResourceAccessType.READ_ONLY), permissions(outgoing));
        assertEquals("hidden-alias", outgoing.getAliasName());
    }

    private static String rootOfKeyMintedBy(ProxyContext context) {
        ApiKeyData key = new ApiKeyData();
        ApiKeyData.initFromContext(key, context);
        return key.getRootDeployment();
    }

    private static Map<String, Set<ResourceAccessType>> permissions(ApiKeyData apiKeyData) {
        Map<String, Set<ResourceAccessType>> result = new HashMap<>();
        apiKeyData.getPerRequestSharedResources().forEach((url, data) -> result.put(url, data.permissions()));
        return result;
    }

    /**
     * The key an alias pass gives its target pass: the grant on {@code url} and the alias name.
     */
    private static ApiKeyData grantedKey(String url) {
        ApiKeyData apiKeyData = perRequestKey();
        apiKeyData.grant(url, ResourceAccessType.READ_ONLY);
        apiKeyData.setAliasName("assistant");
        return apiKeyData;
    }

    private static ApiKeyData perRequestKey() {
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("prk");
        apiKeyData.setExecutionPath(List.of("caller"));
        // non-empty headers are taken over as they are, so the request is not consulted
        apiKeyData.setHttpHeaders(Map.of(Proxy.HEADER_CONVERSATION_ID, "conversation"));
        return apiKeyData;
    }

    private static Deployment aliasPass(String name, String targetUrl) {
        Deployment pass = mock(Deployment.class, withSettings().extraInterfaces(AliasPass.class));
        when(pass.getName()).thenReturn(name);
        List<ResourceDependency> dependencies = List.of(new ResourceDependency().setKind(ResourceDependency.KIND)
                .setTarget(new ResourceDependency.Target().setUrl(targetUrl)).setAccess(ResourceAccessType.READ_ONLY).setRequired(true));
        when(((AliasPass) pass).getTargetDependencies()).thenReturn(dependencies);
        Alias alias = new Alias();
        alias.setName(name);
        alias.setUserRoles(Set.of("default-user"));
        when(((AliasPass) pass).getAlias()).thenReturn(alias);
        return pass;
    }

    @Test
    void flagIsNeverStored() {
        // a Core without the field rejects a stored key that has it, during a rollout and after a rollback, so a flagged
        // key is stored as an unflagged one, and a target pass reached over HTTP reads it without the flag
        ApiKeyData key = new ApiKeyData();
        key.setMadeByAliasPass(true);

        String json = ProxyUtil.convertToString(key);

        assertFalse(json.contains("madeByAliasPass"), json);
        assertFalse(ProxyUtil.convertToObject(json, ApiKeyData.class).isMadeByAliasPass());
    }

    @Test
    void initFromContextDoesNotCopyTheFlag() {
        // the target pass hands its call on, to an interceptor in front of it or as its own callback
        ApiKeyData aliasKey = perRequestKey();
        aliasKey.setMadeByAliasPass(true);

        ApiKeyData key = new ApiKeyData();
        ApiKeyData.initFromContext(key, context(aliasKey, aliasPass("res-alias", RESOURCE_TARGET), null));

        assertFalse(key.isMadeByAliasPass());
    }

    @Test
    void claimPathFlagIsNotStoredWithTheKey() {
        // a Core without the component refuses a stored key that has it, and only the root request reads it
        ApiKeyData key = new ApiKeyData();
        key.setExtractedClaims(new ExtractedClaims("alice", List.of("user"), "hash", ProxyUtil.MAPPER.createObjectNode(), "IMF",
                "Alice", null, true));

        String json = ProxyUtil.convertToString(key);
        ApiKeyData read = ProxyUtil.convertToObject(json, ApiKeyData.class);

        assertFalse(json.contains("costObjectPathSet"), json);
        assertEquals("IMF", read.getExtractedClaims().project());
        assertFalse(read.getExtractedClaims().costObjectPathSet());
    }

    @Test
    void keyStoredWithoutTheClaimPathFlagReads() {
        String json = "{\"extractedClaims\":{\"userId\":\"alice\",\"userRoles\":[\"user\"],\"userHash\":\"hash\","
                + "\"userClaims\":{},\"project\":\"IMF\",\"userDisplayName\":\"Alice\",\"userEmail\":null}}";

        ApiKeyData read = ProxyUtil.convertToObject(json, ApiKeyData.class);

        assertEquals("alice", read.getExtractedClaims().userId());
        assertFalse(read.getExtractedClaims().costObjectPathSet());
    }

    @Test
    void rootKeyTakesTheBudgetHeadersOfTheContext() {
        Deployment app = mock(Deployment.class);
        when(app.getName()).thenReturn("app");
        ProxyContext context = context(new ApiKeyData(), app);
        when(context.getBudgetIndication()).thenReturn("IMF/TKT-1");
        when(context.getHeaderCostObject()).thenReturn("IMF");

        ApiKeyData key = new ApiKeyData();
        ApiKeyData.initFromContext(key, context);

        assertEquals("IMF/TKT-1", key.getBudgetIndication());
        assertEquals("IMF", key.getHeaderCostObject());
    }

    @Test
    void childKeyKeepsTheRootsBudgetHeaders() {
        ApiKeyData caller = new ApiKeyData();
        caller.setPerRequestKey("caller-key");
        caller.setExecutionPath(List.of("app"));
        caller.setBudgetIndication("IMF/TKT-1");
        caller.setHeaderCostObject("IMF");
        Deployment model = mock(Deployment.class);
        when(model.getName()).thenReturn("m");
        ProxyContext context = context(caller, model);
        // what the application's own call carries is not read
        when(context.getBudgetIndication()).thenReturn("IMF/other");

        ApiKeyData key = new ApiKeyData();
        ApiKeyData.initFromContext(key, context);

        assertEquals("IMF/TKT-1", key.getBudgetIndication());
        assertEquals("IMF", key.getHeaderCostObject());
    }

    @Test
    void budgetHeadersAreLeftOutWhenAbsent() {
        // a Core without these fields refuses a stored key that has them
        String json = ProxyUtil.convertToString(new ApiKeyData());

        assertFalse(json.contains("budgetIndication"), json);
        assertFalse(json.contains("headerCostObject"), json);

        ApiKeyData key = new ApiKeyData();
        key.setBudgetIndication("IMF/TKT-1");
        assertEquals("IMF/TKT-1", ProxyUtil.convertToObject(ProxyUtil.convertToString(key), ApiKeyData.class).getBudgetIndication());
    }

    @Test
    void clientChannelIsLeftOutWhenAbsent() {
        // a Core without the field refuses a stored key that has it
        assertFalse(ProxyUtil.convertToString(new ApiKeyData()).contains("clientChannelId"));

        ApiKeyData key = new ApiKeyData();
        key.setClientChannelId("c1");
        assertEquals("c1", ProxyUtil.convertToObject(ProxyUtil.convertToString(key), ApiKeyData.class).getClientChannelId());
    }

    @Test
    void rootKeyTakesTheChannelOfTheRequestAndChildKeyOfItsParent() {
        ProxyContext rootContext = context(new ApiKeyData());
        when(rootContext.getExtractedClaims()).thenReturn(mock(ExtractedClaims.class));
        when(rootContext.getRequest().getHeader(Proxy.HEADER_CLIENT_CHANNEL_ID)).thenReturn("c1");
        ApiKeyData root = new ApiKeyData();
        ApiKeyData.initFromContext(root, rootContext);
        assertEquals("c1", root.getClientChannelId());

        root.setPerRequestKey("prk");
        root.setExecutionPath(List.of("app"));
        ProxyContext childContext = context(root);
        when(childContext.getRequest().getHeader(Proxy.HEADER_CLIENT_CHANNEL_ID)).thenReturn("c2");
        ApiKeyData child = new ApiKeyData();
        ApiKeyData.initFromContext(child, childContext);
        assertEquals("c1", child.getClientChannelId());
    }

    @Test
    void rootKeyOfAnApiKeyInitiatorTakesNoChannel() {
        ProxyContext rootContext = context(new ApiKeyData());
        when(rootContext.getRequest().getHeader(Proxy.HEADER_CLIENT_CHANNEL_ID)).thenReturn("c1");
        ApiKeyData root = new ApiKeyData();

        ApiKeyData.initFromContext(root, rootContext);

        assertNull(root.getClientChannelId());
    }

    @Test
    void blankChannelHeaderIsNoChannel() {
        ProxyContext rootContext = context(new ApiKeyData());
        when(rootContext.getExtractedClaims()).thenReturn(mock(ExtractedClaims.class));
        when(rootContext.getRequest().getHeader(Proxy.HEADER_CLIENT_CHANNEL_ID)).thenReturn(" ");
        ApiKeyData root = new ApiKeyData();

        ApiKeyData.initFromContext(root, rootContext);

        assertNull(root.getClientChannelId());
    }

    private static ProxyContext context(ApiKeyData apiKeyData) {
        return context(apiKeyData, mock(Deployment.class));
    }

    private static ProxyContext context(ApiKeyData apiKeyData, Deployment deployment) {
        return context(apiKeyData, deployment, null);
    }

    private static ProxyContext context(ApiKeyData apiKeyData, Deployment deployment, String initialDeployment) {
        Config config = new Config();
        Model model = new Model();
        model.setName("gpt-4");
        config.setModels(Map.of("gpt-4", model));

        ProxyContext context = mock(ProxyContext.class, Mockito.RETURNS_DEEP_STUBS);
        when(context.getApiKeyData()).thenReturn(apiKeyData);
        when(context.getRequest().headers()).thenReturn(MultiMap.caseInsensitiveMultiMap());
        when(context.getDeployment()).thenReturn(deployment);
        when(context.getInitialDeployment()).thenReturn(initialDeployment);
        when(context.getConfig()).thenReturn(config);
        when(context.getDecision()).thenReturn(null);
        when(context.getKey()).thenReturn(null);
        when(context.getExtractedClaims()).thenReturn(null);
        when(context.isChildPass()).thenReturn(false);
        return context;
    }
}
