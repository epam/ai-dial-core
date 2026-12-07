package com.epam.aidial.core.server.service;

import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.server.ProxyContext;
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
     * visited. An alias's target counts as visited under the alias's id, so a later id that is its name is not visited again.
     * A dependency that is gone or that the caller cannot see is skipped, and so is what it declares.
     */
    public void walk(DeploymentService deploymentService, ProxyContext context, Deployment root,
                     Collection<String> rootIds, Visitor visitor) {
        Set<String> seen = new HashSet<>(rootIds);
        Set<String> aliasTargets = new HashSet<>();
        ArrayDeque<String> queue = new ArrayDeque<>();
        enqueueUnseen(root, seen, queue);
        while (!queue.isEmpty()) {
            String id = queue.poll();
            if (aliasTargets.contains(id)) {
                continue;
            }
            Alias alias = null;
            Deployment deployment;
            try {
                deployment = deploymentService.findDeployment(context, id);
            } catch (PermissionDeniedException | ResourceNotFoundException e) {
                continue;
            }
            if (deployment instanceof Alias found) {
                alias = found;
                try {
                    deployment = deploymentService.getAliasService().findTarget(context, found);
                } catch (HttpException e) {
                    // an alias whose target is missing or not usable by the caller answers 503 or 403
                    continue;
                }
                aliasTargets.add(deployment.getName());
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
