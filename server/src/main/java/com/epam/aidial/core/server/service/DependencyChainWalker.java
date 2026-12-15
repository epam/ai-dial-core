package com.epam.aidial.core.server.service;

import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.alias.AliasService;
import com.epam.aidial.core.storage.exception.ResourceNotFoundException;
import com.epam.aidial.core.storage.http.HttpException;
import lombok.experimental.UtilityClass;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import javax.annotation.Nullable;

/** The chain a deployment declares in {@code dependencies}, at any depth. */
@UtilityClass
public class DependencyChainWalker {

    public interface Visitor {
        /**
         * @param id         the id as the chain declares it
         * @param deployment the deployment found; for an alias, its target
         * @param alias      the alias the id names, or null
         */
        void visit(String id, Deployment deployment, @Nullable Alias alias);
    }

    /**
     * Walks the chain breadth first, visiting each id once, so a cycle ends. {@code root} and its {@code rootIds} are not
     * visited. An alias's target name is marked seen once the alias resolves, so an id declared later that is that name is not queued;
     * one queued before is visited too.
     * A dependency that is gone or that the caller cannot see, and an alias whose target fails, answer as
     * {@link DeploymentService#findDeployment} and {@link AliasService#findTarget} do: the error propagates.
     */
    public void walk(DeploymentService deploymentService, ProxyContext context, Deployment root,
                     Collection<String> rootIds, Visitor visitor) {
        walkChain(deploymentService, context, root, rootIds, visitor, false);
    }

    /**
     * {@link #walk} that skips a dependency that is gone, that the caller cannot see or whose id names no deployment, and what
     * it declares, instead of failing.
     */
    public void walkSkippingUnseen(DeploymentService deploymentService, ProxyContext context, Deployment root,
                                   Collection<String> rootIds, Visitor visitor) {
        walkChain(deploymentService, context, root, rootIds, visitor, true);
    }

    private void walkChain(DeploymentService deploymentService, ProxyContext context, Deployment root,
                           Collection<String> rootIds, Visitor visitor, boolean skipUnseen) {
        Set<String> seen = new HashSet<>(rootIds);
        ArrayDeque<String> queue = new ArrayDeque<>();
        enqueueUnseen(root, seen, queue);
        while (!queue.isEmpty()) {
            String id = queue.poll();
            Alias alias = null;
            Deployment deployment;
            try {
                deployment = deploymentService.findDeployment(context, id);
            } catch (PermissionDeniedException | ResourceNotFoundException | IllegalArgumentException e) {
                if (skipUnseen) {
                    continue;
                }
                throw e;
            }
            if (deployment instanceof Alias found) {
                alias = found;
                try {
                    deployment = deploymentService.getAliasService().findTarget(context, found);
                } catch (HttpException e) {
                    // an alias whose target is missing or not usable by the caller answers 503 or 403
                    if (skipUnseen) {
                        continue;
                    }
                    throw e;
                }
                seen.add(deployment.getName());
            }
            visitor.visit(id, deployment, alias);
            enqueueUnseen(deployment, seen, queue);
        }
    }

    private void enqueueUnseen(Deployment deployment, Set<String> seen, ArrayDeque<String> queue) {
        for (String id : deployment.getDependencies()) {
            if (seen.add(id)) {
                queue.offer(id);
            }
        }
    }
}
