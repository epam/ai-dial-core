package com.epam.aidial.core.server.limiter;

import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.CostLimit;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.Key;
import com.epam.aidial.core.config.Limit;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.RateLimitSchedule;
import com.epam.aidial.core.config.Role;
import com.epam.aidial.core.config.RoleBasedEntity;
import com.epam.aidial.core.config.SpendingLimitMode;
import com.epam.aidial.core.config.policy.BudgetInstance;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.config.ConfigStore;
import com.epam.aidial.core.server.data.CostItemLimitStats;
import com.epam.aidial.core.server.data.ItemLimitStats;
import com.epam.aidial.core.server.data.LimitStats;
import com.epam.aidial.core.server.data.UserBudgets;
import com.epam.aidial.core.server.data.UserLimitStats;
import com.epam.aidial.core.server.limiter.budget.BudgetCounterStore;
import com.epam.aidial.core.server.limiter.budget.BudgetEnforcer;
import com.epam.aidial.core.server.limiter.budget.BudgetPayer;
import com.epam.aidial.core.server.limiter.budget.DefaultBudgetService;
import com.epam.aidial.core.server.service.DeploymentService;
import com.epam.aidial.core.server.token.TokenUsage;
import com.epam.aidial.core.server.util.BucketBuilder;
import com.epam.aidial.core.server.util.ModelCostCalculator;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import com.epam.aidial.core.storage.tracing.BlockingCallTracer;
import com.epam.aidial.core.storage.util.EtagHeader;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.Future;
import io.vertx.core.buffer.Buffer;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.tuple.Pair;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import javax.annotation.Nullable;

@Slf4j
public class RateLimiter {

    private static final Limit DEFAULT_LIMIT = new Limit();
    private static final CostLimit DEFAULT_COST_LIMIT = new CostLimit();
    private static final String DEFAULT_USER_ROLE = "default";
    // a safe "definitely stale, skip reading" upper bound for a calendar month (31 days) plus
    // slack for a reset time near midnight in any configured zone; the authoritative correctness
    // check is FixedRateBucket/CostFixedRateBucket#reconcile on actual read of a candidate record
    private static final long WIDEST_WINDOW_MILLIS = Duration.ofDays(32).toMillis();

    private final AsyncTaskExecutor taskExecutor;

    private final ResourceService resourceService;

    private final ConfigStore configStore;

    private final BlockingCallTracer blockingCallTracer;

    private final BudgetEnforcer budgetEnforcer;

    public RateLimiter(AsyncTaskExecutor taskExecutor, ResourceService resourceService, ConfigStore configStore,
                       BlockingCallTracer blockingCallTracer) {
        this.taskExecutor = taskExecutor;
        this.resourceService = resourceService;
        this.configStore = configStore;
        this.blockingCallTracer = blockingCallTracer;
        this.budgetEnforcer = new BudgetEnforcer(new BudgetCounterStore(taskExecutor, resourceService), new DefaultBudgetService(resourceService),
                taskExecutor);
    }

    public Future<Void> increase(
            RoleBasedEntity roleBasedEntity, String bucket, TokenUsage usage, Buffer requestBody, Buffer responseBody,
            InterfaceType interfaceType, JsonNode liveUsageNode) {
        return increase(roleBasedEntity, bucket, usage, requestBody, responseBody, interfaceType, liveUsageNode, null);
    }

    /**
     * @param budgetPayer the budget picked by the pre-call check, charged with the call's cost besides the legacy records
     */
    public Future<Void> increase(
            RoleBasedEntity roleBasedEntity, String bucket, TokenUsage usage, Buffer requestBody, Buffer responseBody,
            InterfaceType interfaceType, JsonNode liveUsageNode, @Nullable BudgetPayer budgetPayer) {
        try {
            // skip checking limits if redis is not available
            if (resourceService == null) {
                return Future.succeededFuture();
            }

            RateLimitSchedule schedule = configStore.get().getRateLimitSchedule();
            BigDecimal cost = ModelCostCalculator.calculate(
                    roleBasedEntity, usage, requestBody, responseBody, interfaceType, liveUsageNode);
            Future<Void> costFuture;
            if (cost != null && cost.compareTo(BigDecimal.ZERO) > 0) {
                if (usage != null) {
                    usage.setCost(cost);
                    usage.setAggCost(cost);
                }

                costFuture = updateCostLimits(roleBasedEntity, bucket, cost, schedule);
                if (budgetPayer != null) {
                    costFuture = Future.all(costFuture, budgetEnforcer.charge(
                            budgetPayer, roleBasedEntity.getName(), cost, System.currentTimeMillis(), schedule)).mapEmpty();
                }
            } else {
                costFuture = Future.succeededFuture();
            }

            Future<Void> tokenFuture;
            if (usage == null || usage.getTotalTokens() <= 0) {
                tokenFuture = Future.succeededFuture();
            } else {
                String tokensPath = getPathToTokens(roleBasedEntity.getName());
                ResourceDescriptor tokenResourceDescription = getResourceDescription(bucket, tokensPath);
                tokenFuture = taskExecutor.submit(() -> updateTokenLimit(tokenResourceDescription, usage.getTotalTokens(), schedule));
            }

            // Wait for every update to complete
            return Future.all(tokenFuture, costFuture).mapEmpty();
        } catch (Throwable e) {
            return Future.failedFuture(e);
        }
    }

    /**
     * Records a deployment's aggregated cost - the sum rolled up from descendants it called in a
     * chain, as opposed to cost it reports directly itself. Written to its own record, entirely
     * apart from both the caller's global spend and the deployment's direct-cost record, so it can
     * never inflate what the caller is billed/capped on nor be conflated with unrelated direct
     * activity under the same deployment name.
     */
    public Future<Void> recordAggregatedCost(String deploymentName, String bucket, BigDecimal cost) {
        if (resourceService == null || cost == null || cost.compareTo(BigDecimal.ZERO) <= 0) {
            return Future.succeededFuture();
        }
        RateLimitSchedule schedule = configStore.get().getRateLimitSchedule();
        ResourceDescriptor descriptor = getResourceDescription(bucket, getPathToAggregatedCosts(deploymentName));
        return taskExecutor.submit(() -> updateCostLimit(descriptor, cost, schedule));
    }

    public Future<RateLimitResult> limit(ProxyContext context, RoleBasedEntity roleBasedEntity) {
        return checkLimits(context, roleBasedEntity, false, false);
    }

    /**
     * Checks the caller's token and request limits like {@link #limit(ProxyContext, RoleBasedEntity)}, but never the
     * account-wide cost limit. For a call that spends nothing itself, such as a toolset call over MCP: whatever it
     * spends is charged, and checked, by the request for a model that it makes.
     */
    public Future<RateLimitResult> limitWithoutCost(ProxyContext context, RoleBasedEntity roleBasedEntity) {
        return checkLimits(context, roleBasedEntity, false, true);
    }

    /**
     * Checks the caller's limits like {@link #limit(ProxyContext, RoleBasedEntity)}, and the result also carries the
     * caller's spend caps, whichever check rejects. A reached spend cap is checked first and wins over every other
     * limit. A failure to read the spend record fails the future with {@link SpendReadException}, unless a token or
     * request limit rejects the call, which then decides the result without caps. With enforced budgets, an
     * unreadable budget fails with {@link SpendReadException} only when a budget for the model caps the caller, and
     * with the unwrapped failure otherwise.
     */
    public Future<RateLimitResult> limitWithSpendCaps(ProxyContext context, RoleBasedEntity roleBasedEntity) {
        return checkLimits(context, roleBasedEntity, true, false);
    }

    private Future<RateLimitResult> checkLimits(ProxyContext context, RoleBasedEntity roleBasedEntity, boolean withSpendCaps,
                                                    boolean skipCostLimit) {
        try {
            // skip checking limits if redis is not available
            if (resourceService == null) {
                return Future.succeededFuture(RateLimitResult.SUCCESS);
            }
            boolean isBudgetApplicable = BudgetEnforcer.isApplicable(context, roleBasedEntity);
            if (isBudgetApplicable) {
                // before any check can refuse the call, so whichever check decides, the call names the mode and, in
                // shadow and enforce, its cost object
                context.setBudgetCheck(BudgetEnforcer.startCheck(context));
            }
            String name = roleBasedEntity.getName();
            Limit limit = getLimitByUser(context, roleBasedEntity);

            if (limit == null || !limit.isPositive()) {
                if (limit == null) {
                    log.warn("Limit is not found for {}", name);
                } else {
                    log.warn("Limit must be positive for {}", name);
                }
                return Future.succeededFuture(new RateLimitResult(HttpStatus.FORBIDDEN, "Access denied", "Access denied", -1));
            }

            boolean isEnforced = BudgetEnforcer.isEnforced(context, roleBasedEntity);
            if (withSpendCaps && isEnforced) {
                return checkBudgetsWithSpendCaps(context, (Model) roleBasedEntity, limit);
            }
            boolean isRoleCostLimitSkipped = skipCostLimit || BudgetEnforcer.isRoleCostLimitSkipped(context);
            // in shadow the budget is checked and its payer charged on every route, while the legacy cost limit,
            // and the spend caps read from it, still decide
            boolean isBudgetCheck = isBudgetApplicable && context.getConfig().getSpendingLimits().getMode() != SpendingLimitMode.OFF;
            Future<RateLimitResult> legacyResult = submitCheck(context, limit, roleBasedEntity, withSpendCaps, isRoleCostLimitSkipped);
            if (!isBudgetCheck) {
                return legacyResult;
            }
            return legacyResult.compose(result -> {
                if (result.status() != HttpStatus.OK) {
                    return Future.succeededFuture(result);
                }
                RateLimitSchedule schedule = context.getConfig().getRateLimitSchedule();
                return budgetEnforcer.check(context, (Model) roleBasedEntity, System.currentTimeMillis(), schedule)
                        // in shadow the budget never rejects, so the legacy result decides
                        .map(budgetResult -> budgetResult.status() != HttpStatus.OK ? budgetResult : result);
            });
        } catch (Throwable e) {
            return Future.failedFuture(e);
        }
    }

    /**
     * The {@code enforce} check of a route that reports spend caps. The budget comes first, so a used-up budget
     * wins over a token or request limit and their records are not touched. Then the token and request limits run,
     * and the role cost limit is skipped. A failed budget load decides only when no token or request limit rejects,
     * as an unreadable role record does; a failure of that check itself decides the answer.
     */
    private Future<RateLimitResult> checkBudgetsWithSpendCaps(ProxyContext context, Model model, Limit limit) {
        RateLimitSchedule schedule = context.getConfig().getRateLimitSchedule();
        return budgetEnforcer.checkWithSpendCaps(context, model, System.currentTimeMillis(), schedule).compose(
                budgetResult -> budgetResult.status() != HttpStatus.OK
                        ? Future.succeededFuture(budgetResult)
                        : submitCheck(context, limit, model, false, true).map(result -> result.withSpendCaps(budgetResult.spendCaps())),
                budgetError -> submitCheck(context, limit, model, false, true).compose(result -> result.status() != HttpStatus.OK
                        ? Future.succeededFuture(result)
                        : Future.failedFuture(budgetError)));
    }

    private Future<RateLimitResult> submitCheck(ProxyContext context, Limit limit, RoleBasedEntity roleBasedEntity,
                                                boolean withSpendCaps, boolean isCostCheckSkipped) {
        return taskExecutor.submit(() -> blockingCallTracer.trace("rate_limit.check", () -> {
            BlockingCallTracer.currentSpan().setAttribute("dial.deployment", roleBasedEntity.getName());
            RateLimitResult result = checkLimit(context, limit, roleBasedEntity, withSpendCaps, isCostCheckSkipped);
            BlockingCallTracer.currentSpan().setAttribute("dial.rate_limit.status", result.status().getCode());
            return result;
        }));
    }

    /**
     * Whether any cost window of the caller is enforced, the per-minute one and a cap of 0 included. Uses the same
     * unlimited threshold as {@link SpendCaps}, so a window too large to report is not a limit to fail closed on.
     * When budgets are enforced, the budget check raises {@link SpendReadException} only for a budget that caps the
     * caller, so it answers true.
     */
    public boolean hasCostLimit(ProxyContext context) {
        if (BudgetEnforcer.isEnforced(context, context.getDeployment())) {
            return true;
        }
        CostLimit costLimit = getCostLimitByUser(context);
        return Stream.of(costLimit.getMinute(), costLimit.getDay(), costLimit.getWeek(), costLimit.getMonth())
                .anyMatch(SpendCaps::isLimited);
    }

    /**
     * The caller's spend caps as the pre-request check sees them, read without checking or charging anything -
     * for a request whose limits are enforced by another one, such as the call a translator makes back to Core.
     */
    public Future<SpendCaps> readSpendCaps(ProxyContext context) {
        if (resourceService == null) {
            return Future.succeededFuture(SpendCaps.EMPTY);
        }
        try {
            RateLimitSchedule schedule = context.getConfig().getRateLimitSchedule();
            if (BudgetEnforcer.isReadFromBudgets(context)) {
                return budgetEnforcer.readSpendCaps(context, System.currentTimeMillis(), schedule);
            }
            CostLimit costLimit = getCostLimitByUser(context);
            return taskExecutor.submit(() -> blockingCallTracer.trace("rate_limit.read_spend",
                    () -> buildSpendCaps(loadCostRateLimit(context), costLimit, System.currentTimeMillis(), schedule)));
        } catch (Throwable e) {
            return Future.failedFuture(e);
        }
    }

    public Future<LimitStats> getLimitStats(RoleBasedEntity roleBasedEntity, ProxyContext context) {
        try {
            // skip checking limits if redis is not available
            if (resourceService == null) {
                return Future.succeededFuture();
            }
            Limit limit = getLimitByUser(context, roleBasedEntity);
            return taskExecutor.submit(() -> getLimitStats(context, limit, roleBasedEntity.getName()));
        } catch (Throwable e) {
            return Future.failedFuture(e);
        }
    }

    private LimitStats getLimitStats(ProxyContext context, Limit limit, String name) {
        CostLimit costLimit = getCostLimitByUser(context);
        RateLimitSchedule schedule = context.getConfig().getRateLimitSchedule();
        long timestamp = System.currentTimeMillis();
        LimitStats limitStats = create(limit, costLimit, timestamp, schedule);
        collectTokenLimitStats(context, limitStats, timestamp, name, schedule);
        collectRequestLimitStats(context, limitStats, timestamp, name, schedule);
        collectCostLimitStats(context, limitStats, timestamp, schedule);
        return limitStats;
    }

    /**
     * Reports a single deployment's own attributed usage - unlike {@link #getLimitStats}, whose
     * {@code *CostStats} are the caller's account-wide budget/spend, this deployment's token/request
     * stats are capped by its real {@link Limit} and its cost stats are the deployment's own direct +
     * aggregated spend against the unlimited sentinel, since no per-deployment cost cap exists.
     */
    public Future<LimitStats> getDeploymentUsage(RoleBasedEntity roleBasedEntity, ProxyContext context) {
        try {
            // skip checking limits if redis is not available
            if (resourceService == null) {
                return Future.succeededFuture();
            }
            Limit limit = getLimitByUser(context, roleBasedEntity);
            return taskExecutor.submit(() -> collectDeploymentUsage(context, limit, roleBasedEntity.getName()));
        } catch (Throwable e) {
            return Future.failedFuture(e);
        }
    }

    private LimitStats collectDeploymentUsage(ProxyContext context, Limit limit, String name) {
        String bucketLocation = BucketBuilder.buildInitiatorBucket(context);
        RateLimitSchedule schedule = context.getConfig().getRateLimitSchedule();
        long timestamp = System.currentTimeMillis();
        Map<String, StatsTarget> targetsByRecordPath = new HashMap<>();
        LimitStats limitStats = buildDeploymentLimitStats(bucketLocation, limit, name, timestamp, schedule, targetsByRecordPath);
        List<Pair<ResourceItemMetadata, String>> records = loadLimitRecords(bucketLocation, targetsByRecordPath.keySet());
        for (Pair<ResourceItemMetadata, String> loaded : records) {
            String path = loaded.getKey().getDescriptor().getAbsoluteFilePath();
            StatsTarget target = targetsByRecordPath.get(path);
            target.type().collect(loaded.getValue(), target.stats(), timestamp, schedule);
        }
        return limitStats;
    }

    /**
     * Builds a single deployment's {@link LimitStats} and wires its token/request/cost record paths into
     * {@code targetsByRecordPath}, so both {@link #collectUserStats} (many deployments, one listing) and
     * {@link #collectDeploymentUsage} (one deployment) assemble the same per-deployment shape.
     */
    private LimitStats buildDeploymentLimitStats(
            String bucketLocation, Limit limit, String name, long timestamp,
            RateLimitSchedule schedule, Map<String, StatsTarget> targetsByRecordPath) {
        // DEFAULT_COST_LIMIT leaves every cost window at the unlimited sentinel: an entry reports the
        // deployment's attributed spend, and only the global budget can cap it
        LimitStats limitStats = create(limit, DEFAULT_COST_LIMIT, timestamp, schedule);
        targetsByRecordPath.put(getLimitAbsolutePath(bucketLocation, getPathToTokens(name)),
                new StatsTarget(limitStats, LimitType.TOKENS));
        targetsByRecordPath.put(getLimitAbsolutePath(bucketLocation, getPathToRequests(name)),
                new StatsTarget(limitStats, LimitType.REQUESTS));
        targetsByRecordPath.put(getLimitAbsolutePath(bucketLocation, getPathToDeploymentCosts(name)),
                new StatsTarget(limitStats, LimitType.COSTS));
        targetsByRecordPath.put(getLimitAbsolutePath(bucketLocation, getPathToAggregatedCosts(name)),
                new StatsTarget(limitStats, LimitType.AGGREGATED_COSTS));
        return limitStats;
    }

    /**
     * Collects limits and rolling usage for every deployment the caller can access.
     *
     * <p>The key set comes from config, so a deployment the caller can no longer access cannot be reported
     * and one that was never used is still reported - with its real limits against zeros, assembled without
     * touching storage. Which records to read is decided by a single recursive listing of the caller's
     * {@code limits/} folder rather than by asking storage for every expected key, so an installation with
     * many models does not pay a lookup per model.
     *
     * <p>Reads are pipelined in chunks rather than issued as one round-trip, so this is not an atomic
     * snapshot of the counters: each record is projected against the instant it is collected at.
     *
     * @param dropEmpty omit deployments whose every window is zero, which is what separates
     *                  {@code GET /v1/user/usage} from {@code GET /v1/user/limits}
     */
    public Future<UserLimitStats> getUserStats(
            ProxyContext context, List<? extends RoleBasedEntity> deployments, boolean dropEmpty) {
        try {
            return taskExecutor.submit(() -> collectUserStats(context, deployments, dropEmpty));
        } catch (Throwable e) {
            return Future.failedFuture(e);
        }
    }

    /**
     * The budgets the caller can indicate with {@code X-DIAL-BUDGET}, for {@code GET /v1/user/budgets}.
     */
    public Future<UserBudgets> listUserBudgets(ProxyContext context) {
        try {
            return taskExecutor.submit(() -> budgetEnforcer.listHeldBudgets(context, System.currentTimeMillis(),
                    context.getConfig().getRateLimitSchedule()));
        } catch (Throwable e) {
            return Future.failedFuture(e);
        }
    }

    private UserLimitStats collectUserStats(
            ProxyContext context, List<? extends RoleBasedEntity> deployments, boolean dropEmpty) {
        String bucketLocation = BucketBuilder.buildInitiatorBucket(context);
        RateLimitSchedule schedule = context.getConfig().getRateLimitSchedule();
        long timestamp = System.currentTimeMillis();

        UserLimitStats userLimitStats = new UserLimitStats();
        Map<String, LimitStats> statsByDeployment = userLimitStats.getDeployments();
        Map<String, StatsTarget> targetsByRecordPath = new HashMap<>();
        for (RoleBasedEntity deployment : deployments) {
            String name = deployment.getName();
            Limit limit = getLimitByUser(context, deployment);
            LimitStats limitStats = buildDeploymentLimitStats(bucketLocation, limit, name, timestamp, schedule, targetsByRecordPath);
            statsByDeployment.put(name, limitStats);
        }

        // the caller's budget and the spend against it, held apart from the per-deployment entries; its
        // record is a sibling of theirs, so a deployment named "costs" lands on "costs/costs" and cannot
        // collide with it
        CostLimit userCostLimit = getCostLimitByUser(context);
        // token/request fields on this entry are discarded below - only its four cost pairs are copied
        // out into UserLimitStats - so computing resetsAt for them here is harmless waste, not a bug
        LimitStats costStats = create(DEFAULT_LIMIT, userCostLimit, timestamp, schedule);
        String userCostsPath = getLimitAbsolutePath(bucketLocation, getPathToCosts());
        targetsByRecordPath.put(userCostsPath, new StatsTarget(costStats, LimitType.COSTS));

        Set<String> recordPaths = targetsByRecordPath.keySet();
        List<Pair<ResourceItemMetadata, String>> records = loadLimitRecords(bucketLocation, recordPaths);
        for (Pair<ResourceItemMetadata, String> loaded : records) {
            String path = loaded.getKey().getDescriptor().getAbsoluteFilePath();
            StatsTarget target = targetsByRecordPath.get(path);
            target.type().collect(loaded.getValue(), target.stats(), timestamp, schedule);
        }

        userLimitStats.setMinuteCostStats(costStats.getMinuteCostStats());
        userLimitStats.setDayCostStats(costStats.getDayCostStats());
        userLimitStats.setWeekCostStats(costStats.getWeekCostStats());
        userLimitStats.setMonthCostStats(costStats.getMonthCostStats());

        // additive: the legacy cost stats above are not touched by budgets
        BudgetEnforcer.BudgetReport budgetReport = budgetEnforcer.collectStats(context, timestamp, schedule);
        userLimitStats.setCostObject(budgetReport.costObject());
        userLimitStats.setBudgets(budgetReport.budgets());

        if (dropEmpty) {
            statsByDeployment.values().removeIf(stats -> !hasUsage(stats));
        }

        return userLimitStats;
    }

    /**
     * Copies the current day and month spend of the key's role cost records, one per model, into the key's slice of its
     * bound budget, raising each row to at least that much. The records are the key's project's, which every key of the
     * project shares. Blocking.
     *
     * @param boundInstance the instance the key's binding derives
     */
    public void copyKeyCostsToBudget(Key key, BudgetInstance boundInstance, Config config) {
        String bucketLocation = BucketBuilder.API_KEY_BUCKET_PATTERN.formatted(key.getProject());
        RateLimitSchedule schedule = config.getRateLimitSchedule();
        long timestamp = System.currentTimeMillis();
        Map<String, String> modelByRecordPath = new HashMap<>();
        for (String model : config.getModels().keySet()) {
            modelByRecordPath.put(getLimitAbsolutePath(bucketLocation, getPathToDeploymentCosts(model)), model);
        }
        for (Pair<ResourceItemMetadata, String> record : loadLimitRecords(bucketLocation, modelByRecordPath.keySet())) {
            CostRateLimit costs = ProxyUtil.convertToObject(record.getValue(), CostRateLimit.class);
            if (costs == null) {
                continue;
            }
            BigDecimal day = costs.getDay().reconcile(timestamp, CalendarPeriod.DAY, schedule);
            BigDecimal month = costs.getMonth().reconcile(timestamp, CalendarPeriod.MONTH, schedule);
            if (day.signum() > 0 || month.signum() > 0) {
                String model = modelByRecordPath.get(record.getKey().getDescriptor().getAbsoluteFilePath());
                budgetEnforcer.raiseKeyRowBlocking(boundInstance, key.getId(), model, day, month, timestamp, schedule);
            }
        }
    }

    /**
     * Lists the caller's {@code limits/} folder and loads the bodies of the records that belong to the
     * response, ignoring any other name the listing turns up. A record last written before
     * {@link #WIDEST_WINDOW_MILLIS} ago is left unread as a "definitely stale" pre-filter. The age comes
     * from the listing entry, so skipping one costs nothing extra.
     */
    private List<Pair<ResourceItemMetadata, String>> loadLimitRecords(String bucketLocation, Set<String> wanted) {
        ResourceDescriptor folder = ResourceDescriptorFactory
                .fromEncoded(ResourceTypes.LIMIT, bucketLocation, bucketLocation, null);
        long updatedAfter = System.currentTimeMillis() - WIDEST_WINDOW_MILLIS;
        // the page's item list is immutable, so the unwanted records are filtered out by replacing it
        return resourceService.listResources(folder, page -> page.setItems(page.getItems().stream()
                .filter(item -> item instanceof ResourceItemMetadata metadata
                        && wanted.contains(metadata.getDescriptor().getAbsoluteFilePath())
                        && isWithinWidestWindow(metadata, updatedAfter))
                .toList()));
    }

    private static boolean isWithinWidestWindow(ResourceItemMetadata metadata, long updatedAfter) {
        Long updatedAt = metadata.getUpdatedAt();
        // a provider that reports no timestamp is read rather than dropped
        return updatedAt == null || updatedAt >= updatedAfter;
    }

    private static boolean hasUsage(LimitStats stats) {
        return stats.getMinuteTokenStats().getUsed() > 0
                || stats.getDayTokenStats().getUsed() > 0
                || stats.getWeekTokenStats().getUsed() > 0
                || stats.getMonthTokenStats().getUsed() > 0
                || stats.getHourRequestStats().getUsed() > 0
                || stats.getDayRequestStats().getUsed() > 0
                || stats.getMinuteCostStats().getUsed().signum() > 0
                || stats.getDayCostStats().getUsed().signum() > 0
                || stats.getWeekCostStats().getUsed().signum() > 0
                || stats.getMonthCostStats().getUsed().signum() > 0;
    }

    private String getLimitAbsolutePath(String bucketLocation, String path) {
        ResourceDescriptor descriptor = getResourceDescription(bucketLocation, path);
        return descriptor.getAbsoluteFilePath();
    }

    /**
     * Where a stored limit record is collected into, and which kind of record it is: the same
     * {@link LimitStats} is the target of all three records of one deployment, each filling its own windows.
     */
    private record StatsTarget(LimitStats stats, LimitType type) {
    }

    private enum LimitType {
        TOKENS {
            @Override
            void collect(String json, LimitStats stats, long timestamp, RateLimitSchedule schedule) {
                collectTokenLimitStats(json, stats, timestamp, schedule);
            }
        },
        REQUESTS {
            @Override
            void collect(String json, LimitStats stats, long timestamp, RateLimitSchedule schedule) {
                collectRequestLimitStats(json, stats, timestamp, schedule);
            }
        },
        COSTS {
            @Override
            void collect(String json, LimitStats stats, long timestamp, RateLimitSchedule schedule) {
                collectCostLimitStats(json, stats, timestamp, schedule);
            }
        },
        AGGREGATED_COSTS {
            @Override
            void collect(String json, LimitStats stats, long timestamp, RateLimitSchedule schedule) {
                // same record shape and same additive collection as a direct-cost record - the two
                // are read into the same LimitStats fields and sum, whichever is processed first
                collectCostLimitStats(json, stats, timestamp, schedule);
            }
        };

        abstract void collect(String json, LimitStats stats, long timestamp, RateLimitSchedule schedule);
    }

    private void collectTokenLimitStats(
            ProxyContext context, LimitStats limitStats, long timestamp, String name, RateLimitSchedule schedule) {
        ResourceDescriptor resourceDescription = getResourceDescription(context, getPathToTokens(name));
        collectTokenLimitStats(getCounter(resourceDescription), limitStats, timestamp, schedule);
    }

    private static void collectTokenLimitStats(String json, LimitStats limitStats, long timestamp, RateLimitSchedule schedule) {
        TokenRateLimit rateLimit = ProxyUtil.convertToObject(json, TokenRateLimit.class);
        if (rateLimit == null) {
            return;
        }
        rateLimit.update(timestamp, schedule, limitStats);
    }

    private void collectRequestLimitStats(
            ProxyContext context, LimitStats limitStats, long timestamp, String name, RateLimitSchedule schedule) {
        ResourceDescriptor resourceDescription = getResourceDescription(context, getPathToRequests(name));
        collectRequestLimitStats(getCounter(resourceDescription), limitStats, timestamp, schedule);
    }

    private static void collectRequestLimitStats(String json, LimitStats limitStats, long timestamp, RateLimitSchedule schedule) {
        RequestRateLimit rateLimit = ProxyUtil.convertToObject(json, RequestRateLimit.class);
        if (rateLimit == null) {
            return;
        }
        rateLimit.update(timestamp, schedule, limitStats);
    }

    private void collectCostLimitStats(ProxyContext context, LimitStats limitStats, long timestamp, RateLimitSchedule schedule) {
        ResourceDescriptor resourceDescription = getResourceDescription(context, getPathToCosts());
        collectCostLimitStats(getCounter(resourceDescription), limitStats, timestamp, schedule);
    }

    private static void collectCostLimitStats(String json, LimitStats limitStats, long timestamp, RateLimitSchedule schedule) {
        CostRateLimit rateLimit = ProxyUtil.convertToObject(json, CostRateLimit.class);
        if (rateLimit == null) {
            return;
        }
        rateLimit.update(timestamp, schedule, limitStats);
    }

    private LimitStats create(Limit limit, CostLimit costLimit, long timestamp, RateLimitSchedule schedule) {
        LimitStats limitStats = new LimitStats();

        // Token limits
        ItemLimitStats dayTokenStats = new ItemLimitStats();
        dayTokenStats.setTotal(limit.getDay());
        dayTokenStats.setResetsAt(formatResetsAt(CalendarPeriod.DAY, timestamp, schedule));
        limitStats.setDayTokenStats(dayTokenStats);

        ItemLimitStats minuteTokenStats = new ItemLimitStats();
        minuteTokenStats.setTotal(limit.getMinute());
        limitStats.setMinuteTokenStats(minuteTokenStats);

        ItemLimitStats weekTokenStats = new ItemLimitStats();
        weekTokenStats.setTotal(limit.getWeek());
        weekTokenStats.setResetsAt(formatResetsAt(CalendarPeriod.WEEK, timestamp, schedule));
        limitStats.setWeekTokenStats(weekTokenStats);

        ItemLimitStats monthTokenStats = new ItemLimitStats();
        monthTokenStats.setTotal(limit.getMonth());
        monthTokenStats.setResetsAt(formatResetsAt(CalendarPeriod.MONTH, timestamp, schedule));
        limitStats.setMonthTokenStats(monthTokenStats);

        ItemLimitStats hourRequestStats = new ItemLimitStats();
        hourRequestStats.setTotal(limit.getRequestHour());
        limitStats.setHourRequestStats(hourRequestStats);

        ItemLimitStats dayRequestStats = new ItemLimitStats();
        dayRequestStats.setTotal(limit.getRequestDay());
        dayRequestStats.setResetsAt(formatResetsAt(CalendarPeriod.DAY, timestamp, schedule));
        limitStats.setDayRequestStats(dayRequestStats);

        if (costLimit != null) {
            CostItemLimitStats minuteCostStats = new CostItemLimitStats();
            minuteCostStats.setTotal(costLimit.getMinute());
            limitStats.setMinuteCostStats(minuteCostStats);

            CostItemLimitStats dayCostStats = new CostItemLimitStats();
            dayCostStats.setTotal(costLimit.getDay());
            dayCostStats.setResetsAt(formatResetsAt(CalendarPeriod.DAY, timestamp, schedule));
            limitStats.setDayCostStats(dayCostStats);

            CostItemLimitStats weekCostStats = new CostItemLimitStats();
            weekCostStats.setTotal(costLimit.getWeek());
            weekCostStats.setResetsAt(formatResetsAt(CalendarPeriod.WEEK, timestamp, schedule));
            limitStats.setWeekCostStats(weekCostStats);

            CostItemLimitStats monthCostStats = new CostItemLimitStats();
            monthCostStats.setTotal(costLimit.getMonth());
            monthCostStats.setResetsAt(formatResetsAt(CalendarPeriod.MONTH, timestamp, schedule));
            limitStats.setMonthCostStats(monthCostStats);
        }

        return limitStats;
    }

    /**
     * The absolute instant a fixed calendar window resets, formatted with the offset the configured
     * timezone actually observes at that instant (so it can differ across two {@code resetsAt} values
     * that share the same local wall-clock time, if a DST transition happened between them). Computable
     * from "now" and the schedule alone, with no stored usage record involved.
     */
    private static String formatResetsAt(CalendarPeriod period, long timestamp, RateLimitSchedule schedule) {
        long resetsAtMillis = CalendarWindowCalculator.nextPeriodStart(period, timestamp, schedule);
        return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(
                Instant.ofEpochMilli(resetsAtMillis).atZone(ZoneId.of(schedule.getTimezone())));
    }

    private ResourceDescriptor getResourceDescription(ProxyContext context, String path) {
        // use bucket location of request's initiator,
        // e.g. user -> core -> application -> core -> model, limits must be applied to the user by JWT
        // e.g. service -> core -> application -> core -> model, limits must be applied to service by API key
        String bucketLocation = BucketBuilder.buildInitiatorBucket(context);
        return getResourceDescription(bucketLocation, path);
    }

    /**
     * Builds a descriptor for a limit record from an internal relative path, which may carry an entity name.
     * {@link RoleBasedEntity#getName()} is plain configuration text for a file defined model or route, but an
     * already url encoded resource url for a custom application - so such a path can never be validated as a
     * URI (a model named {@code claude-opus-4-8[1m]} is legal config), while it must still be decoded, or a
     * record written for an application under its encoded name would not be found again.
     */
    private ResourceDescriptor getResourceDescription(String bucketLocation, String path) {
        return ResourceDescriptorFactory.fromEntityPath(ResourceTypes.LIMIT, bucketLocation, bucketLocation, path);
    }

    private RateLimitResult checkLimit(ProxyContext context, Limit limit, RoleBasedEntity roleBasedEntity, boolean withSpendCaps,
                                       boolean isCostCheckSkipped) {
        long timestamp = System.currentTimeMillis();
        RateLimitSchedule schedule = context.getConfig().getRateLimitSchedule();
        CostLimit costLimit = getCostLimitByUser(context);
        // without the role cost limit there are no role caps to report: the budgets check the models the call reaches
        if (withSpendCaps && !isCostCheckSkipped) {
            return checkLimitWithSpendCaps(context, limit, roleBasedEntity, costLimit, timestamp, schedule);
        }

        // Check token limits
        RateLimitResult tokenResult = checkTokenLimit(context, limit, timestamp, schedule, roleBasedEntity);
        if (tokenResult.status() != HttpStatus.OK) {
            return tokenResult;
        }

        // Check request limits
        RateLimitResult requestResult = checkRequestLimit(context, limit, schedule, roleBasedEntity);
        if (requestResult.status() != HttpStatus.OK) {
            return requestResult;
        }

        // the legacy cost limit is ignored when budgets enforce
        if (isCostCheckSkipped) {
            return RateLimitResult.SUCCESS;
        }

        // Check cost limits
        CostRateLimit costRateLimit = loadCostRateLimit(context);
        return costRateLimit == null ? RateLimitResult.SUCCESS : costRateLimit.check(timestamp, schedule, costLimit);
    }

    /**
     * Reads the spend record first, so a reached spend cap wins over every other limit and is rejected without touching
     * the token or request records. A failed read decides only when no other limit rejects: the request is then
     * about to go upstream with its spend unknown, so it fails with {@link SpendReadException}.
     */
    private RateLimitResult checkLimitWithSpendCaps(
            ProxyContext context, Limit limit, RoleBasedEntity roleBasedEntity, CostLimit costLimit, long timestamp, RateLimitSchedule schedule) {
        CostRateLimit costRateLimit = null;
        SpendCaps spendCaps = null;
        SpendReadException readError = null;
        try {
            costRateLimit = loadCostRateLimit(context);
            spendCaps = buildSpendCaps(costRateLimit, costLimit, timestamp, schedule);
        } catch (RuntimeException e) {
            readError = new SpendReadException(e);
        }

        SpendCap reported = spendCaps == null ? null : spendCaps.reported();
        if (reported != null && reported.isExceeded()) {
            return costRateLimit.check(timestamp, schedule, costLimit).withSpendCaps(spendCaps);
        }

        RateLimitResult tokenResult = checkTokenLimit(context, limit, timestamp, schedule, roleBasedEntity);
        if (tokenResult.status() != HttpStatus.OK) {
            return tokenResult.withSpendCaps(spendCaps);
        }

        RateLimitResult requestResult = checkRequestLimit(context, limit, schedule, roleBasedEntity);
        if (requestResult.status() != HttpStatus.OK) {
            return requestResult.withSpendCaps(spendCaps);
        }

        if (readError != null) {
            throw readError;
        }
        // only the per-minute window or a cap of 0 can reject here: neither is reported
        RateLimitResult costResult = costRateLimit == null ? RateLimitResult.SUCCESS : costRateLimit.check(timestamp, schedule, costLimit);
        return costResult.withSpendCaps(spendCaps);
    }

    @Nullable
    private CostRateLimit loadCostRateLimit(ProxyContext context) {
        ResourceDescriptor resourceDescription = getResourceDescription(context, getPathToCosts());
        return ProxyUtil.convertToObject(getCounter(resourceDescription), CostRateLimit.class);
    }

    private static SpendCaps buildSpendCaps(@Nullable CostRateLimit rateLimit, CostLimit costLimit, long timestamp, RateLimitSchedule schedule) {
        return SpendCaps.of(List.of(
                buildSpendCap(CalendarPeriod.DAY, rateLimit == null ? null : rateLimit.getDay(), costLimit.getDay(), timestamp, schedule),
                buildSpendCap(CalendarPeriod.WEEK, rateLimit == null ? null : rateLimit.getWeek(), costLimit.getWeek(), timestamp, schedule),
                buildSpendCap(CalendarPeriod.MONTH, rateLimit == null ? null : rateLimit.getMonth(), costLimit.getMonth(), timestamp, schedule)));
    }

    private static SpendCap buildSpendCap(
            CalendarPeriod period, @Nullable CostFixedRateBucket bucket, BigDecimal total, long timestamp, RateLimitSchedule schedule) {
        BigDecimal used = bucket == null ? BigDecimal.ZERO : bucket.reconcile(timestamp, period, schedule);
        return new SpendCap(period, used, total, CalendarWindowCalculator.nextPeriodStart(period, timestamp, schedule));
    }

    // no lock: the counters are written without it, and a cache fill never overwrites a newer write
    private String getCounter(ResourceDescriptor descriptor) {
        return resourceService.getResource(descriptor, EtagHeader.ANY, false);
    }

    private RateLimitResult checkTokenLimit(
            ProxyContext context, Limit limit, long timestamp, RateLimitSchedule schedule, RoleBasedEntity roleBasedEntity) {
        String tokensPath = getPathToTokens(roleBasedEntity.getName());
        ResourceDescriptor resourceDescription = getResourceDescription(context, tokensPath);
        String prevValue = getCounter(resourceDescription);
        TokenRateLimit rateLimit = ProxyUtil.convertToObject(prevValue, TokenRateLimit.class);
        if (rateLimit == null) {
            return RateLimitResult.SUCCESS;
        }
        return rateLimit.update(timestamp, schedule, limit);
    }

    private RateLimitResult checkRequestLimit(ProxyContext context, Limit limit, RateLimitSchedule schedule, RoleBasedEntity roleBasedEntity) {
        String tokensPath = getPathToRequests(roleBasedEntity.getName());
        ResourceDescriptor resourceDescription = getResourceDescription(context, tokensPath);
        // pass array to hold rate limit result returned by the function to compute the resource
        RateLimitResult[] result = new RateLimitResult[1];
        resourceService.computeResourceWithoutLock(resourceDescription, json -> {
            // the wait for the pod's turn may outlast the client: it is not charged, the unchanged value skips the write,
            // and the non-OK result stops every caller before the upstream call
            if (context.getResponse().closed()) {
                result[0] = new RateLimitResult(HttpStatus.CLIENT_CLOSED_REQUEST,
                        "Client closed the connection", "Client closed the connection", -1);
                return json;
            }
            return updateRequestLimit(json, schedule, limit, result);
        });
        return result[0];
    }

    private String updateRequestLimit(String json, RateLimitSchedule schedule, Limit limit, RateLimitResult[] result) {
        RequestRateLimit rateLimit = ProxyUtil.convertToObject(json, RequestRateLimit.class);
        if (rateLimit == null) {
            rateLimit = new RequestRateLimit();
        }
        // the time of this attempt: the function runs after a wait for the pod's turn and again after each lost round,
        // and an older time could reset a window that another request already rolled
        result[0] = rateLimit.check(System.currentTimeMillis(), schedule, limit, 1);
        return ProxyUtil.convertToString(rateLimit);
    }

    private Void updateTokenLimit(ResourceDescriptor resourceDescription, long totalUsedTokens, RateLimitSchedule schedule) {
        resourceService.computeResourceWithoutLock(resourceDescription, json -> updateTokenLimit(json, totalUsedTokens, schedule));
        return null;
    }

    private String updateTokenLimit(String json, long totalUsedTokens, RateLimitSchedule schedule) {
        TokenRateLimit rateLimit = ProxyUtil.convertToObject(json, TokenRateLimit.class);
        if (rateLimit == null) {
            rateLimit = new TokenRateLimit();
        }
        long timestamp = System.currentTimeMillis();
        rateLimit.add(timestamp, schedule, totalUsedTokens);
        return ProxyUtil.convertToString(rateLimit);
    }

    private Future<Void> updateCostLimits(RoleBasedEntity roleBasedEntity, String bucket, BigDecimal cost, RateLimitSchedule schedule) {
        ResourceDescriptor userCostDescriptor = getResourceDescription(bucket, getPathToCosts());
        // the global document is what enforces; the deployment-scoped one only attributes the same
        // figure, so that a bulk report can break spend down without re-deriving it from stored
        // tokens - which is impossible anyway, since only total tokens are kept and pricing reloads
        ResourceDescriptor deploymentCostDescriptor =
                getResourceDescription(bucket, getPathToDeploymentCosts(roleBasedEntity.getName()));
        // the enforcing document is written first, since the deployment-scoped one only reports
        return taskExecutor.submit(() -> {
            // Exception, not RuntimeException: a failed blob read surfaces as a checked IOException
            Exception failure = null;
            try {
                updateCostLimit(userCostDescriptor, cost, schedule);
            } catch (Exception e) {
                failure = e;
            }
            try {
                // also when the busier caller-wide update gave up, so that failure does not drop this one too
                updateCostLimit(deploymentCostDescriptor, cost, schedule);
            } catch (Exception e) {
                if (failure == null) {
                    throw e;
                }
                // the failure of the enforcing document is the one to report
                failure.addSuppressed(e);
            }
            if (failure != null) {
                throw failure;
            }
            return null;
        });
    }

    private Void updateCostLimit(ResourceDescriptor resourceDescription, BigDecimal cost, RateLimitSchedule schedule) {
        resourceService.computeResourceWithoutLock(resourceDescription, json -> updateCostLimit(json, cost, schedule));
        return null;
    }

    private String updateCostLimit(String json, BigDecimal cost, RateLimitSchedule schedule) {
        CostRateLimit rateLimit = ProxyUtil.convertToObject(json, CostRateLimit.class);
        if (rateLimit == null) {
            rateLimit = new CostRateLimit();
        }
        long timestamp = System.currentTimeMillis();
        rateLimit.add(timestamp, schedule, cost);
        return ProxyUtil.convertToString(rateLimit);
    }

    /**
     * The caller's roles whose limits a call of {@code roleBasedEntity} counts by its own rule: those the alias in front
     * of it admits, or else those in its own {@code userRoles}, or all of them when it has none.
     */
    public static List<String> limitRoles(ProxyContext context, RoleBasedEntity roleBasedEntity) {
        // the target pass of an alias call: the caller reaches the target through the alias, so the limits are those of
        // the roles the alias admits; an alias without userRoles takes the target's, as a direct call does
        Alias alias = context.getCallingAlias();
        Set<String> requiredRoles = alias != null && alias.getUserRoles() != null && DeploymentService.isGrantedByKey(context, roleBasedEntity)
                ? alias.getUserRoles() : roleBasedEntity.getUserRoles();
        if (requiredRoles == null) {
            // find limits for all user roles
            return context.getUserRoles();
        }
        // find limits for user roles which match to required roles
        return context.getUserRoles().stream().filter(requiredRoles::contains).toList();
    }

    private Limit getLimitByUser(ProxyContext context, RoleBasedEntity roleBasedEntity) {
        String name = roleBasedEntity.getName();
        List<String> userRoles = limitRoles(context, roleBasedEntity);
        if (userRoles.isEmpty() && context.getEntryLimitRoles() != null) {
            // a granted deployment that admits none of the caller's roles: the roles the caller entered the request with
            userRoles = context.getEntryLimitRoles();
        }
        Map<String, Role> roles = context.getConfig().getRoles();
        Limit defaultUserLimit = getLimit(roles, DEFAULT_USER_ROLE, name, DEFAULT_LIMIT);
        if (userRoles.isEmpty()) {
            return defaultUserLimit;
        }
        Limit limit = null;
        for (String userRole : userRoles) {
            Limit candidate = getLimit(roles, userRole, name, null);
            if (candidate != null) {
                if (limit == null) {
                    limit = new Limit();
                    limit.setMinute(candidate.getMinute());
                    limit.setRequestHour(candidate.getRequestHour());
                    limit.setRequestDay(candidate.getRequestDay());
                    limit.setDay(candidate.getDay());
                    limit.setWeek(candidate.getWeek());
                    limit.setMonth(candidate.getMonth());
                } else {
                    limit.setMinute(Math.max(candidate.getMinute(), limit.getMinute()));
                    limit.setDay(Math.max(candidate.getDay(), limit.getDay()));
                    limit.setRequestDay(Math.max(candidate.getRequestDay(), limit.getRequestDay()));
                    limit.setRequestHour(Math.max(candidate.getRequestHour(), limit.getRequestHour()));
                    limit.setWeek(Math.max(candidate.getWeek(), limit.getWeek()));
                    limit.setMonth(Math.max(candidate.getMonth(), limit.getMonth()));
                }
            }
        }
        return limit == null ? defaultUserLimit : limit;
    }

    private CostLimit getCostLimitByUser(ProxyContext context) {
        List<String> userRoles = context.getUserRoles();
        Map<String, Role> roles = context.getConfig().getRoles();
        CostLimit defaultUserCostLimit = getCostLimit(roles, DEFAULT_USER_ROLE, DEFAULT_COST_LIMIT);
        if (userRoles.isEmpty()) {
            return defaultUserCostLimit;
        }
        CostLimit costLimit = null;
        for (String userRole : userRoles) {
            CostLimit candidate = getCostLimit(roles, userRole, null);
            if (candidate != null) {
                if (costLimit == null) {
                    costLimit = new CostLimit();
                    costLimit.setMinute(candidate.getMinute());
                    costLimit.setDay(candidate.getDay());
                    costLimit.setWeek(candidate.getWeek());
                    costLimit.setMonth(candidate.getMonth());
                } else {
                    // Use the maximum limit for each time period
                    costLimit.setMinute(costLimit.getMinute().max(candidate.getMinute()));
                    costLimit.setDay(costLimit.getDay().max(candidate.getDay()));
                    costLimit.setWeek(costLimit.getWeek().max(candidate.getWeek()));
                    costLimit.setMonth(costLimit.getMonth().max(candidate.getMonth()));
                }
            }
        }
        return costLimit == null ? defaultUserCostLimit : costLimit;
    }

    private static String getPathToTokens(String name) {
        return String.format("%s/tokens", name);
    }

    private static String getPathToRequests(String name) {
        return String.format("%s/requests", name);
    }

    private static String getPathToCosts() {
        return "costs";
    }

    private static String getPathToDeploymentCosts(String name) {
        return String.format("%s/costs", name);
    }

    private static String getPathToAggregatedCosts(String name) {
        return String.format("%s/aggregated-costs", name);
    }

    private static Limit getLimit(Map<String, Role> roles, String userRole, String name, Limit defaultLimit) {
        return Optional.ofNullable(roles.get(userRole))
                .map(Role::getLimits)
                .map(limits -> limits.get(name))
                .orElse(defaultLimit);
    }

    private static CostLimit getCostLimit(Map<String, Role> roles, String userRole, CostLimit defaultCostLimit) {
        return Optional.ofNullable(roles.get(userRole))
                .map(Role::getCostLimit)
                .orElse(defaultCostLimit);
    }
}
