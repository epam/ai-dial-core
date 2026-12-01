package com.epam.aidial.core.config.policy;

import java.util.ArrayList;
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
        instancesByCostObject.replaceAll((costObject, instances) -> List.copyOf(instances));
        return new CostObjectIndex(Map.copyOf(instancesByCostObject), List.copyOf(unscopedCaps));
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

    private static void add(Map<String, List<BudgetInstance>> instancesByCostObject, String costObject, BudgetInstance instance) {
        instancesByCostObject.computeIfAbsent(costObject, key -> new ArrayList<>()).add(instance);
    }

    private static String folderOf(String path) {
        int slash = path.indexOf('/');
        return slash < 0 ? null : path.substring(0, slash);
    }
}
