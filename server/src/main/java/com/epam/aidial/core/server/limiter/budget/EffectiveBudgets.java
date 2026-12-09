package com.epam.aidial.core.server.limiter.budget;

import com.epam.aidial.core.config.Rule;
import com.epam.aidial.core.config.policy.BudgetInstance;
import com.epam.aidial.core.config.policy.CostObjectIndex;
import com.epam.aidial.core.config.policy.PolicyAssignmentValidator;
import com.epam.aidial.core.config.policy.PolicyKind;
import com.epam.aidial.core.config.policy.PolicyObjectSet;
import com.epam.aidial.core.config.policy.PolicyPackage;
import com.epam.aidial.core.config.policy.PolicyQuantity;
import com.epam.aidial.core.config.policy.PolicySubjectRule;
import com.epam.aidial.core.server.security.ExtractedClaims;
import com.epam.aidial.core.server.security.RuleMatcher;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Metrics;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import javax.annotation.Nullable;

/**
 * Answers which budgets can pay for a call. Pure and in memory: the order is a total order, so every pod
 * returns the same list for the same index.
 */
@Slf4j
@UtilityClass
public class EffectiveBudgets {

    private static final Comparator<BudgetInstance> ORDER = Comparator
            .comparing((BudgetInstance instance) -> instance.policy().getPriority(), Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(BudgetInstance::id);

    private static final Counter AMBIGUOUS_PRIORITY = Counter.builder("dial_budget_ambiguous_priority_total")
            .description("Calls where budgets of different policies tie on priority")
            .register(Metrics.globalRegistry);

    /**
     * Only the budgets covering the earliest position of the chain that any budget covers are candidates, so a budget
     * of a tier alias takes a call before a budget of the model behind it.
     *
     * @param claims claims of the root initiator, {@code null} for an API key caller, which no budget reaches
     * @param chain  the names the call was reached through, from the head of the coverage chain to the model
     * @return the budgets that can pay, by policy priority (lower first) and then by id
     */
    public List<BudgetInstance> resolve(CostObjectIndex index, String costObject, ExtractedClaims claims, List<String> chain, Instant now) {
        return resolve(index, costObject, claims, chain, now, true);
    }

    /**
     * @param isCostObjectAttested whether the cost object came from the claim, the key or the configured default; when it
     *                             came from a request header, a budget is reached only through a subject rule that
     *                             names the caller, never through a {@code TRUE} one
     */
    public List<BudgetInstance> resolve(CostObjectIndex index, String costObject, ExtractedClaims claims, List<String> chain, Instant now,
                                        boolean isCostObjectAttested) {
        if (claims == null) {
            return List.of();
        }
        return resolveForCaller(index, costObject, BudgetCaller.ofClaims(claims), chain, now, isCostObjectAttested);
    }

    /**
     * {@link #resolve(CostObjectIndex, String, ExtractedClaims, List, Instant, boolean)} for any caller, a key caller
     * included.
     */
    public List<BudgetInstance> resolveForCaller(CostObjectIndex index, String costObject, BudgetCaller caller, List<String> chain, Instant now,
                                        boolean isCostObjectAttested) {
        Map<BudgetInstance, Integer> positions = new HashMap<>();
        int earliest = Integer.MAX_VALUE;
        for (BudgetInstance instance : index.getInstances(costObject)) {
            if (instance.policy().getKind() != PolicyKind.BUDGET || isExpired(instance, now)
                    || !isSubjectMatched(instance, caller, isCostObjectAttested)) {
                continue;
            }
            // "*" covers the call at the model, the last name of the chain, like a budget naming the model: it ties with
            // such budgets by priority and yields to a budget naming an earlier name
            int position = instance.covered().isAll() ? chain.size() - 1 : instance.covered().indexOfFirstCovered(chain);
            if (position >= 0) {
                positions.put(instance, position);
                earliest = Math.min(earliest, position);
            }
        }
        int first = earliest;
        List<BudgetInstance> candidates = positions.entrySet().stream()
                .filter(entry -> entry.getValue() == first)
                .map(Map.Entry::getKey)
                .sorted(ORDER)
                .toList();
        meterAmbiguousPriority(candidates, costObject);
        return candidates;
    }

    /**
     * The standalone caps that count the call: those of its cost object and those of no cost object, whose subject
     * matches the caller, that have not expired and whose object covers the call along the chain. A cap only refuses, so
     * its subject is matched as attested, and a {@code TRUE} rule reaches every caller, a key included: the ceiling over
     * a cost object counts the calls of users and keys alike.
     *
     * @return the caps by id
     */
    public List<EffectiveCap> resolveStandaloneCaps(CostObjectIndex index, String costObject, BudgetCaller caller, List<String> chain,
                                                    Instant now) {
        return Stream.concat(index.getStandaloneCaps(costObject).stream(), index.getUnscopedCaps().stream())
                .filter(cap -> isEffective(cap, caller, chain, now))
                .sorted(Comparator.comparing(BudgetInstance::id))
                .map(cap -> new EffectiveCap(cap, resolveMatchedObject(cap, chain)))
                .toList();
    }

    /**
     * The caps attached to the budget that count the call, under the rules of {@link #resolveStandaloneCaps}.
     */
    public List<EffectiveCap> resolveAttachedCaps(CostObjectIndex index, BudgetInstance host, BudgetCaller caller, List<String> chain,
                                                  Instant now) {
        return index.getAttachedCaps(host.id()).stream()
                .filter(cap -> isEffective(cap, caller, chain, now))
                .sorted(Comparator.comparing(BudgetInstance::id))
                .map(cap -> new EffectiveCap(cap, resolveMatchedObject(cap, chain)))
                .toList();
    }

    /**
     * The standalone caps that reach the caller in the cost object, whatever the model, for reporting: those of the cost
     * object and those of none, whose subject matches the caller and that have not expired. Not metered.
     *
     * @return the caps by id
     */
    public List<BudgetInstance> listStandaloneCaps(CostObjectIndex index, String costObject, BudgetCaller caller, Instant now) {
        return Stream.concat(index.getStandaloneCaps(costObject).stream(), index.getUnscopedCaps().stream())
                .filter(cap -> isReaching(cap, caller, now))
                .sorted(Comparator.comparing(BudgetInstance::id))
                .toList();
    }

    /**
     * The caps attached to the budget that reach the caller, whatever the model, for reporting.
     *
     * @return the caps by id
     */
    public List<BudgetInstance> listAttachedCaps(CostObjectIndex index, BudgetInstance host, BudgetCaller caller, Instant now) {
        return index.getAttachedCaps(host.id()).stream()
                .filter(cap -> isReaching(cap, caller, now))
                .sorted(Comparator.comparing(BudgetInstance::id))
                .toList();
    }

    private boolean isEffective(BudgetInstance cap, BudgetCaller caller, List<String> chain, Instant now) {
        return isReaching(cap, caller, now) && isCovered(cap, chain);
    }

    private boolean isReaching(BudgetInstance cap, BudgetCaller caller, Instant now) {
        return cap.policy().getQuantity() == PolicyQuantity.COST && !isExpired(cap, now)
                && (isEveryone(cap) || isSubjectMatched(cap, caller, true));
    }

    private static boolean isEveryone(BudgetInstance cap) {
        return cap.subject() != null && cap.subject().stream().anyMatch(rule -> rule.getFunction() == PolicySubjectRule.Function.TRUE);
    }

    /**
     * Every cost budget that matches the caller whatever the model, for reporting. Not metered, as it is read
     * for reporting rather than for a call.
     *
     * @param claims claims of the root initiator, {@code null} for an API key caller, which no budget reaches
     * @return the budgets by cost object name and then in the order of {@link #resolve}
     */
    public List<BudgetInstance> resolveAll(CostObjectIndex index, ExtractedClaims claims, Instant now) {
        return index.getCostObjects().stream()
                .sorted()
                .flatMap(costObject -> resolveInCostObject(index, costObject, claims, now).stream())
                .toList();
    }

    /**
     * Every cost budget of one cost object that matches the caller whatever the model, in the order of
     * {@link #resolve}. Not metered, as it is read for reporting rather than for a call.
     *
     * @param claims claims of the root initiator, {@code null} for an API key caller, which no budget reaches
     */
    public List<BudgetInstance> resolveInCostObject(CostObjectIndex index, String costObject, ExtractedClaims claims, Instant now) {
        if (claims == null) {
            return List.of();
        }
        return resolveInCostObjectForCaller(index, costObject, BudgetCaller.ofClaims(claims), now);
    }

    /**
     * {@link #resolveInCostObject(CostObjectIndex, String, ExtractedClaims, Instant)} for any caller.
     */
    public List<BudgetInstance> resolveInCostObjectForCaller(CostObjectIndex index, String costObject, BudgetCaller caller, Instant now) {
        return index.getInstances(costObject).stream()
                .filter(instance -> instance.policy().getKind() == PolicyKind.BUDGET)
                .filter(instance -> instance.policy().getQuantity() == PolicyQuantity.COST)
                .filter(instance -> !isExpired(instance, now))
                .filter(instance -> isSubjectMatched(instance, caller, true))
                .sorted(ORDER)
                .toList();
    }

    /**
     * The cost budget of the cost object with that id when the caller holds it: unexpired, and its subject matches the
     * caller, under the attestation rule of {@link #resolve}. Whatever the call, so a held budget that does not cover it
     * is told apart from one the caller does not hold.
     *
     * @return null when there is no such budget, it has expired, or its subject does not match the caller
     */
    @Nullable
    public BudgetInstance findHeld(CostObjectIndex index, String costObject, String instanceId, ExtractedClaims claims, Instant now,
                                   boolean isCostObjectAttested) {
        return findHeldByCaller(index, costObject, instanceId, BudgetCaller.ofClaims(claims), now, isCostObjectAttested);
    }

    /**
     * {@link #findHeld(CostObjectIndex, String, String, ExtractedClaims, Instant, boolean)} for any caller.
     */
    @Nullable
    public BudgetInstance findHeldByCaller(CostObjectIndex index, String costObject, String instanceId, BudgetCaller caller, Instant now,
                                   boolean isCostObjectAttested) {
        return index.getInstances(costObject).stream()
                .filter(instance -> instance.id().equals(instanceId))
                .filter(instance -> instance.policy().getKind() == PolicyKind.BUDGET)
                .filter(instance -> instance.policy().getQuantity() == PolicyQuantity.COST)
                .filter(instance -> !isExpired(instance, now))
                .filter(instance -> isSubjectMatched(instance, caller, isCostObjectAttested))
                .findFirst()
                .orElse(null);
    }

    /**
     * The name of the chain that covers the call for the budget, the slice of a budget kept per object: the first name
     * the budget's object set contains, or the model, the last name, for {@code "*"}. The budget must cover the call.
     */
    public String resolveMatchedObject(BudgetInstance instance, List<String> chain) {
        return instance.covered().isAll() ? chain.get(chain.size() - 1) : chain.get(instance.covered().indexOfFirstCovered(chain));
    }

    /**
     * The package the budget covers the call by: the first, by name, of the budget's {@code @<package>} terms that holds the
     * matched object. Null for {@code "*"}, when the object lists the matched object by name, and when no package holds it.
     * The budget must cover the call.
     */
    @Nullable
    String resolveLimitPackage(BudgetInstance instance, List<String> chain, Map<String, PolicyPackage> packagesByName) {
        PolicyObjectSet object = instance.policy().getObject();
        if (object.isAll()) {
            return null;
        }
        String matched = resolveMatchedObject(instance, chain);
        if (object.contains(matched)) {
            return null;
        }
        return object.packageNames().stream()
                .sorted()
                .filter(name -> {
                    PolicyPackage policyPackage = packagesByName.get(name);
                    return policyPackage != null && policyPackage.getDeployments() != null && policyPackage.getDeployments().contains(matched);
                })
                .findFirst()
                .orElse(null);
    }

    /**
     * Whether the budget covers any name of the call's coverage chain.
     */
    public boolean isCovered(BudgetInstance instance, List<String> chain) {
        return instance.covered().isAll() || instance.covered().indexOfFirstCovered(chain) >= 0;
    }

    public boolean isExpired(BudgetInstance instance, Instant now) {
        if (instance.assignment() == null || instance.assignment().getExpiresAt() == null) {
            return false;
        }
        return !OffsetDateTime.parse(instance.assignment().getExpiresAt()).toInstant().isAfter(now);
    }

    /**
     * A JWT caller is never reached by a rule on {@code key}. A key caller is reached only by rules on {@code key},
     * matched on its key id, and on {@code roles}, matched on the key's roles.
     */
    private boolean isSubjectMatched(BudgetInstance instance, BudgetCaller caller, boolean isCostObjectAttested) {
        List<PolicySubjectRule> subject = instance.subject();
        if (subject == null) {
            return false;
        }
        List<Rule> rules = subject.stream()
                .filter(rule -> caller.isKey() ? isKeyCallerSource(rule.getSource()) : !PolicyAssignmentValidator.KEY_SOURCE.equals(rule.getSource()))
                // a TRUE rule says "everyone on this cost object", which only an attested cost object proves
                .filter(rule -> isCostObjectAttested || rule.getFunction() != PolicySubjectRule.Function.TRUE)
                .map(EffectiveBudgets::toRule)
                .toList();
        // RuleMatcher matches everybody on no rules: only an empty subject on an attested cost object means that for a
        // JWT caller; otherwise the rules that named the caller were all left out
        if (rules.isEmpty() && (caller.isKey() || !isCostObjectAttested || !subject.isEmpty())) {
            return false;
        }
        if (caller.isKey()) {
            ObjectNode keyClaims = ProxyUtil.MAPPER.createObjectNode().put(PolicyAssignmentValidator.KEY_SOURCE, caller.keyId());
            return RuleMatcher.match(caller.keyRoles(), null, keyClaims, rules);
        }
        ExtractedClaims claims = caller.claims();
        return RuleMatcher.match(claims.userRoles(), claims.userEmail(), claims.userClaims(), rules);
    }

    private static boolean isKeyCallerSource(String source) {
        return PolicyAssignmentValidator.KEY_SOURCE.equals(source) || PolicyAssignmentValidator.ROLES_SOURCE.equals(source);
    }

    private Rule toRule(PolicySubjectRule subjectRule) {
        Rule rule = new Rule();
        rule.setSource(subjectRule.getSource());
        rule.setFunction(Rule.Function.valueOf(subjectRule.getFunction().name()));
        rule.setTargets(subjectRule.getTargets());
        return rule;
    }

    private void meterAmbiguousPriority(List<BudgetInstance> candidates, String costObject) {
        Map<Integer, Set<String>> policyPathsByPriority = new HashMap<>();
        for (BudgetInstance instance : candidates) {
            Integer priority = instance.policy().getPriority();
            if (priority != null) {
                policyPathsByPriority.computeIfAbsent(priority, key -> new HashSet<>()).add(instance.policyPath());
            }
        }
        policyPathsByPriority.forEach((priority, policyPaths) -> {
            if (policyPaths.size() > 1) {
                log.warn("Budgets of different policies share a priority: costObject={}, priority={}, policies={}",
                        costObject, priority, policyPaths);
                AMBIGUOUS_PRIORITY.increment();
            }
        });
    }
}
