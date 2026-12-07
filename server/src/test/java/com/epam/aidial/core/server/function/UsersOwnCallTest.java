package com.epam.aidial.core.server.function;

import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.config.Router;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.RouterDecision;
import com.epam.aidial.core.server.data.permission.PerRequestSharedData;
import com.epam.aidial.core.server.security.ExtractedClaims;
import com.epam.aidial.core.server.service.DeploymentGrants;
import com.epam.aidial.core.server.service.DeploymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * Which passes {@link ResolveResourceDependenciesFn#isUsersOwnCall} counts as the user's own call: the request and the
 * incoming key's own fields tell it, on every route.
 */
@ExtendWith(MockitoExtension.class)
public class UsersOwnCallTest {

    private static final InterfaceType TYPE = InterfaceType.OPENAI_CHAT_COMPLETIONS;

    @Mock
    private ProxyContext context;

    @Mock
    private Proxy proxy;
    @Mock
    private DeploymentService deploymentService;

    private Config config;
    private Router decisionRouter;
    private ApiKeyData key;

    @BeforeEach
    void setUp() {
        config = new Config();
        decisionRouter = router(Router.Mode.DECISION);
        decisionRouter.setName("r");
        config.setRouters(Map.of("r", decisionRouter, "p", router(Router.Mode.PROXY)));
        key = new ApiKeyData();
        // lenient: most tests have no global interceptors in front of the router
        lenient().when(proxy.getDeploymentService()).thenReturn(deploymentService);
        lenient().when(deploymentService.getInterceptors(any(), any(), any())).thenReturn(List.of());
    }

    private static Router router(Router.Mode mode) {
        Router router = new Router();
        router.setMode(mode);
        return router;
    }

    private void asUser() {
        when(context.getExtractedClaims()).thenReturn(new ExtractedClaims("user", List.of(), "hash", null, null, null, null));
        when(context.getUserId()).thenReturn("user");
        when(context.getApiKeyData()).thenReturn(key);
        lenient().when(context.isOriginalRequest()).thenAnswer(call -> key.getPerRequestKey() == null);
        lenient().when(context.isChainContinuation(any())).thenAnswer(call -> context.getDeployment().getName().equals(key.getInitialDeployment())
                && call.<InterfaceType>getArgument(0).getValue().equals(key.getInitialDeploymentApi()));
    }

    private void readPath() {
        when(context.getConfig()).thenReturn(config);
    }

    private void callingAlias() {
        when(context.getCallingAlias()).thenReturn(new Alias());
    }

    private void servingApplication() {
        Application application = new Application();
        application.setName("app");
        // lenient: a check that returns before reading the deployment leaves it unread
        lenient().when(context.getDeployment()).thenReturn(application);
    }

    private void viaKey(List<String> path) {
        key.setPerRequestKey("prk");
        key.setExecutionPath(path);
    }

    private void interceptedBy(List<String> interceptors, int index) {
        key.setInterceptors(interceptors);
        key.setInterceptorIndex(index);
        key.setInitialDeployment("app");
        key.setInitialDeploymentApi(TYPE.getValue());
    }

    @Test
    void isUsersOwnCall_directCall() {
        asUser();

        assertTrue(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, TYPE));
    }

    @Test
    void isUsersOwnCall_aliasTarget() {
        asUser();
        readPath();
        callingAlias();
        viaKey(List.of("alias"));
        key.setAliasName("alias");

        assertTrue(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, TYPE));
    }

    @Test
    void isUsersOwnCall_aliasTheKeyDoesNotName() {
        asUser();
        readPath();
        viaKey(List.of("alias"));
        key.setAliasName("alias");

        assertFalse(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, TYPE));
    }

    @Test
    void isUsersOwnCall_afterInterceptors() {
        asUser();
        readPath();
        servingApplication();
        viaKey(List.of("i1", "i2"));
        interceptedBy(List.of("i1", "i2", "i3"), 1);

        assertTrue(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, TYPE));
    }

    @Test
    void isUsersOwnCall_afterInterceptorsOnAnotherInterface() {
        asUser();
        readPath();
        servingApplication();
        viaKey(List.of("i1"));
        interceptedBy(List.of("i1"), 0);

        assertFalse(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, InterfaceType.OPENAI_RESPONSES));
        assertFalse(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, null));
    }

    @Test
    void isUsersOwnCall_routerAliasInterceptors() {
        asUser();
        readPath();
        callingAlias();
        servingApplication();
        viaKey(List.of("r", "alias", "i1"));
        key.setAliasName("alias");
        interceptedBy(List.of("i1"), 0);

        assertTrue(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, TYPE));
    }

    @Test
    void isUsersOwnCall_decisionRouterCandidateAlias() {
        asUser();
        readPath();
        callingAlias();
        viaKey(List.of("r", "x"));
        key.setAliasName("x");

        assertTrue(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, TYPE));
    }

    @Test
    void isUsersOwnCall_proxyRouterKeyThroughAnAlias() {
        asUser();
        readPath();
        viaKey(List.of("p", "x"));
        key.setAliasName("x");

        assertFalse(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, TYPE));
    }

    @Test
    void isUsersOwnCall_proxyRouterToAnApplicationWithAnInterceptor() {
        asUser();
        readPath();
        // the rest of the path would pass as the user's call if the proxy router were skipped
        servingApplication();
        viaKey(List.of("p", "i1"));
        interceptedBy(List.of("i1"), 0);

        assertFalse(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, TYPE));
    }

    @Test
    void isUsersOwnCall_decideRequestsKey() {
        asUser();
        readPath();
        viaKey(List.of("r"));

        assertFalse(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, TYPE));
    }

    @Test
    void isUsersOwnCall_interceptorCallingAnotherDeployment() {
        asUser();
        readPath();
        Application other = new Application();
        other.setName("other");
        when(context.getDeployment()).thenReturn(other);
        viaKey(List.of("i1"));
        interceptedBy(List.of("i1"), 0);

        assertFalse(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, TYPE));
    }

    @Test
    void isUsersOwnCall_interceptorPathThatIsNotTheKeysChain() {
        asUser();
        readPath();
        viaKey(List.of("i2"));
        interceptedBy(List.of("i1"), 0);

        assertFalse(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, TYPE));
    }

    @Test
    void isUsersOwnCall_keyAnApplicationMinted() {
        asUser();
        readPath();
        viaKey(List.of("app"));

        assertFalse(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, TYPE));
    }

    @Test
    void isUsersOwnCall_keyAnApplicationMintedForAnAlias() {
        asUser();
        readPath();
        viaKey(List.of("app", "alias"));
        key.setAliasName("alias");

        assertFalse(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, TYPE));
    }

    @Test
    void isUsersOwnCall_keyWithoutExecutionPath() {
        asUser();
        viaKey(null);

        assertFalse(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, TYPE));
    }

    @Test
    void isUsersOwnCall_apiKey() {
        when(context.getExtractedClaims()).thenReturn(null);

        assertFalse(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, TYPE));
    }

    @Test
    void isUsersOwnCall_tokenWithoutUserId() {
        when(context.getExtractedClaims()).thenReturn(new ExtractedClaims(null, List.of(), "hash", null, "project", null, null));
        when(context.getUserId()).thenReturn(null);

        assertFalse(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, TYPE));
    }

    private void globalInterceptors(String... names) {
        when(deploymentService.getInterceptors(any(), eq(decisionRouter), any())).thenReturn(List.of(names));
    }

    /** The alias {@code name} the key holds a grant for on the router. */
    private void aliasGrantedOnRouter(String name) {
        key.setAliasName(name);
        key.setPerRequestSharedResources(Map.of(DeploymentGrants.urlOf(config, "r"), new PerRequestSharedData(Set.of(ResourceAccessType.READ))));
    }

    private void servingRouterDecision() {
        readPath();
        when(context.getDecision()).thenReturn(new RouterDecision(decisionRouter, TYPE, List.of("app"), 0));
    }

    @Test
    void isUsersOwnCall_candidateOnTheRoutersPassBehindGlobalInterceptor() {
        asUser();
        servingRouterDecision();
        viaKey(List.of("i1"));
        key.setInterceptors(List.of("i1"));
        key.setInterceptorIndex(0);
        key.setInitialDeployment("r");
        key.setInitialDeploymentApi(TYPE.getValue());

        assertTrue(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, TYPE));
    }

    @Test
    void isUsersOwnCall_candidateOnTheRoutersPassThroughAnAliasOfTheRouter() {
        asUser();
        servingRouterDecision();
        viaKey(List.of("to-r", "i1"));
        aliasGrantedOnRouter("to-r");
        key.setInterceptors(List.of("i1"));
        key.setInterceptorIndex(0);
        key.setInitialDeployment("r");
        key.setInitialDeploymentApi(TYPE.getValue());

        assertTrue(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, TYPE));
    }

    @Test
    void isUsersOwnCall_candidateOnTheRoutersPassThroughAnAliasWithoutGlobalInterceptors() {
        asUser();
        servingRouterDecision();
        viaKey(List.of("to-r"));
        aliasGrantedOnRouter("to-r");

        assertTrue(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, TYPE));
    }

    @Test
    void isUsersOwnCall_candidateOnTheRoutersPassWhenTheAliasDoesNotGrantTheRouter() {
        asUser();
        servingRouterDecision();
        viaKey(List.of("to-r"));
        key.setAliasName("to-r");

        assertFalse(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, TYPE));
    }

    @Test
    void isUsersOwnCall_candidateWithItsOwnInterceptorHandedOff() {
        asUser();
        readPath();
        servingApplication();
        globalInterceptors("i1");
        viaKey(List.of("i1", "r", "i2"));
        interceptedBy(List.of("i2"), 0);

        assertTrue(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, TYPE));
    }

    @Test
    void isUsersOwnCall_candidateAliasHandedOff() {
        asUser();
        readPath();
        callingAlias();
        servingApplication();
        globalInterceptors("i1");
        viaKey(List.of("i1", "r", "to-star", "i1"));
        key.setAliasName("to-star");
        interceptedBy(List.of("i1"), 0);

        assertTrue(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, TYPE));
    }

    @Test
    void isUsersOwnCall_interceptorsInFrontOfTheRouterTwice() {
        asUser();
        readPath();
        globalInterceptors("i1");
        viaKey(List.of("i1", "i1", "r"));

        assertFalse(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, TYPE));
    }

    @Test
    void isUsersOwnCall_applicationInFrontOfTheRouter() {
        asUser();
        readPath();
        globalInterceptors("i1");
        viaKey(List.of("i1", "caller-app", "i1", "r"));

        assertFalse(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, TYPE));
    }

    @Test
    void isUsersOwnCall_prefixThatIsNotTheRoutersInterceptors() {
        asUser();
        readPath();
        servingApplication();
        globalInterceptors("i1");
        viaKey(List.of("i2", "r", "i3"));
        interceptedBy(List.of("i3"), 0);

        assertFalse(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, TYPE));
    }

    @Test
    void isUsersOwnCall_decideRequestsKeyBehindGlobalInterceptor() {
        asUser();
        readPath();
        globalInterceptors("i1");
        viaKey(List.of("i1", "r"));

        assertFalse(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, TYPE));
    }

    @Test
    void isUsersOwnCall_proxyRouterBehindGlobalInterceptor() {
        asUser();
        readPath();
        viaKey(List.of("i1", "p"));

        assertFalse(ResolveResourceDependenciesFn.isUsersOwnCall(context, proxy, TYPE));
    }
}
