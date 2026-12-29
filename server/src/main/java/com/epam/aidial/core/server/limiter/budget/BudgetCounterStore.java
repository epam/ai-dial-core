package com.epam.aidial.core.server.limiter.budget;

import com.epam.aidial.core.config.RateLimitSchedule;
import com.epam.aidial.core.config.policy.BudgetInstance;
import com.epam.aidial.core.config.policy.PolicyAssignmentValidator;
import com.epam.aidial.core.server.limiter.CalendarPeriod;
import com.epam.aidial.core.server.limiter.CalendarWindowCalculator;
import com.epam.aidial.core.server.limiter.CostFixedRateBucket;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import com.epam.aidial.core.storage.util.UrlUtil;
import io.vertx.core.Future;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.tuple.Pair;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import javax.annotation.Nullable;

/**
 * Spend per budget instance, slice and model, kept as one row at
 * {@code platform/limits/<costObject>/budgets/<instance>/<per-key>[/<object>]/<model>/costs}. The policy's {@code per}
 * sets the folders between the instance and the model: the per-key is the user, or {@code _} when the budget is shared
 * by everyone, and the matched object follows it when {@code per} has {@code object}. A cap keeps one row per slice,
 * without the model. The rows are not part of the config and have no route.
 *
 * <p>A user id, object or model that cannot form a valid path (it holds a slash, a control character, a brace or a
 * double quote, or the whole path exceeds the size limit) is rejected with {@link IllegalArgumentException}
 * before any storage call.
 */
@RequiredArgsConstructor
public class BudgetCounterStore {

    /**
     * The per-key folder of a subject whose id is {@code _}, which the pool owns. Percent encoded once more than
     * the path, so that it is stored as this text.
     */
    private static final String UNDERSCORE_SUBJECT_KEY = "%5F";
    private static final String SHARED_KEY = "_";
    /**
     * The per-key folder of a subject whose id is {@code caps}, which the caps of a budget instance own. Encoded as above.
     */
    private static final String CAPS_SUBJECT_KEY = "%63aps";
    private static final String CAPS_FOLDER = "caps";

    private final AsyncTaskExecutor taskExecutor;
    private final ResourceService resourceService;

    /**
     * Spent so far in the slice the user draws on in the current windows, and when the windows reset: every model of
     * the user, of the pool, or of the matched object, as the policy's {@code per} says. A row of an earlier window
     * counts as zero.
     *
     * @param object the matched object of the call; used when {@code per} has {@code object}, ignored otherwise
     */
    public Future<BudgetUsage> load(String costObject, BudgetInstance instance, String userId, @Nullable String object, long timestamp,
                                    RateLimitSchedule schedule) {
        List<String> slice = describeSlice(costObject, instance, userId, object);
        return taskExecutor.submit(() -> read(slice, timestamp, schedule));
    }

    /**
     * The same as {@link #load}, on the calling thread, for a caller that is already on the task executor and
     * must not queue behind it.
     */
    public BudgetUsage loadBlocking(String costObject, BudgetInstance instance, String userId, @Nullable String object, long timestamp,
                                    RateLimitSchedule schedule) {
        return read(describeSlice(costObject, instance, userId, object), timestamp, schedule);
    }

    /**
     * The spend of each object slice of a budget whose {@code per} has {@code object}, for the caller or for the pool,
     * by object name. A slice without a row in the windows has zero spend and is listed when {@code namedObjects} holds
     * it; a slice with a row is listed only when {@code namedObjects} is {@code null} or holds it.
     *
     * @param namedObjects the objects the policy names, or {@code null} for every object
     */
    public Map<String, BudgetUsage> loadSlicesBlocking(String costObject, BudgetInstance instance, String userId,
                                                                 @Nullable Collection<String> namedObjects, long timestamp,
                                                                 RateLimitSchedule schedule) {
        List<String> perKeyFolder = describeSlice(costObject, instance, userId, null);
        // the object is the last folder of a slice, so the per-key folder is the one before it
        List<String> folder = perKeyFolder.subList(0, perKeyFolder.size() - 1);
        Map<String, List<BudgetCounter>> countersByObject = new TreeMap<>();
        if (namedObjects != null) {
            namedObjects.forEach(object -> countersByObject.put(object, new ArrayList<>()));
        }
        for (var row : listRows(folder, folder.size() + 2)) {
            List<String> folders = row.getKey().getDescriptor().getParentFolders();
            String object = folders.get(folder.size());
            if (namedObjects == null || namedObjects.contains(object)) {
                countersByObject.computeIfAbsent(object, key -> new ArrayList<>()).add(ProxyUtil.convertToObject(row.getValue(), BudgetCounter.class));
            }
        }
        Map<String, BudgetUsage> usageByObject = new TreeMap<>();
        countersByObject.forEach((object, counters) -> usageByObject.put(object, sum(counters, timestamp, schedule)));
        return usageByObject;
    }

    /**
     * Spent so far in the slice of a cap, one row, and when the windows reset. A row of an earlier window counts as zero.
     */
    public Future<BudgetUsage> loadCap(BudgetInstance cap, String userId, @Nullable String object, long timestamp, RateLimitSchedule schedule) {
        ResourceDescriptor row = describeCapRow(cap, userId, object);
        return taskExecutor.submit(() -> {
            String json = resourceService.getResource(row);
            return sum(json == null ? List.of() : List.of(ProxyUtil.convertToObject(json, BudgetCounter.class)), timestamp, schedule);
        });
    }

    /**
     * {@link #loadCap} on the calling thread, for a caller that is already on the task executor.
     */
    public BudgetUsage loadCapBlocking(BudgetInstance cap, String userId, @Nullable String object, long timestamp, RateLimitSchedule schedule) {
        String json = resourceService.getResource(describeCapRow(cap, userId, object));
        return sum(json == null ? List.of() : List.of(ProxyUtil.convertToObject(json, BudgetCounter.class)), timestamp, schedule);
    }

    /**
     * The spend of each object slice of a cap whose {@code per} has {@code object}, by object name. A slice without a row
     * in the windows has zero spend and is listed when {@code namedObjects} holds it; a slice with a row is listed only
     * when {@code namedObjects} is {@code null} or holds it. Blocking.
     *
     * @param namedObjects the objects the policy names, or {@code null} for every object
     */
    public Map<String, BudgetUsage> loadCapSlicesBlocking(BudgetInstance cap, String userId, @Nullable Collection<String> namedObjects,
                                                          long timestamp, RateLimitSchedule schedule) {
        List<String> folder = describeCapSlice(cap, userId);
        Map<String, List<BudgetCounter>> countersByObject = new TreeMap<>();
        if (namedObjects != null) {
            namedObjects.forEach(object -> countersByObject.put(object, new ArrayList<>()));
        }
        // a row is <folder>/<object>/costs; the object is the folder after the per-key
        for (var row : listRows(folder, folder.size() + 1)) {
            String object = row.getKey().getDescriptor().getParentFolders().get(folder.size());
            if (namedObjects == null || namedObjects.contains(object)) {
                countersByObject.computeIfAbsent(object, key -> new ArrayList<>()).add(ProxyUtil.convertToObject(row.getValue(), BudgetCounter.class));
            }
        }
        Map<String, BudgetUsage> usageByObject = new TreeMap<>();
        countersByObject.forEach((object, counters) -> usageByObject.put(object, sum(counters, timestamp, schedule)));
        return usageByObject;
    }

    /**
     * Adds a cost in full to the current windows of a cap's slice, even when it takes the cap over its amount.
     */
    public Future<Void> chargeCap(BudgetInstance cap, String userId, @Nullable String object, BigDecimal cost, long timestamp,
                                  RateLimitSchedule schedule) {
        return charge(describeCapRow(cap, userId, object), cost, timestamp, schedule);
    }

    private BudgetUsage read(List<String> slice, long timestamp, RateLimitSchedule schedule) {
        // a row of the slice has the model as its last folder; a deeper or shallower one is left by an earlier per
        List<BudgetCounter> counters = listRows(slice, slice.size() + 1).stream()
                .map(row -> ProxyUtil.convertToObject(row.getValue(), BudgetCounter.class))
                .toList();
        return sum(counters, timestamp, schedule);
    }

    private List<Pair<ResourceItemMetadata, String>> listRows(List<String> folder, int rowFolders) {
        ResourceDescriptor descriptor = toDescriptor(folder, true);
        return resourceService.listResources(descriptor, page -> { }).stream()
                .filter(row -> row.getKey().getDescriptor().getParentFolders().size() == rowFolders)
                .toList();
    }

    private static BudgetUsage sum(List<BudgetCounter> counters, long timestamp, RateLimitSchedule schedule) {
        BigDecimal day = BigDecimal.ZERO;
        BigDecimal month = BigDecimal.ZERO;
        for (BudgetCounter counter : counters) {
            day = day.add(counter.getDay().reconcile(timestamp, CalendarPeriod.DAY, schedule));
            month = month.add(counter.getMonth().reconcile(timestamp, CalendarPeriod.MONTH, schedule));
        }
        return new BudgetUsage(day, month,
                CalendarWindowCalculator.nextPeriodStart(CalendarPeriod.DAY, timestamp, schedule),
                CalendarWindowCalculator.nextPeriodStart(CalendarPeriod.MONTH, timestamp, schedule));
    }

    /**
     * Raises the current windows of the model's row of the slice to at least the amounts, and never lowers them, so that
     * a repeated copy counts nothing twice. Blocking.
     */
    public void raiseBlocking(String costObject, BudgetInstance instance, String userId, String model, BigDecimal day, BigDecimal month,
                              long timestamp, RateLimitSchedule schedule) {
        resourceService.computeResource(describe(costObject, instance, userId, null, model), json -> {
            BudgetCounter counter = json == null ? new BudgetCounter() : ProxyUtil.convertToObject(json, BudgetCounter.class);
            raise(counter.getDay(), CalendarPeriod.DAY, day, timestamp, schedule);
            raise(counter.getMonth(), CalendarPeriod.MONTH, month, timestamp, schedule);
            return ProxyUtil.convertToString(counter);
        });
    }

    private static void raise(CostFixedRateBucket bucket, CalendarPeriod period, BigDecimal amount, long timestamp, RateLimitSchedule schedule) {
        BigDecimal stored = bucket.reconcile(timestamp, period, schedule);
        if (amount.compareTo(stored) > 0) {
            bucket.add(timestamp, period, schedule, amount.subtract(stored));
        }
    }

    /**
     * Adds a cost in full to the current windows, even when it takes the budget over its limit.
     */
    public Future<Void> charge(String costObject, BudgetInstance instance, String userId, @Nullable String object, String model,
                               BigDecimal cost, long timestamp, RateLimitSchedule schedule) {
        return charge(describe(costObject, instance, userId, object, model), cost, timestamp, schedule);
    }

    private Future<Void> charge(ResourceDescriptor descriptor, BigDecimal cost, long timestamp, RateLimitSchedule schedule) {
        if (cost == null || cost.compareTo(BigDecimal.ZERO) <= 0) {
            return Future.succeededFuture();
        }
        return taskExecutor.submit(() -> {
            resourceService.computeResource(descriptor, json -> {
                BudgetCounter counter = json == null ? new BudgetCounter() : ProxyUtil.convertToObject(json, BudgetCounter.class);
                counter.getDay().add(timestamp, CalendarPeriod.DAY, schedule, cost);
                counter.getMonth().add(timestamp, CalendarPeriod.MONTH, schedule, cost);
                return ProxyUtil.convertToString(counter);
            });
            return null;
        });
    }

    /**
     * The folders down to the slice, as unencoded path elements: the cost object, {@code budgets}, the instance, the
     * per-key and, when {@code per} has {@code object}, the matched object.
     */
    private static List<String> describeSlice(String costObject, BudgetInstance instance, String userId, @Nullable String object) {
        // the instance id starts with the cost object, which is already the first element of the path
        String instanceKey = instance.id().substring(instance.id().indexOf('/') + 1);
        // a policy without per is read as a per-user budget
        List<String> per = instance.policy().getPer() == null ? List.of(PolicyAssignmentValidator.SUBJECT_PER) : instance.policy().getPer();
        List<String> slice = new ArrayList<>(List.of(costObject, "budgets"));
        slice.addAll(List.of(instanceKey.split("/")));
        slice.add(resolvePerKey(per, userId));
        if (per.contains(PolicyAssignmentValidator.OBJECT_PER)) {
            slice.add(object);
        }
        return slice;
    }

    private static ResourceDescriptor describe(String costObject, BudgetInstance instance, String userId, @Nullable String object, String model) {
        List<String> row = new ArrayList<>(describeSlice(costObject, instance, userId, object));
        row.add(model);
        row.add("costs");
        return toDescriptor(row, false);
    }

    /**
     * The row of a cap's slice: under its host for an attached cap, else under its cost object, else under {@code caps}
     * alone. Like a budget's slice, it ends in the per-key and, when {@code per} has {@code object}, the matched object.
     */
    private static ResourceDescriptor describeCapRow(BudgetInstance cap, String userId, @Nullable String object) {
        List<String> row = new ArrayList<>(describeCapSlice(cap, userId));
        if (cap.policy().getPer() != null && cap.policy().getPer().contains(PolicyAssignmentValidator.OBJECT_PER)) {
            row.add(object);
        }
        row.add("costs");
        return toDescriptor(row, false);
    }

    /**
     * The folders down to the per-key of a cap, before the matched object a cap with {@code per} {@code object} adds.
     */
    private static List<String> describeCapSlice(BudgetInstance cap, String userId) {
        List<String> row = new ArrayList<>();
        String hostId = cap.attachedTo();
        if (hostId != null) {
            row.addAll(List.of(costObjectOf(hostId), "budgets", keyOf(hostId), CAPS_FOLDER));
        } else if (cap.id().indexOf('/') >= 0) {
            row.addAll(List.of(costObjectOf(cap.id()), CAPS_FOLDER));
        } else {
            row.add(CAPS_FOLDER);
        }
        List<String> per = cap.policy().getPer() == null ? List.of(PolicyAssignmentValidator.SUBJECT_PER) : cap.policy().getPer();
        row.add(keyOf(cap.id()));
        row.add(resolvePerKey(per, userId));
        return row;
    }

    private static String costObjectOf(String id) {
        return id.substring(0, id.indexOf('/'));
    }

    private static String keyOf(String id) {
        return id.substring(id.indexOf('/') + 1);
    }

    private static ResourceDescriptor toDescriptor(List<String> elements, boolean isFolder) {
        // every element is encoded exactly once, the factory decodes it back to the stored key
        String path = elements.stream().map(UrlUtil::encodePathSegment).collect(Collectors.joining("/"));
        return ResourceDescriptorFactory.fromEncoded(ResourceTypes.LIMIT, ResourceDescriptor.PLATFORM_BUCKET,
                ResourceDescriptor.PLATFORM_LOCATION, isFolder ? path + "/" : path);
    }

    private static String resolvePerKey(List<String> per, String userId) {
        if (!per.contains(PolicyAssignmentValidator.SUBJECT_PER)) {
            return SHARED_KEY;
        }
        if (SHARED_KEY.equals(userId)) {
            return UNDERSCORE_SUBJECT_KEY;
        }
        return CAPS_FOLDER.equals(userId) ? CAPS_SUBJECT_KEY : userId;
    }
}
