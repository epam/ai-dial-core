package com.epam.aidial.core.config.policy;

import java.util.List;

/**
 * One budget or cap that applies to a cost object: an assignment of a policy, or a self-applying policy.
 *
 * @param id         path of the assignment, or of the policy when it applies by itself
 * @param policyPath path of the policy
 * @param policy     the policy as stored at {@code policyPath}
 * @param assignment the assignment, or {@code null} for a self-applying policy
 * @param subject    the subject rules, pinned by the policy or by the assignment
 * @param covered    the policy's object with its package references replaced by the packages' members
 */
public record BudgetInstance(String id, String policyPath, Policy policy, PolicyAssignment assignment,
                             List<PolicySubjectRule> subject, PolicyObjectSet covered) {

    /**
     * An instance whose policy names no package, so that it covers its object as written.
     */
    public BudgetInstance(String id, String policyPath, Policy policy, PolicyAssignment assignment, List<PolicySubjectRule> subject) {
        this(id, policyPath, policy, assignment, subject, policy.getObject());
    }

    /**
     * Whether the budget keeps a counter per matched object: its policy's {@code per} has {@code object}.
     */
    public boolean isPerObject() {
        return policy.getPer() != null && policy.getPer().contains(PolicyAssignmentValidator.OBJECT_PER);
    }

    /**
     * The id of the budget instance a cap hangs on, {@code null} for a budget and for a standalone cap.
     */
    public String attachedTo() {
        return assignment == null ? null : assignment.getAttachedTo();
    }

    /**
     * The label to show: the assignment's non-blank display name, else the policy's, else the instance id, which is the
     * value of {@code X-DIAL-BUDGET} for a budget.
     */
    public String displayName() {
        String assigned = assignment == null ? null : assignment.getDisplayName();
        if (assigned != null && !assigned.isBlank()) {
            return assigned;
        }
        String named = policy.getDisplayName();
        return named != null && !named.isBlank() ? named : id;
    }

    /**
     * What the policy's {@code object} names, as written and sorted: {@code @<package>} for a package, a deployment
     * name, or {@code *} for every deployment. A package is never expanded, so no member of one is named.
     */
    public List<String> packages() {
        List<String> names = policy.getObject().names();
        return names == null ? List.of(PolicyObjectSet.ALL) : names;
    }

    /**
     * Whether the instance is an assignment or a self-applying policy of a cap.
     */
    public boolean isCap() {
        return policy.getKind() == PolicyKind.CAP;
    }

    /**
     * The path of the assignment that grants the budget, {@code <costObject>/<id>}, or {@code null} for a
     * self-applying policy. The assignment's own {@code id} field is optional, so the path is the instance's.
     */
    public String assignmentPath() {
        return assignment == null ? null : id;
    }
}
