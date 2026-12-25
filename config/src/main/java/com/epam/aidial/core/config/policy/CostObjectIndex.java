package com.epam.aidial.core.config.policy;

import com.epam.aidial.core.config.Key;
import com.epam.aidial.core.config.KeyBudget;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The budget instances of every cost object, derived from the policies and assignments of a
 * {@link com.epam.aidial.core.config.Config}. Immutable, so it is swapped together with the maps it came from.
 * A record whose policy is missing yields no instance.
 */
public final class CostObjectIndex {

    public static final CostObjectIndex EMPTY = new CostObjectIndex(Map.of(), List.of());

    private final Map<String, List<BudgetInstance>> instancesByCostObject;
    private final Map<String, List<BudgetInstance>> standaloneCapsByCostObject;
    private final Map<String, List<BudgetInstance>> attachedCapsByHost;
    private final List<BudgetInstance> unscopedCaps;

    private CostObjectIndex(Map<String, List<BudgetInstance>> instancesByCostObject, List<BudgetInstance> unscopedCaps) {
        this.instancesByCostObject = instancesByCostObject;
        this.unscopedCaps = unscopedCaps;
        this.standaloneCapsByCostObject = new HashMap<>();
        this.attachedCapsByHost = new HashMap<>();
        instancesByCostObject.forEach((costObject, instances) -> instances.stream().filter(BudgetInstance::isCap).forEach(cap -> {
            if (cap.attachedTo() == null) {
                standaloneCapsByCostObject.computeIfAbsent(costObject, key -> new ArrayList<>()).add(cap);
            } else {
                attachedCapsByHost.computeIfAbsent(cap.attachedTo(), key -> new ArrayList<>()).add(cap);
            }
        }));
    }

    /**
     * @param policies    by path relative to the policies folder
     * @param assignments by path relative to the assignments folder, {@code <costObject>/<id>}
     * @param packages    by name, to expand the package references of the policies' objects
     */
    public static CostObjectIndex build(Map<String, Policy> policies, Map<String, PolicyAssignment> assignments,
                                        Map<String, PolicyPackage> packages) {
        return build(policies, assignments, packages, List.of());
    }

    /**
     * @param keys the project keys; each bound key whose policy can be bound yields the instance
     *             {@code <costObject>/key:<name>}, with the subject {@code key} {@code EQUAL} its id. A binding whose
     *             policy is missing or cannot be bound yields none: the key's budget is withdrawn.
     */
    public static CostObjectIndex build(Map<String, Policy> policies, Map<String, PolicyAssignment> assignments,
                                        Map<String, PolicyPackage> packages, Collection<Key> keys) {
        Map<String, List<BudgetInstance>> instancesByCostObject = new HashMap<>();
        List<BudgetInstance> unscopedCaps = new ArrayList<>();
        Map<String, PolicyObjectSet> coveredByPolicyPath = new HashMap<>();
        policies.forEach((path, policy) -> {
            if (policy.getObject() != null) {
                coveredByPolicyPath.put(path, policy.getObject().expand(packages));
            }
        });
        policies.forEach((path, policy) -> {
            String costObject = folderOf(path);
            if (policy.isSelfApplying()) {
                BudgetInstance instance = new BudgetInstance(path, path, policy, null, policy.getSubject(), coveredByPolicyPath.get(path));
                if (costObject != null) {
                    add(instancesByCostObject, costObject, instance);
                } else if (instance.isCap()) {
                    unscopedCaps.add(instance);
                }
            }
        });
        assignments.forEach((path, assignment) -> {
            Policy policy = policies.get(assignment.getPolicy());
            String costObject = folderOf(path);
            if (policy != null && costObject != null) {
                List<PolicySubjectRule> subject = policy.getSubject() != null ? policy.getSubject() : assignment.getSubject();
                add(instancesByCostObject, costObject, new BudgetInstance(path, assignment.getPolicy(), policy, assignment, subject,
                        coveredByPolicyPath.get(assignment.getPolicy())));
            }
        });
        for (Key key : keys) {
            String instanceId = resolveKeyInstanceId(key);
            Policy policy = instanceId == null ? null : policies.get(key.getBudget().getPolicy());
            if (policy == null || resolveBindingProblem(key.getBudget(), policy) != null) {
                continue;
            }
            PolicyAssignment assignment = deriveAssignment(key, policy);
            add(instancesByCostObject, key.getBudget().getCostObject(), new BudgetInstance(instanceId, key.getBudget().getPolicy(), policy,
                    assignment, assignment.getSubject(), coveredByPolicyPath.get(key.getBudget().getPolicy())));
        }
        instancesByCostObject.replaceAll((costObject, instances) -> List.copyOf(instances));
        return new CostObjectIndex(Map.copyOf(instancesByCostObject), List.copyOf(unscopedCaps));
    }

    /**
     * The id of the instance the key's binding derives, {@code <costObject>/key:<name>}.
     *
     * @return null when the key has no binding, no id, or an id whose name cannot be a path element
     */
    public static String resolveKeyInstanceId(Key key) {
        KeyBudget budget = key.getBudget();
        String id = key.getId();
        if (budget == null || id == null || budget.getCostObject() == null || budget.getPolicy() == null || !id.startsWith(Key.ID_PREFIX)) {
            return null;
        }
        String name = id.substring(Key.ID_PREFIX.length());
        if (name.isEmpty() || name.contains("/") || name.contains("%")) {
            return null;
        }
        return budget.getCostObject() + "/" + PolicyAssignmentValidator.KEY_INSTANCE_PREFIX + name;
    }

    /**
     * Why the policy cannot pay for a key bound to it: the binding's assignment pins the subject, and the cost object
     * unless the policy does.
     *
     * @return null when it can be bound
     */
    public static String resolveBindingProblem(KeyBudget budget, Policy policy) {
        if (policy.getKind() != PolicyKind.BUDGET || policy.getQuantity() != PolicyQuantity.COST) {
            return "Policy '" + budget.getPolicy() + "' is not a cost budget";
        }
        if (policy.getSubject() != null) {
            return "Policy '" + budget.getPolicy() + "' pins a subject; a key can be bound only to a policy without one";
        }
        if (policy.getCostObject() != null && !policy.getCostObject().equals(budget.getCostObject())) {
            return "Policy '" + budget.getPolicy() + "' pins cost object '" + policy.getCostObject() + "', not '" + budget.getCostObject() + "'";
        }
        String folder = folderOf(budget.getPolicy());
        if (folder != null && !folder.equals(budget.getCostObject())) {
            return "Policy '" + budget.getPolicy() + "' is a project policy of cost object '" + folder + "'";
        }
        return null;
    }

    private static PolicyAssignment deriveAssignment(Key key, Policy policy) {
        PolicySubjectRule rule = new PolicySubjectRule();
        rule.setSource(PolicyAssignmentValidator.KEY_SOURCE);
        rule.setFunction(PolicySubjectRule.Function.EQUAL);
        rule.setTargets(List.of(key.getId()));
        PolicyAssignment assignment = new PolicyAssignment();
        assignment.setPolicy(key.getBudget().getPolicy());
        assignment.setSubject(List.of(rule));
        if (policy.getCostObject() == null) {
            assignment.setCostObject(key.getBudget().getCostObject());
        }
        return assignment;
    }

    public Set<String> getCostObjects() {
        return instancesByCostObject.keySet();
    }

    public List<BudgetInstance> getInstances(String costObject) {
        return instancesByCostObject.getOrDefault(costObject, List.of());
    }

    /**
     * The caps that count the calls of one cost object and hang on no budget: the self-applying ones that pin it,
     * and the assignments without {@code attachedTo}.
     */
    public List<BudgetInstance> getStandaloneCaps(String costObject) {
        return standaloneCapsByCostObject.getOrDefault(costObject, List.of());
    }

    /**
     * The caps that hang on the budget instance with that id.
     */
    public List<BudgetInstance> getAttachedCaps(String hostId) {
        return attachedCapsByHost.getOrDefault(hostId, List.of());
    }

    /**
     * The self-applying caps that pin no cost object and so count every call.
     */
    public List<BudgetInstance> getUnscopedCaps() {
        return unscopedCaps;
    }

    /**
     * Every budget and cap: those of each cost object, and the caps that pin none. In no particular order.
     */
    public List<BudgetInstance> listInstances() {
        List<BudgetInstance> instances = new ArrayList<>(unscopedCaps);
        instancesByCostObject.values().forEach(instances::addAll);
        return instances;
    }

    private static void add(Map<String, List<BudgetInstance>> instancesByCostObject, String costObject, BudgetInstance instance) {
        instancesByCostObject.computeIfAbsent(costObject, key -> new ArrayList<>()).add(instance);
    }

    private static String folderOf(String path) {
        int slash = path.indexOf('/');
        return slash < 0 ? null : path.substring(0, slash);
    }
}
