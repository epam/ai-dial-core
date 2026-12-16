package com.epam.aidial.core.server.service;

import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.alias.AliasService;
import com.epam.aidial.core.storage.exception.ResourceNotFoundException;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DependencyChainWalkerTest {

    @Mock
    private DeploymentService deploymentService;

    @Mock
    private AliasService aliasService;

    @Mock
    private ProxyContext context;

    private final List<String> visits = new ArrayList<>();

    @BeforeEach
    void aliasService() {
        lenient().when(deploymentService.getAliasService()).thenReturn(aliasService);
    }

    @Test
    void testEachIdOnceAndTheRootNever() {
        Application root = application("root", "b", "c");
        found(application("b", "d", "root"));
        found(application("c", "d"));
        found(application("d", "b"));

        walk(root);

        assertEquals(List.of("b", "c", "d"), visits);
    }

    @Test
    void testAliasIsVisitedAsItsTarget() {
        Application root = application("root", "x");
        Alias alias = new Alias();
        alias.setName("x");
        Application target = application("t", "e");
        when(deploymentService.findDeployment(context, "x")).thenReturn(alias);
        when(aliasService.findTarget(context, alias)).thenReturn(target);
        found(application("e"));

        DependencyChainWalker.walk(deploymentService, context, root, List.of("root"), (id, deployment, found) ->
                visits.add(id + ":" + deployment.getName() + ":" + (found == alias)));

        assertEquals(List.of("x:t:true", "e:e:false"), visits);
    }

    @Test
    void testMissingPropagates() {
        Application root = application("root", "gone");
        when(deploymentService.findDeployment(context, "gone")).thenThrow(new ResourceNotFoundException("gone"));

        assertThrows(ResourceNotFoundException.class, () -> walk(root));
    }

    @Test
    void testForbiddenPropagates() {
        Application root = application("root", "ok", "hidden");
        found(application("ok"));
        when(deploymentService.findDeployment(context, "hidden")).thenThrow(new PermissionDeniedException("hidden"));

        assertThrows(PermissionDeniedException.class, () -> walk(root));
    }

    @Test
    void testAliasWithoutUsableTargetPropagates() {
        Application root = application("root", "x");
        Alias alias = new Alias();
        when(deploymentService.findDeployment(context, "x")).thenReturn(alias);
        when(aliasService.findTarget(context, alias)).thenThrow(new HttpException(HttpStatus.SERVICE_UNAVAILABLE, "no target"));

        HttpException e = assertThrows(HttpException.class, () -> walk(root));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, e.getStatus());
    }

    @Test
    void testSkippingOtherFailureOfTheLookupPropagates() {
        Application root = application("root", "b");
        when(deploymentService.findDeployment(context, "b")).thenThrow(new IllegalStateException("storage unavailable"));

        assertThrows(IllegalStateException.class, () -> walkSkippingUnseen(root));
    }

    @Test
    void testSkippingInvalidIdSkipsIt() {
        // a config file may declare an id that names no deployment: its own call would fail the same way
        Application root = application("root", "not a deployment", "ok");
        when(deploymentService.findDeployment(context, "not a deployment")).thenThrow(new IllegalArgumentException("Unknown resource type"));
        found(application("ok"));

        walkSkippingUnseen(root);

        assertEquals(List.of("ok"), visits);
    }

    @Test
    void testSkippingMissingAndForbiddenSkipsTheirDependencies() {
        Application root = application("root", "gone", "hidden", "ok");
        when(deploymentService.findDeployment(context, "gone")).thenThrow(new ResourceNotFoundException("gone"));
        when(deploymentService.findDeployment(context, "hidden")).thenThrow(new PermissionDeniedException("hidden"));
        found(application("ok"));

        walkSkippingUnseen(root);

        assertEquals(List.of("ok"), visits);
    }

    @Test
    void testSkippingAliasWithoutUsableTargetSkipsIt() {
        Application root = application("root", "x", "ok");
        Alias alias = new Alias();
        when(deploymentService.findDeployment(context, "x")).thenReturn(alias);
        when(aliasService.findTarget(context, alias)).thenThrow(new HttpException(HttpStatus.SERVICE_UNAVAILABLE, "no target"));
        found(application("ok"));

        walkSkippingUnseen(root);

        assertEquals(List.of("ok"), visits);
    }

    @Test
    void testOtherFailureOfTheLookupPropagates() {
        Application root = application("root", "b");
        when(deploymentService.findDeployment(context, "b")).thenThrow(new IllegalArgumentException("broken"));

        assertThrows(IllegalArgumentException.class, () -> walk(root));
    }

    @Test
    void testTargetOfAnAliasIsNotQueuedUnderItsNameAfterTheAlias() {
        Application root = application("root", "x", "after");
        Alias alias = new Alias();
        alias.setName("x");
        Application target = application("t", "e");
        when(deploymentService.findDeployment(context, "x")).thenReturn(alias);
        when(aliasService.findTarget(context, alias)).thenReturn(target);
        found(application("after", "t"));
        found(application("e"));

        walk(root);

        assertEquals(List.of("x", "after", "e"), visits);
    }

    @Test
    void testTargetOfAnAliasQueuedBeforeItsAliasIsVisitedToo() {
        Application root = application("root", "x", "t", "after");
        Alias alias = new Alias();
        alias.setName("x");
        Application target = application("t", "e");
        when(deploymentService.findDeployment(context, "x")).thenReturn(alias);
        when(aliasService.findTarget(context, alias)).thenReturn(target);
        found(target);
        found(application("e"));
        found(application("after"));

        walk(root);

        assertEquals(List.of("x", "t", "after", "e"), visits);
    }

    private void walk(Deployment root) {
        DependencyChainWalker.walk(deploymentService, context, root, List.of(root.getName()), (id, deployment, alias) -> visits.add(id));
    }

    private void walkSkippingUnseen(Deployment root) {
        DependencyChainWalker.walkSkippingUnseen(deploymentService, context, root, List.of(root.getName()), (id, deployment, alias) -> visits.add(id));
    }

    private void found(Application application) {
        when(deploymentService.findDeployment(context, application.getName())).thenReturn(application);
    }

    private static Application application(String name, String... dependencies) {
        Application application = new Application();
        application.setName(name);
        application.setDependencies(List.of(dependencies));
        return application;
    }
}
