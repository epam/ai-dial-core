package com.epam.aidial.core.storage.service;

import com.epam.aidial.core.storage.blobstore.BlobStorageUtil;
import com.epam.aidial.core.storage.metrics.LatencyBuckets;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import javax.annotation.Nullable;

/**
 * Simple spin-lock implementation which works with Redis as cache. Supports volatile-* eviction policies.
 */
@Slf4j
public class LockService {

    public static final Duration LOCK_PERIOD = Duration.ofSeconds(300);

    private static final long PERIOD = TimeUnit.SECONDS.toMicros(LOCK_PERIOD.toSeconds());
    private static final long WAIT_MIN = TimeUnit.MILLISECONDS.toNanos(1);
    private static final long WAIT_MAX = TimeUnit.MILLISECONDS.toNanos(128);

    @Getter
    private final String prefix;
    private final RScript script;
    private final ConcurrentHashMap<String, LocalLock> locks;
    // lock() and lockLocally() only: tryLock() never waits, and its holds (e.g. an application deployment) are not measured either
    private static final Timer LOCAL_WAIT_TIMER = buildWaitTimer("local", "success");
    private static final Timer LOCAL_ONLY_WAIT_TIMER = buildWaitTimer("local_only", "success");
    private static final Timer REDIS_WAIT_TIMER = buildWaitTimer("redis", "success");
    private static final Timer FAILED_REDIS_WAIT_TIMER = buildWaitTimer("redis", "error");
    private static final Timer HOLD_TIMER = Timer.builder("dial_lock_hold")
            .description("Time a lock taken with lock() is held")
            .serviceLevelObjectives(LatencyBuckets.waitBuckets())
            .register(Metrics.globalRegistry);
    // static: Micrometer keeps the first gauge registered under a name
    private static final AtomicInteger LOCAL_QUEUE = registerQueueGauge("local");
    private static final AtomicInteger LOCAL_ONLY_QUEUE = registerQueueGauge("local_only");
    private static final AtomicInteger REDIS_QUEUE = registerQueueGauge("redis");

    private static class LocalLock {
        // number of threads requested this lock
        int threadCount = 1;

        ReentrantLock lock = new ReentrantLock();

        void lock(AtomicInteger queue) {
            // a free or re-entered lock is not a wait
            if (lock.tryLock()) {
                return;
            }
            queue.incrementAndGet();
            try {
                lock.lock();
            } finally {
                queue.decrementAndGet();
            }
        }

        void unlock() {
            lock.unlock();
        }
    }

    public LockService(RedissonClient redis, @Nullable String prefix) {
        this.prefix = prefix;
        this.script = redis.getScript(StringCodec.INSTANCE);
        this.locks = new ConcurrentHashMap<>();
    }

    public Lock lock(String key) {
        String id = id(key);
        long owner = ThreadLocalRandom.current().nextLong();
        log.debug("Thread {} acquires a lock to the resource {} with owner {}", Thread.currentThread().getName(), id, owner);
        // try to get a local lock the first
        LocalLock localLock = acquireLocalLock(id);
        long waitStart = System.nanoTime();
        localLock.lock(LOCAL_QUEUE);
        long localAcquired = System.nanoTime();
        LOCAL_WAIT_TIMER.record(localAcquired - waitStart, TimeUnit.NANOSECONDS);

        // A Redis failure here must not leak the held local lock: it is a plain ReentrantLock,
        // so a leaked hold would block every subsequent lock() on this key until pod restart.
        try {
            lockInRedis(id, owner);
        } catch (Throwable e) {
            localLock.unlock();
            releaseLocalLock(id);
            FAILED_REDIS_WAIT_TIMER.record(System.nanoTime() - localAcquired, TimeUnit.NANOSECONDS);
            throw e;
        }
        long acquired = System.nanoTime();
        REDIS_WAIT_TIMER.record(acquired - localAcquired, TimeUnit.NANOSECONDS);

        return () -> {
            try {
                unlock(id, owner, localLock);
            } finally {
                // the lock was held whether or not the release succeeds
                HOLD_TIMER.record(System.nanoTime() - acquired, TimeUnit.NANOSECONDS);
            }
        };
    }

    /**
     * A lock on {@code key} within this pod: threads of this pod take turns, threads of other pods do not wait.
     * It does not exclude {@link #lock} on the same key, so it never queues behind a lock() that waits for Redis.
     * Package-private: only {@link ResourceService} takes it, for the records it writes without lock().
     */
    Lock lockLocally(String key) {
        String id = "local:" + key;
        LocalLock localLock = acquireLocalLock(id);
        long waitStart = System.nanoTime();
        localLock.lock(LOCAL_ONLY_QUEUE);
        LOCAL_ONLY_WAIT_TIMER.record(System.nanoTime() - waitStart, TimeUnit.NANOSECONDS);
        return () -> {
            localLock.unlock();
            releaseLocalLock(id);
        };
    }

    private void lockInRedis(String id, long owner) {
        long ttl = tryLock(id, owner);
        if (ttl <= 0) {
            return;
        }
        // it seems the lock has been acquired by another instance of Core
        REDIS_QUEUE.incrementAndGet();
        try {
            long interval = WAIT_MIN;
            while (ttl > 0) {
                LockSupport.parkNanos(interval);
                interval = nextParkInterval(interval, ttl);
                ttl = tryLock(id, owner);
            }
        } finally {
            REDIS_QUEUE.decrementAndGet();
        }
    }

    private static Timer buildWaitTimer(String phase, String outcome) {
        return Timer.builder("dial_lock_wait")
                .description("Time lock() or lockLocally() waits before the lock is acquired, or before it fails")
                .tag("phase", phase)
                .tag("outcome", outcome)
                .serviceLevelObjectives(LatencyBuckets.waitBuckets())
                .register(Metrics.globalRegistry);
    }

    private static AtomicInteger registerQueueGauge(String phase) {
        AtomicInteger queue = new AtomicInteger();
        Gauge.builder("dial_lock_queue_size", queue, AtomicInteger::get)
                .description("Threads of this pod blocked in lock() or lockLocally() until the key is released")
                .tag("phase", phase)
                .register(Metrics.globalRegistry);
        return queue;
    }

    static long nextParkInterval(long intervalNanos, long ttlMicros) {
        // toNanos() saturates, so the + 1 goes inside
        return Math.min(2 * intervalNanos, Math.min(WAIT_MAX, TimeUnit.MICROSECONDS.toNanos(ttlMicros + 1)));
    }

    private LocalLock acquireLocalLock(String id) {
        return locks.compute(id, (k, cur) -> {
            if (cur == null) {
                return new LocalLock();
            } else {
                cur.threadCount++;
            }
            return cur;
        });
    }

    public <T> T underBucketLock(String bucketLocation, Supplier<T> function) {
        String key = BlobStorageUtil.toStoragePath(prefix, bucketLocation);
        try (var ignored = lock(key)) {
            return function.get();
        }
    }

    public <T> T underBucketLocks(Collection<String> bucketLocations, Supplier<T> function) {
        List<String> keys = bucketKeys(bucketLocations);
        List<Lock> locks = new ArrayList<>(keys.size());

        try {
            for (String key : keys) {
                Lock lock = lock(key);
                locks.add(lock);
            }

            return function.get();
        } finally {
            closeAll(locks);
        }
    }

    /**
     * Takes the locks of all the buckets without waiting, in the same order as {@link #underBucketLocks}.
     * Unlike {@link #lock}, it takes only the Redis locks and not the in-pod local ones. Writers under
     * {@link #underBucketLocks} hold the Redis locks as well, so they are excluded all the same.
     *
     * @return a lock that releases all of them once, or null if any is held by someone else, in which case none is kept
     */
    @Nullable
    public Lock tryLockBuckets(Collection<String> bucketLocations) {
        List<Lock> locks = new ArrayList<>();

        try {
            for (String key : bucketKeys(bucketLocations)) {
                Lock lock = tryLock(key);
                if (lock == null) {
                    closeAll(locks);
                    return null;
                }
                locks.add(lock);
            }
        } catch (Throwable e) {
            closeAll(locks);
            throw e;
        }

        AtomicBoolean closed = new AtomicBoolean();
        return () -> {
            if (closed.compareAndSet(false, true)) {
                closeAll(locks);
            }
        };
    }

    @Nullable
    public Lock tryLock(String key) {
        String id = id(key);
        long owner = ThreadLocalRandom.current().nextLong();
        long ttl = tryLock(id, owner);
        return (ttl == 0) ? () -> unlock(id, owner) : null;
    }

    private long tryLock(String id, long owner) {
        return script.eval(RScript.Mode.READ_WRITE,
                """
                        local time = redis.call('time')
                        local now = time[1] * 1000000 + time[2]
                        local deadline = tonumber(redis.call('hget', KEYS[1], 'deadline'))

                        if (deadline ~= nil and now < deadline) then
                          return deadline - now
                        end

                        redis.call('hset', KEYS[1], 'owner', ARGV[1], 'deadline', now + ARGV[2])
                        return 0
                        """, RScript.ReturnType.LONG, List.of(id), String.valueOf(owner), String.valueOf(PERIOD));
    }

    private void unlock(String id, long owner, LocalLock localLock) {
        try {
            unlock(id, owner);
        } finally {
            localLock.unlock();
            releaseLocalLock(id);
        }
    }

    private void unlock(String id, long owner) {
        UnlockResult result = tryUnlock(id, owner);
        if (result != UnlockResult.RELEASED) {
            log.warn("Lock service failed to unlock: {}. {}", id, result.reason);
        } else {
            log.debug("Thread {} releases a lock to the resource {} with owner {}", Thread.currentThread().getName(), id, owner);
        }
    }

    private void releaseLocalLock(String id) {
        locks.compute(id, (k, cur) -> {
            if (cur == null || --cur.threadCount == 0) {
                return null;
            }
            return cur;
        });
    }

    UnlockResult tryUnlock(String id, long owner) {
        try {
            long code = script.eval(RScript.Mode.READ_WRITE,
                    """
                            local owner = redis.call('hget', KEYS[1], 'owner')

                            if (owner == ARGV[1]) then
                              redis.call('del', KEYS[1])
                              return 1
                            end

                            if (owner == false) then
                              return 0
                            end

                            return -1
                            """, RScript.ReturnType.LONG, List.of(id), String.valueOf(owner));
            if (code > 0) {
                return UnlockResult.RELEASED;
            }
            return code == 0 ? UnlockResult.NOT_HELD : UnlockResult.HELD_BY_OTHER;
        } catch (Throwable e) {
            log.error("Lock service failed to unlock: {}", id, e);
            return UnlockResult.ERROR;
        }
    }

    private List<String> bucketKeys(Collection<String> bucketLocations) {
        return bucketLocations.stream()
                .map(bucketLocation -> BlobStorageUtil.toStoragePath(prefix, bucketLocation))
                .distinct()
                .sorted()
                .toList();
    }

    private static void closeAll(List<Lock> locks) {
        for (Lock lock : locks) {
            lock.close();
        }
    }

    private static String id(String key) {
        return "lock:" + key;
    }

    enum UnlockResult {
        RELEASED("The lock is released"),
        NOT_HELD("Nobody holds the lock in Redis: it was lost or released already"),
        HELD_BY_OTHER("The lock is held by another owner: it expired or was lost, and has been taken again"),
        ERROR("Redis call failed");

        private final String reason;

        UnlockResult(String reason) {
            this.reason = reason;
        }
    }

    public interface Lock extends AutoCloseable {
        @Override
        void close();
    }
}
