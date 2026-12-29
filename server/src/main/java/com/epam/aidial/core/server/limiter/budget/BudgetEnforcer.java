package com.epam.aidial.core.server.limiter.budget;

import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.Key;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.RateLimitSchedule;
import com.epam.aidial.core.config.RoleBasedEntity;
import com.epam.aidial.core.config.SpendingLimitMode;
import com.epam.aidial.core.config.SpendingLimits;
import com.epam.aidial.core.config.policy.BudgetInstance;
import com.epam.aidial.core.config.policy.CostObjectIndex;
import com.epam.aidial.core.config.policy.PolicyAmounts;
import com.epam.aidial.core.config.policy.PolicyAssignmentValidator;
import com.epam.aidial.core.config.policy.PolicyPackage;
import com.epam.aidial.core.config.policy.PolicyQuantity;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.BudgetStats;
import com.epam.aidial.core.server.data.CostItemLimitStats;
import com.epam.aidial.core.server.data.UserBudgets;
import com.epam.aidial.core.server.limiter.CalendarPeriod;
import com.epam.aidial.core.server.limiter.RateLimitResult;
import com.epam.aidial.core.server.limiter.SpendCap;
import com.epam.aidial.core.server.limiter.SpendCaps;
import com.epam.aidial.core.server.limiter.SpendReadException;
import com.epam.aidial.core.server.limiter.SpendingRefusal;
import com.epam.aidial.core.server.security.ExtractedClaims;
import com.epam.aidial.core.server.util.ModelCostCalculator;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import io.micrometer.core.instrument.Metrics;
import io.vertx.core.Future;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;

/**
 * Checks a call against the budgets that can pay for it and remembers the one that does.
 */
@Slf4j
@RequiredArgsConstructor
public class BudgetEnforcer {

    private final BudgetCounterStore store;
    private final DefaultBudgetService defaultBudgets;
    private final AsyncTaskExecutor taskExecutor;

    /**
     * The effective cost object of the root caller: the one its budget headers named, its claim, or the configured
     * default when the call carries none.
     */
    public static String resolveCostObject(ProxyContext context) {
        return CostObject.resolve(context.getHeaderCostObject(), context.getUserProject(), context.getKey(),
                () -> context.getConfig().getSpendingLimits()).id();
    }

    /**
     * Whether budgets check the call when they are on: a JWT caller's call to a model, or, in {@code shadow} and
     * {@code enforce}, the call to a model of a chain an API key with an id started. A call to anything else is not
     * checked against budgets: the models it calls are.
     */
    public static boolean isApplicable(ProxyContext context, RoleBasedEntity entity) {
        return entity instanceof Model && (context.getExtractedClaims() != null || isKeyCaller(context));
    }

    /**
     * Whether the chain was started by an API key that budgets can reach: one with an id, while spending limits are on.
     */
    private static boolean isKeyCaller(ProxyContext context) {
        return context.getExtractedClaims() == null && context.getKeyId() != null
                && context.getConfig().getSpendingLimits().getMode() != SpendingLimitMode.OFF;
    }

    public static boolean isEnforced(ProxyContext context, RoleBasedEntity entity) {
        return isRoleCostLimitSkipped(context) && isApplicable(context, entity);
    }

    /**
     * Whether the legacy role cost limit is off for the call: in {@code enforce} mode, for a JWT caller or a chain an
     * API key with an id started, whatever the deployment.
     */
    public static boolean isRoleCostLimitSkipped(ProxyContext context) {
        return context.getConfig().getSpendingLimits().getMode() == SpendingLimitMode.ENFORCE
                && (context.getExtractedClaims() != null || isKeyCaller(context));
    }

    /**
     * The check of a call budgets cover, before any budget counter is read: the mode only in {@code off}, the mode
     * and the cost object without an outcome otherwise.
     */
    public static BudgetCheck startCheck(ProxyContext context) {
        SpendingLimits settings = context.getConfig().getSpendingLimits();
        return settings.getMode() == SpendingLimitMode.OFF
                ? BudgetCheck.OFF : BudgetCheck.started(settings.getMode(), resolveCostObject(context));
    }

    /**
     * Picks the first candidate with every configured window below its limit and stores it on the context.
     * The result is a rejection only in {@code enforce} mode; in {@code shadow} it is logged and metered.
     */
    public Future<RateLimitResult> check(ProxyContext context, Model model, long timestamp, RateLimitSchedule schedule) {
        return checkBudgets(context, model, timestamp, schedule, false);
    }

    /**
     * The {@code enforce} check of a route that reports spend caps to its client. It picks and stores the payer as
     * {@link #check} does. The result carries the caps of the payer, whichever budget the ladder resolved. When the
     * payer, or every budget of the walk, is used up, it carries the cap of the one that can pay again first. A failed
     * load fails with {@link SpendReadException} only when a candidate caps the caller.
     */
    public Future<RateLimitResult> checkWithSpendCaps(ProxyContext context, Model model, long timestamp, RateLimitSchedule schedule) {
        return checkBudgets(context, model, timestamp, schedule, true);
    }

    /**
     * The resolution ladder: the indicated budget, else the caller's default budget when it is on the effective cost
     * object, else the priority walk when {@code autoBudgetSelection} allows it. A declared payer is the only candidate.
     * A call to an unpriced model reads no cap or counter: the first candidate pays it.
     */
    private Future<RateLimitResult> checkBudgets(ProxyContext context, Model model, long timestamp, RateLimitSchedule schedule,
                                                 boolean isWithSpendCaps) {
        SpendingLimits settings = context.getConfig().getSpendingLimits();
        BudgetCaller caller = resolveCaller(context);
        Key boundKey = caller.isKey() ? resolveBoundKey(context) : null;
        String costObject = boundKey != null ? boundKey.getBudget().getCostObject() : resolveCostObject(context);
        // without an outcome until the counters are read, so a failed read leaves the row without one
        BudgetCheck started = BudgetCheck.started(settings.getMode(), costObject);
        context.setBudgetCheck(started);
        List<String> chain = resolveCoverageChain(context);
        // read with the chain, before a counter is loaded, so the package is looked up in the packages the check started with
        Map<String, PolicyPackage> packages = context.getConfig().getPackages();
        boolean isUnpriced = ModelCostCalculator.isUnpriced(model);
        List<EffectiveCap> standaloneCaps = isUnpriced ? List.of() : EffectiveBudgets.resolveStandaloneCaps(context.getConfig().getCostObjectIndex(),
                costObject, caller, chain, Instant.ofEpochMilli(timestamp));
        return checkStandaloneCaps(standaloneCaps, caller.resolveSubjectId(), timestamp, schedule, isWithSpendCaps).compose(capRefusal -> {
            if (capRefusal != null) {
                RateLimitResult refused = reject(settings, SpendingRefusal.CAP_EXHAUSTED, caller.resolveLogName(), costObject, model,
                        capRefusal.result());
                if (refused.status() != HttpStatus.OK) {
                    context.setBudgetCheck(started.exhausted(resolveLimitPackage(packages, chain, capRefusal.cap())));
                    return Future.succeededFuture(refused);
                }
            }
            Future<Candidates> resolved;
            if (caller.isKey()) {
                resolved = Future.succeededFuture(boundKey != null
                        ? resolveBound(context, caller, boundKey, timestamp)
                        : resolveUnboundKey(context, caller, model, costObject, timestamp));
            } else if (context.getBudgetIndication() != null) {
                resolved = Future.succeededFuture(resolveIndicated(context, costObject, timestamp));
            } else {
                resolved = taskExecutor.submit(() -> defaultBudgets.findDefault(context))
                        .map(defaultBudget -> resolveUnindicated(context, model, costObject, defaultBudget, timestamp));
            }
            return resolved.compose(candidates -> {
                if (candidates.refusal() != null) {
                    context.setBudgetCheck(started.noBudget());
                    return Future.succeededFuture(rejectForbidden(settings, candidates.refusal(), candidates.message(), caller, costObject, model,
                            isWithSpendCaps));
                }
                if (isUnpriced) {
                    return Future.succeededFuture(payWithFirst(context, caller, candidates.budgets(), chain, packages, costObject, started,
                            isWithSpendCaps));
                }
                return pickAndReport(context, caller, model, candidates.budgets(), standaloneCaps, costObject, started, timestamp, schedule,
                        isWithSpendCaps);
            });
        });
    }

    /**
     * Reads every effective standalone cap before the payer is resolved.
     *
     * @return the refusal, with the cap that decided it, when a cap has no room in a window, else {@code null}
     */
    private Future<CapRefusal> checkStandaloneCaps(List<EffectiveCap> caps, String userId, long timestamp, RateLimitSchedule schedule,
                                                   boolean isWithSpendCaps) {
        if (caps.isEmpty()) {
            return Future.succeededFuture(null);
        }
        return loadCaps(caps, userId, timestamp, schedule)
                .<CapRefusal>map(usages -> {
                    long resetAt = 0;
                    SpendCap reported = null;
                    BudgetInstance decider = null;
                    for (int i = 0; i < caps.size(); i++) {
                        long capResetAt = dryResetAt(caps.get(i).cap(), usages.get(i));
                        // every dry cap must reset before the call can pass, so the one that resets last is the one to report
                        if (capResetAt > resetAt) {
                            resetAt = capResetAt;
                            reported = toSpendCaps(caps.get(i).cap(), usages.get(i)).reported();
                            decider = caps.get(i).cap();
                        }
                    }
                    if (resetAt == 0) {
                        return null;
                    }
                    long retryAfter = Math.max(1, Math.ceilDiv(resetAt - timestamp, 1000L));
                    SpendingRefusal refusal = SpendingRefusal.CAP_EXHAUSTED;
                    RateLimitResult exhausted = new RateLimitResult(refusal.status(), "Spending cap reached",
                            isWithSpendCaps ? null : "You've reached a spending cap", retryAfter, null, null, false, refusal);
                    return new CapRefusal(isWithSpendCaps
                            ? exhausted.withSpendCaps(reported == null ? SpendCaps.EMPTY : new SpendCaps(List.of(reported), reported)) : exhausted,
                            decider);
                })
                .recover(error -> Future.failedFuture(isWithSpendCaps && caps.stream().anyMatch(cap -> hasLimitedWindow(cap.cap()))
                        ? new SpendReadException(error) : error));
    }

    private Future<List<BudgetUsage>> loadCaps(List<EffectiveCap> caps, String userId, long timestamp, RateLimitSchedule schedule) {
        List<Future<BudgetUsage>> loads = caps.stream()
                .map(cap -> store.loadCap(cap.cap(), userId, cap.object(), timestamp, schedule))
                .toList();
        return Future.all(loads).map(all -> loads.stream().map(Future::result).toList());
    }

    private static BudgetCaller resolveCaller(ProxyContext context) {
        ExtractedClaims claims = context.getExtractedClaims();
        return claims != null ? BudgetCaller.ofClaims(claims) : BudgetCaller.ofKey(context.getKeyId(), context.getUserRoles());
    }

    /**
     * The chain's key as the current config has it, when it is bound: a per-request key carries the root key as it was,
     * so a rebind or a withdrawal reaches the next call of a running chain.
     *
     * @return null when the key is gone or bound to nothing
     */
    @Nullable
    private static Key resolveBoundKey(ProxyContext context) {
        String keyId = context.getKeyId();
        Map<String, Key> keys = context.getConfig().getKeys();
        Key key = keys.get(keyId);
        if (key == null) {
            // a file key is under its secret
            key = keys.values().stream().filter(candidate -> keyId.equals(candidate.getId())).findFirst().orElse(null);
        }
        return key != null && CostObjectIndex.resolveKeyInstanceId(key) != null ? key : null;
    }

    /**
     * The bound budget is the key's payer, exclusively, as an indication is a JWT caller's. A binding the index holds no
     * instance of, as its policy is gone or can no longer be bound, is withdrawn.
     */
    private static Candidates resolveBound(ProxyContext context, BudgetCaller caller, Key boundKey, long timestamp) {
        String instanceId = CostObjectIndex.resolveKeyInstanceId(boundKey);
        BudgetInstance held = EffectiveBudgets.findHeldByCaller(context.getConfig().getCostObjectIndex(), boundKey.getBudget().getCostObject(),
                instanceId, caller, Instant.ofEpochMilli(timestamp), true);
        if (held == null) {
            return Candidates.refused(SpendingRefusal.NO_BUDGET, "Budget " + instanceId + " bound to this key is withdrawn");
        }
        List<String> chain = resolveCoverageChain(context);
        if (!EffectiveBudgets.isCovered(held, chain)) {
            return Candidates.refused(SpendingRefusal.BUDGET_NOT_APPLICABLE, "Budget " + instanceId + " does not cover " + chain.get(0));
        }
        return new Candidates(List.of(held), null, null);
    }

    /**
     * An unbound key, which only {@code shadow} admits, is walked over its project with the rules that can reach a key.
     */
    private static Candidates resolveUnboundKey(ProxyContext context, BudgetCaller caller, Model model, String costObject, long timestamp) {
        List<BudgetInstance> candidates = EffectiveBudgets
                .resolveForCaller(context.getConfig().getCostObjectIndex(), costObject, caller, resolveCoverageChain(context),
                        Instant.ofEpochMilli(timestamp), true)
                .stream()
                .filter(instance -> instance.policy().getQuantity() == PolicyQuantity.COST)
                .toList();
        if (candidates.isEmpty()) {
            return Candidates.refused(SpendingRefusal.NO_BUDGET, "No DIAL spend limit is assigned for " + model.getName() + " in project "
                    + costObject + ". Ask your DIAL admin to assign one.");
        }
        return new Candidates(candidates, null, null);
    }

    private Future<RateLimitResult> pickAndReport(ProxyContext context, BudgetCaller caller, Model model, List<BudgetInstance> candidates,
                                                  List<EffectiveCap> standaloneCaps, String costObject, BudgetCheck started, long timestamp,
                                                  RateLimitSchedule schedule, boolean isWithSpendCaps) {
        SpendingLimits settings = context.getConfig().getSpendingLimits();
        List<String> chain = resolveCoverageChain(context);
        Map<String, PolicyPackage> packages = context.getConfig().getPackages();
        Future<Outcome> picked = pickPayer(context, caller, candidates, standaloneCaps, chain, costObject,
                caller.resolveSubjectId(), timestamp, schedule);
        if (isWithSpendCaps) {
            picked = picked.recover(error -> Future.failedFuture(candidates.stream().anyMatch(BudgetEnforcer::hasLimitedWindow)
                    ? new SpendReadException(error) : error));
        }
        return picked.map(outcome -> {
            if (outcome.payer != null) {
                context.setBudgetCheck(started.paidBy(outcome.payer, resolveLimitPackage(packages, chain, outcome.payer.instance())));
                if (!isWithSpendCaps) {
                    return RateLimitResult.SUCCESS;
                }
                return RateLimitResult.SUCCESS.withSpendCaps(toSpendCaps(outcome.payer.instance(), outcome.payerUsage));
            }
            String packageName = resolveLimitPackage(packages, chain, outcome.decider);
            context.setBudgetCheck(started.exhausted(packageName));
            // with spend caps there is no display message: a client builds it from the cap's period
            RateLimitResult exhausted = buildExhaustedResult(costObject, isWithSpendCaps ? null : "You've exceeded your budget",
                    outcome, timestamp);
            if (isWithSpendCaps) {
                exhausted = exhausted.withSpendCaps(outcome.earliestCap == null
                        ? SpendCaps.EMPTY : new SpendCaps(List.of(outcome.earliestCap), outcome.earliestCap));
            }
            return reject(settings, SpendingRefusal.BUDGET_EXHAUSTED, caller.resolveLogName(), costObject, model, exhausted);
        });
    }

    /**
     * The first candidate pays a call that can cost nothing, whether it has room or not, and no counter is read for it.
     */
    private static RateLimitResult payWithFirst(ProxyContext context, BudgetCaller caller, List<BudgetInstance> candidates, List<String> chain,
                                                Map<String, PolicyPackage> packages, String costObject, BudgetCheck started,
                                                boolean isWithSpendCaps) {
        BudgetInstance first = candidates.get(0);
        BudgetPayer payer = new BudgetPayer(costObject, first, caller.resolveSubjectId(), EffectiveBudgets.resolveMatchedObject(first, chain));
        context.setBudgetCheck(started.paidBy(payer, resolveLimitPackage(packages, chain, first)));
        return isWithSpendCaps ? RateLimitResult.SUCCESS.withSpendCaps(SpendCaps.EMPTY) : RateLimitResult.SUCCESS;
    }

    /**
     * The indicated budget is the payer, exclusively: one the caller does not hold, or one that does not cover the call,
     * refuses it. Its cost object is the effective one: the root request refused any other with 400.
     */
    private static Candidates resolveIndicated(ProxyContext context, String costObject, long timestamp) {
        String indication = context.getBudgetIndication();
        BudgetInstance held = EffectiveBudgets.findHeld(context.getConfig().getCostObjectIndex(), costObject, indication,
                context.getExtractedClaims(), Instant.ofEpochMilli(timestamp), context.getHeaderCostObject() == null);
        if (held == null) {
            // the same whether it does not exist, is someone else's or has expired, so it tells nothing about other budgets
            return Candidates.refused(SpendingRefusal.NO_BUDGET, "Budget " + indication + " is not available to you");
        }
        List<String> chain = resolveCoverageChain(context);
        if (!EffectiveBudgets.isCovered(held, chain)) {
            return Candidates.refused(SpendingRefusal.BUDGET_NOT_APPLICABLE, "Budget " + indication + " does not cover " + chain.get(0));
        }
        return new Candidates(List.of(held), null, null);
    }

    /**
     * @param defaultBudget the caller's default budget while they hold it in any cost object, null when none is set
     */
    private static Candidates resolveUnindicated(ProxyContext context, Model model, String costObject, @Nullable BudgetInstance defaultBudget,
                                                 long timestamp) {
        boolean isAttested = context.getHeaderCostObject() == null;
        Instant now = Instant.ofEpochMilli(timestamp);
        List<String> chain = resolveCoverageChain(context);
        // a default on another cost object is not in effect: a standing preference, not a declaration of this call
        if (defaultBudget != null && defaultBudget.id().startsWith(costObject + "/")) {
            BudgetInstance held = EffectiveBudgets.findHeld(context.getConfig().getCostObjectIndex(), costObject, defaultBudget.id(),
                    context.getExtractedClaims(), now, isAttested);
            if (held != null) {
                if (!EffectiveBudgets.isCovered(held, chain)) {
                    return Candidates.refused(SpendingRefusal.DEFAULT_BUDGET_NOT_APPLICABLE, "Your default budget " + held.id()
                            + " does not cover " + chain.get(0) + ". Indicate a budget with the " + Proxy.HEADER_DIAL_BUDGET + " header.");
                }
                return new Candidates(List.of(held), null, null);
            }
        }
        if (!context.getConfig().getSpendingLimits().isAutoBudgetSelection()) {
            return Candidates.refused(SpendingRefusal.NO_BUDGET, "No budget is indicated for " + model.getName() + ". Indicate a budget with the "
                    + Proxy.HEADER_DIAL_BUDGET + " header or set a default budget.");
        }
        List<BudgetInstance> candidates = resolveCandidates(context, costObject, chain, now, isAttested);
        if (candidates.isEmpty()) {
            // a user reads the message as it is, in Codex CLI and Claude Code; it keeps the model and the cost object for the admin
            return Candidates.refused(SpendingRefusal.NO_BUDGET, "No DIAL spend limit is assigned for " + model.getName() + " in project "
                    + costObject + ". Ask your DIAL admin to assign one.");
        }
        return new Candidates(candidates, null, null);
    }

    /**
     * The budgets that can pay, or why none can.
     *
     * @param refusal null when {@code budgets} has the candidates
     */
    private record Candidates(List<BudgetInstance> budgets, @Nullable SpendingRefusal refusal, @Nullable String message) {
        static Candidates refused(SpendingRefusal refusal, String message) {
            return new Candidates(List.of(), refusal, message);
        }
    }

    /**
     * Whether the read-only spend caps come from budgets: {@code enforce} mode, a JWT caller, and either no
     * deployment (the usage endpoint) or a model.
     */
    public static boolean isReadFromBudgets(ProxyContext context) {
        Deployment deployment = context.getDeployment();
        return context.getConfig().getSpendingLimits().getMode() == SpendingLimitMode.ENFORCE
                && (context.getExtractedClaims() != null || isKeyCaller(context))
                && (deployment == null || deployment instanceof Model);
    }

    /**
     * The caller's spend caps from their one budget in their cost object, read without checking or charging
     * anything. None when they have several budgets or none, and none without a read when the one budget has no
     * window small enough to cap.
     */
    public Future<SpendCaps> readSpendCaps(ProxyContext context, long timestamp, RateLimitSchedule schedule) {
        BudgetCaller caller = resolveCaller(context);
        String costObject;
        List<BudgetInstance> budgets;
        if (caller.isKey()) {
            // a key's one budget is its binding
            Key boundKey = resolveBoundKey(context);
            costObject = boundKey == null ? resolveCostObject(context) : boundKey.getBudget().getCostObject();
            BudgetInstance bound = boundKey == null ? null : EffectiveBudgets.findHeldByCaller(context.getConfig().getCostObjectIndex(),
                    costObject, CostObjectIndex.resolveKeyInstanceId(boundKey), caller, Instant.ofEpochMilli(timestamp), true);
            budgets = bound == null ? List.of() : List.of(bound);
        } else {
            costObject = resolveCostObject(context);
            budgets = EffectiveBudgets.resolveInCostObjectForCaller(context.getConfig().getCostObjectIndex(), costObject,
                    caller, Instant.ofEpochMilli(timestamp));
        }
        // a budget kept per object has no one slice to report without a call
        if (budgets.size() != 1 || budgets.get(0).isPerObject() || !hasLimitedWindow(budgets.get(0))) {
            return Future.succeededFuture(SpendCaps.EMPTY);
        }
        BudgetInstance budget = budgets.get(0);
        return store.load(costObject, budget, caller.resolveSubjectId(), null, timestamp, schedule).map(usage -> toSpendCaps(budget, usage));
    }

    private static List<BudgetInstance> resolveCandidates(ProxyContext context, String costObject, List<String> chain, Instant now,
                                                          boolean isAttested) {
        return EffectiveBudgets
                .resolve(context.getConfig().getCostObjectIndex(), costObject, context.getExtractedClaims(), chain, now, isAttested)
                .stream()
                .filter(instance -> instance.policy().getQuantity() == PolicyQuantity.COST)
                .toList();
    }

    /**
     * The names a budget can cover the call by: the model and, read back from the execution path, the names before it
     * up to the first application, interceptor or toolset, each of which starts a call of its own.
     */
    static List<String> resolveCoverageChain(ProxyContext context) {
        List<String> path = ApiKeyData.pathOf(context);
        Config config = context.getConfig();
        int head = path.size() - 1;
        while (head > 0 && !isChainBreak(config, path.get(head - 1))) {
            head--;
        }
        return List.copyOf(path.subList(head, path.size()));
    }

    private static boolean isChainBreak(Config config, String name) {
        return config.getApplications().containsKey(name) || config.getInterceptors().containsKey(name)
                || config.getToolsets().containsKey(name)
                || name.startsWith(ResourceTypes.APPLICATION.group() + "/") || name.startsWith(ResourceTypes.TOOL_SET.group() + "/");
    }

    /**
     * A 403 refusal: no budget can pay, or the declared payer does not cover the call. The message names only the
     * caller's own model, budget and cost object, so it tells nothing about other people's budgets.
     *
     * @param isWithSpendCaps the routes that report spend caps tell their client not to retry: only an admin adding
     *                        a budget, or the client indicating another, can make the call pass. They also answer the
     *                        refusal in their own way
     */
    private static RateLimitResult rejectForbidden(SpendingLimits settings, SpendingRefusal refusal, String message, BudgetCaller caller,
                                                   String costObject, Model model, boolean isWithSpendCaps) {
        // the Messages and Responses routes answer their client in their own way and keep a 429 inside Core, which
        // an alias pass and a router fall back on; every other route answers the refusal's own status
        HttpStatus status = isWithSpendCaps ? HttpStatus.TOO_MANY_REQUESTS : refusal.status();
        String displayMessage = refusal == SpendingRefusal.NO_BUDGET ? "You have no budget for this model" : message;
        return reject(settings, refusal, caller.resolveLogName(), costObject, model, new RateLimitResult(
                status, message, displayMessage, -1, null, null, isWithSpendCaps, refusal));
    }

    private static RateLimitResult buildExhaustedResult(String costObject, @Nullable String displayMessage, Outcome outcome, long timestamp) {
        // whole seconds rounded up, so a client never retries before the window has reset
        long retryAfter = Math.max(1, Math.ceilDiv(outcome.earliestResetAt - timestamp, 1000L));
        SpendingRefusal refusal = SpendingRefusal.BUDGET_EXHAUSTED;
        return new RateLimitResult(refusal.status(), "Budget exhausted for cost object " + costObject,
                displayMessage, retryAfter, null, null, false, refusal);
    }

    /**
     * The budgets to report to the caller, every matching one, with the spend so far, and the cost object the
     * caller's model calls are charged to. Blocks, so it is for a caller that is already on the task executor.
     */
    public BudgetReport collectStats(ProxyContext context, long timestamp, RateLimitSchedule schedule) {
        ExtractedClaims claims = context.getExtractedClaims();
        if (resolveReportedCostObject(context) == null) {
            return new BudgetReport(null, List.of());
        }
        List<BudgetStats> stats = new ArrayList<>();
        String subjectId = BudgetCaller.ofClaims(claims).resolveSubjectId();
        for (BudgetInstance instance : EffectiveBudgets
                .resolveAll(context.getConfig().getCostObjectIndex(), claims, Instant.ofEpochMilli(timestamp))) {
            String costObject = instance.id().substring(0, instance.id().indexOf('/'));
            if (instance.isPerObject()) {
                store.loadSlicesBlocking(costObject, instance, subjectId, instance.covered().names(), timestamp, schedule)
                        .forEach((object, usage) -> stats.add(toBudgetStats(costObject, instance, object, usage, schedule)));
            } else {
                stats.add(toBudgetStats(costObject, instance, null,
                        store.loadBlocking(costObject, instance, subjectId, null, timestamp, schedule), schedule));
            }
        }
        return new BudgetReport(resolveCostObject(context), stats);
    }

    /**
     * The cost object that {@code GET /v1/user/limits}, {@code /usage} and {@code /budgets} report: the root caller's
     * effective one, {@code null} when spending limits are off or the root caller is an API key.
     */
    private static String resolveReportedCostObject(ProxyContext context) {
        boolean isOff = context.getConfig().getSpendingLimits().getMode() == SpendingLimitMode.OFF;
        return isOff || context.getExtractedClaims() == null ? null : resolveCostObject(context);
    }

    /**
     * The budgets the caller can indicate: every budget instance they hold in any cost object, with the spend of the slice
     * they draw on and the caps that reach them, for {@code GET /v1/user/budgets}. A key caller holds its bound budget; a
     * per-request key reads as the caller that started the chain. Blocks, so it is for a caller that is already on the
     * task executor.
     */
    public UserBudgets listHeldBudgets(ProxyContext context, long timestamp, RateLimitSchedule schedule) {
        SpendingLimits settings = context.getConfig().getSpendingLimits();
        BudgetCaller caller = context.getExtractedClaims() != null || context.getKeyId() != null ? resolveCaller(context) : null;
        if (settings.getMode() == SpendingLimitMode.OFF || caller == null) {
            return new UserBudgets(settings.isAutoBudgetSelection(), settings.isBudgetMandatory(), null, resolveReportedCostObject(context),
                    List.of());
        }
        Instant now = Instant.ofEpochMilli(timestamp);
        CostObjectIndex index = context.getConfig().getCostObjectIndex();
        List<BudgetInstance> held = new ArrayList<>();
        if (caller.isKey()) {
            Key boundKey = resolveBoundKey(context);
            BudgetInstance bound = boundKey == null ? null : EffectiveBudgets.findHeldByCaller(index, boundKey.getBudget().getCostObject(),
                    CostObjectIndex.resolveKeyInstanceId(boundKey), caller, now, true);
            if (bound != null) {
                held.add(bound);
            }
        } else {
            index.getCostObjects().stream().sorted()
                    .forEach(costObject -> held.addAll(EffectiveBudgets.resolveInCostObjectForCaller(index, costObject, caller, now)));
        }
        // the default of a key, and of an application acting for a user, is not theirs to choose or to read
        BudgetInstance defaultBudget = caller.isKey() || context.getApiKeyData().getPerRequestKey() != null ? null
                : defaultBudgets.findDefault(context);
        String subjectId = caller.resolveSubjectId();
        List<UserBudgets.Budget> budgets = new ArrayList<>();
        for (BudgetInstance instance : held) {
            String costObject = instance.id().substring(0, instance.id().indexOf('/'));
            List<UserBudgets.Cap> caps = new ArrayList<>();
            EffectiveBudgets.listStandaloneCaps(index, costObject, caller, now)
                    .forEach(cap -> caps.add(toDiscoveredCap(cap, false, subjectId, timestamp, schedule)));
            EffectiveBudgets.listAttachedCaps(index, instance, caller, now)
                    .forEach(cap -> caps.add(toDiscoveredCap(cap, true, subjectId, timestamp, schedule)));
            UserBudgets.Budget budget = toDiscoveredBudget(costObject, instance, defaultBudget != null && defaultBudget.id().equals(instance.id()),
                    subjectId, caps, timestamp, schedule);
            budgets.add(budget);
        }
        return new UserBudgets(settings.isAutoBudgetSelection(), settings.isBudgetMandatory(),
                defaultBudget == null || held.stream().noneMatch(instance -> instance.id().equals(defaultBudget.id())) ? null : defaultBudget.id(),
                resolveReportedCostObject(context), budgets);
    }

    private UserBudgets.Budget toDiscoveredBudget(String costObject, BudgetInstance instance, boolean isDefault, String subjectId,
                                                  List<UserBudgets.Cap> caps, long timestamp, RateLimitSchedule schedule) {
        UserBudgets.Windows windows = null;
        List<UserBudgets.Slice> slices = null;
        if (instance.isPerObject()) {
            slices = new ArrayList<>();
            for (var entry : store.loadSlicesBlocking(costObject, instance, subjectId, instance.covered().names(), timestamp, schedule)
                    .entrySet()) {
                slices.add(new UserBudgets.Slice(entry.getKey(), toWindows(instance, entry.getValue(), schedule)));
            }
        } else {
            windows = toWindows(instance, store.loadBlocking(costObject, instance, subjectId, null, timestamp, schedule), schedule);
        }
        return new UserBudgets.Budget(instance.id(), instance.displayName(), costObject, instance.policyPath(),
                instance.policy().getPriority(), instance.packages(), isDefault,
                resolvePer(instance), windows, slices, caps);
    }

    private UserBudgets.Cap toDiscoveredCap(BudgetInstance cap, boolean isAttached, String subjectId, long timestamp, RateLimitSchedule schedule) {
        UserBudgets.Windows windows = null;
        List<UserBudgets.Slice> slices = null;
        if (cap.isPerObject()) {
            slices = new ArrayList<>();
            for (var entry : store.loadCapSlicesBlocking(cap, subjectId, cap.covered().names(), timestamp, schedule).entrySet()) {
                slices.add(new UserBudgets.Slice(entry.getKey(), toWindows(cap, entry.getValue(), schedule)));
            }
        } else {
            windows = toWindows(cap, store.loadCapBlocking(cap, subjectId, null, timestamp, schedule), schedule);
        }
        return new UserBudgets.Cap(cap.id(), cap.displayName(), isAttached, cap.packages(), resolvePer(cap), windows, slices);
    }

    private static UserBudgets.Windows toWindows(BudgetInstance instance, BudgetUsage usage, RateLimitSchedule schedule) {
        return new UserBudgets.Windows(toStats(instance.policy().getCost().getDay(), usage.day(), usage.dayResetsAt(), schedule),
                toStats(instance.policy().getCost().getMonth(), usage.month(), usage.monthResetsAt(), schedule));
    }

    /**
     * The policy's {@code per}, which a policy without one reads as {@code ["subject"]}.
     */
    private static List<String> resolvePer(BudgetInstance instance) {
        return instance.policy().getPer() == null ? List.of(PolicyAssignmentValidator.SUBJECT_PER) : instance.policy().getPer();
    }

    /**
     * @param slice the object of the slice of a budget kept per object, {@code null} for the other shapes
     */
    private static BudgetStats toBudgetStats(String costObject, BudgetInstance instance, @Nullable String slice, BudgetUsage usage,
                                             RateLimitSchedule schedule) {
        BudgetStats budget = new BudgetStats();
        budget.setCostObject(costObject);
        budget.setPolicy(instance.policyPath());
        budget.setDisplayName(instance.displayName());
        budget.setPriority(instance.policy().getPriority());
        budget.setObject(instance.policy().getObject());
        budget.setPackages(instance.packages());
        if (slice != null) {
            budget.setPer(instance.policy().getPer());
            budget.setSlice(slice);
        }
        budget.setDay(toStats(instance.policy().getCost().getDay(), usage.day(), usage.dayResetsAt(), schedule));
        budget.setMonth(toStats(instance.policy().getCost().getMonth(), usage.month(), usage.monthResetsAt(), schedule));
        return budget;
    }

    /**
     * @param costObject the caller's cost object, {@code null} when budgets do not apply to the caller
     */
    public record BudgetReport(@Nullable String costObject, List<BudgetStats> budgets) {
    }

    private static CostItemLimitStats toStats(@Nullable BigDecimal limit, BigDecimal used, long resetsAt, RateLimitSchedule schedule) {
        CostItemLimitStats stats = new CostItemLimitStats();
        stats.setTotal(limit != null ? limit : BigDecimal.valueOf(Long.MAX_VALUE));
        stats.setUsed(used);
        stats.setResetsAt(DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(
                Instant.ofEpochMilli(resetsAt).atZone(ZoneId.of(schedule.getTimezone()))));
        return stats;
    }

    /**
     * Raises a key's row for the model in its bound budget to at least the amounts, for the counter copy. Blocking.
     */
    public void raiseKeyRowBlocking(BudgetInstance instance, String keyId, String model, BigDecimal day, BigDecimal month, long timestamp,
                                    RateLimitSchedule schedule) {
        String costObject = instance.id().substring(0, instance.id().indexOf('/'));
        store.raiseBlocking(costObject, instance, BudgetCaller.ofKey(keyId, List.of()).resolveSubjectId(), model, day, month, timestamp, schedule);
    }

    /**
     * Adds the cost to the payer's row for the model, and to the row of every cap that was effective at the check, in full
     * even when it takes the budget or a cap over its limit.
     */
    public Future<Void> charge(BudgetPayer payer, String model, BigDecimal cost, long timestamp, RateLimitSchedule schedule) {
        List<Future<Void>> charges = new ArrayList<>();
        charges.add(store.charge(payer.costObject(), payer.instance(), payer.userId(), payer.object(), model, cost, timestamp, schedule));
        for (EffectiveCap cap : payer.caps()) {
            charges.add(store.chargeCap(cap.cap(), payer.userId(), cap.object(), cost, timestamp, schedule));
        }
        return Future.all(charges).mapEmpty();
    }

    /**
     * Loads the candidates in order until one can pay, so a later one is not read once an earlier one pays. A candidate
     * is read together with the caps attached to it.
     */
    private Future<Outcome> pickPayer(ProxyContext context, BudgetCaller caller, List<BudgetInstance> candidates, List<EffectiveCap> standaloneCaps,
                                      List<String> chain, String costObject, String userId, long timestamp, RateLimitSchedule schedule) {
        Future<Outcome> result = Future.succeededFuture(new Outcome(null, null, Long.MAX_VALUE, null, null));
        for (BudgetInstance instance : candidates) {
            result = result.compose(previous -> {
                if (previous.payer != null) {
                    return Future.succeededFuture(previous);
                }
                List<EffectiveCap> attached = EffectiveBudgets.resolveAttachedCaps(context.getConfig().getCostObjectIndex(), instance,
                        caller, chain, Instant.ofEpochMilli(timestamp));
                Future<BudgetUsage> usage = store.load(costObject, instance, userId, EffectiveBudgets.resolveMatchedObject(instance, chain),
                        timestamp, schedule);
                return usage.compose(budgetUsage -> (attached.isEmpty() ? Future.succeededFuture(List.<BudgetUsage>of())
                        : loadCaps(attached, userId, timestamp, schedule))
                        .map(capUsages -> next(previous, new Candidate(instance, budgetUsage, attached, capUsages), standaloneCaps, chain,
                                costObject, userId)));
            });
        }
        return result;
    }

    private record Candidate(BudgetInstance instance, BudgetUsage usage, List<EffectiveCap> caps, List<BudgetUsage> capUsages) {
    }

    /**
     * The outcome after one more candidate. A candidate is dry when its own windows or the windows of a cap attached to
     * it have no room; it pays again once every dry window has reset. {@code previous.earliestCap} is the reported cap of
     * the dry candidate that pays again first so far; a later candidate takes its place only when it resets strictly
     * earlier, so a tie keeps the earlier one.
     */
    private static Outcome next(Outcome previous, Candidate candidate, List<EffectiveCap> standaloneCaps, List<String> chain, String costObject,
                                String userId) {
        BudgetInstance instance = candidate.instance();
        long resetAt = dryResetAt(instance, candidate.usage());
        SpendCap reported = resetAt == 0 ? null : toSpendCaps(instance, candidate.usage()).reported();
        BudgetInstance decider = instance;
        for (int i = 0; i < candidate.caps().size(); i++) {
            BudgetInstance cap = candidate.caps().get(i).cap();
            long capResetAt = dryResetAt(cap, candidate.capUsages().get(i));
            if (capResetAt > resetAt) {
                resetAt = capResetAt;
                reported = toSpendCaps(cap, candidate.capUsages().get(i)).reported();
                decider = cap;
            }
        }
        if (resetAt == 0) {
            List<EffectiveCap> caps = new ArrayList<>(candidate.caps());
            caps.addAll(standaloneCaps);
            return new Outcome(new BudgetPayer(costObject, instance, userId, EffectiveBudgets.resolveMatchedObject(instance, chain), caps),
                    candidate.usage(), 0, null, null);
        }
        if (resetAt >= previous.earliestResetAt) {
            return previous;
        }
        return new Outcome(null, null, resetAt, reported, decider);
    }

    /**
     * When every window of the budget or cap that has no room has reset, 0 when it has room: the cap that
     * {@link SpendCaps} reports for it.
     */
    private static long dryResetAt(BudgetInstance instance, BudgetUsage usage) {
        boolean dayDry = isDry(usage.day(), instance.policy().getCost().getDay());
        boolean monthDry = isDry(usage.month(), instance.policy().getCost().getMonth());
        return Math.max(dayDry ? usage.dayResetsAt() : 0, monthDry ? usage.monthResetsAt() : 0);
    }

    /**
     * The budget's day and month amounts as spend caps; a window the policy does not set is left out.
     */
    static SpendCaps toSpendCaps(BudgetInstance instance, BudgetUsage usage) {
        PolicyAmounts cost = instance.policy().getCost();
        List<SpendCap> windows = new ArrayList<>(2);
        if (cost.getDay() != null) {
            windows.add(new SpendCap(CalendarPeriod.DAY, usage.day(), cost.getDay(), usage.dayResetsAt()));
        }
        if (cost.getMonth() != null) {
            windows.add(new SpendCap(CalendarPeriod.MONTH, usage.month(), cost.getMonth(), usage.monthResetsAt()));
        }
        return SpendCaps.of(windows);
    }

    /**
     * Whether the budget sets a window small enough to cap, by the same 2^53 rule as the role spend caps.
     */
    static boolean hasLimitedWindow(BudgetInstance instance) {
        PolicyAmounts cost = instance.policy().getCost();
        return (cost.getDay() != null && SpendCaps.isLimited(cost.getDay()))
                || (cost.getMonth() != null && SpendCaps.isLimited(cost.getMonth()));
    }

    private static boolean isDry(BigDecimal spent, @Nullable BigDecimal limit) {
        return limit != null && spent.compareTo(limit) >= 0;
    }

    /**
     * @param caller the user id, or the key id, that a {@code shadow} log line names
     */
    private static RateLimitResult reject(SpendingLimits settings, SpendingRefusal refusal, String caller, String costObject, Model model,
                                          RateLimitResult rejection) {
        Metrics.counter("dial_budget_rejections_total", "reason", refusal.code(), "mode", settings.getMode().toValue()).increment();
        if (settings.getMode() == SpendingLimitMode.ENFORCE) {
            return rejection;
        }
        log.info("Shadow budget check would reject: reason={}, user={}, costObject={}, model={}",
                refusal.code(), caller, costObject, model.getName());
        return RateLimitResult.SUCCESS;
    }

    /**
     * @param payerUsage  the payer's spend as loaded, null when no candidate pays
     * @param earliestCap the cap of the dry candidate that pays again first, null when a candidate pays or when the
     *                    dry candidate only has a window of 0, which is enforced but never reported
     * @param decider     the budget or cap of that candidate whose window sets the reset, null when a candidate pays
     */
    private record Outcome(@Nullable BudgetPayer payer, @Nullable BudgetUsage payerUsage, long earliestResetAt,
                           @Nullable SpendCap earliestCap, @Nullable BudgetInstance decider) {
    }

    /**
     * @param cap the dry cap that resets last: its window sets the {@code retry-after} of the refusal, and its package is the one the row names
     */
    private record CapRefusal(RateLimitResult result, BudgetInstance cap) {
    }

    @Nullable
    private static String resolveLimitPackage(Map<String, PolicyPackage> packages, List<String> chain, @Nullable BudgetInstance decider) {
        return decider == null ? null : EffectiveBudgets.resolveLimitPackage(decider, chain, packages);
    }
}
