package com.epam.aidial.core.server.vertx;

import com.epam.aidial.core.storage.metrics.LatencyBuckets;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.impl.ContextInternal;
import io.vertx.core.impl.VertxInternal;
import io.vertx.core.impl.WorkerPool;
import io.vertx.core.json.JsonObject;

import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static java.util.concurrent.Executors.newThreadPerTaskExecutor;

/**
 * The executor runs tasks in virtual threads.
 */
public class AsyncTaskExecutor {

    private static final Executor VIRTUAL_THREAD_PER_TASK_EXECUTOR;
    // static: Micrometer keeps the first gauge registered under a name
    private static final AtomicInteger QUEUED_TASKS = new AtomicInteger();
    private static final Timer START_DELAY_TIMER = Timer.builder("dial_async_task_start_delay")
            .description("Time from submit() until the task starts running")
            .serviceLevelObjectives(LatencyBuckets.waitBuckets())
            .register(Metrics.globalRegistry);
    private static final Timer DURATION_TIMER = Timer.builder("dial_async_task_duration")
            .description("Time a task runs, from its start until it returns or throws")
            .serviceLevelObjectives(LatencyBuckets.waitBuckets())
            .register(Metrics.globalRegistry);

    static {
        ThreadFactory threadFactory = Thread.ofVirtual().name("dial.x-virtual-thread-", 0).factory();
        VIRTUAL_THREAD_PER_TASK_EXECUTOR = newThreadPerTaskExecutor(threadFactory);
        Gauge.builder("dial_async_tasks_queued", QUEUED_TASKS, AtomicInteger::get)
                .description("Tasks submitted and not started yet")
                .register(Metrics.globalRegistry);
    }

    private final Vertx vertx;

    /**
     * Use Vertx worker pool
     */
    private final boolean useVirtualThreads;

    private final WorkerPool workerPool;

    public AsyncTaskExecutor(Vertx vertx, JsonObject settings) {
        this.vertx = vertx;
        useVirtualThreads = settings.getBoolean("useVirtualThreads", Boolean.TRUE);
        workerPool = useVirtualThreads
                ? new WorkerPool(new MeasuredExecutor(VIRTUAL_THREAD_PER_TASK_EXECUTOR), null)
                : measured(((VertxInternal) vertx).getWorkerPool());
    }

    private static WorkerPool measured(WorkerPool vertxPool) {
        return new WorkerPool(new MeasuredExecutor(vertxPool.executor()), vertxPool.metrics());
    }

    /**
     * A Vert.x worker pool that runs {@code executeBlocking} of the contexts created with it as tasks of this executor:
     * on the threads {@link #submit} uses (a virtual thread per task, or Vert.x's worker pool when
     * {@code useVirtualThreads} is {@code false}), counted and timed by the same meters. With Vert.x's worker pool, the
     * pool keeps its own Vert.x metrics too. The pool is never closed: it lives as long as Core.
     */
    public WorkerPool workerPool() {
        return workerPool;
    }

    /**
     * Submits the task asynchronously.
     *
     * @param blockingCall - the task to be executed
     * @return the result of the blocking cal
     */
    public <T> Future<T> submit(Callable<T> blockingCall) {
        MeasuredCallable<T> task = new MeasuredCallable<>(blockingCall);
        Future<T> result;
        try {
            result = execute(task);
        } catch (Throwable e) {
            task.dequeue();
            throw e;
        }
        // rejected by a closed vertx; a task it drops while still queued stays counted
        if (result.failed()) {
            task.dequeue();
        }
        return result;
    }

    private <T> Future<T> execute(Callable<T> measuredCall) {
        if (!useVirtualThreads) {
            return vertx.executeBlocking(measuredCall, false);
        }
        ContextInternal context = (ContextInternal) vertx.getOrCreateContext();
        Promise<T> promise = context.promise();

        Runnable task = () -> context.dispatch(() -> {
            try {
                T output = measuredCall.call();
                promise.complete(output);
            } catch (Throwable error) {
                promise.fail(error);
            }
        });

        VIRTUAL_THREAD_PER_TASK_EXECUTOR.execute(task);
        return promise.future();
    }

    /**
     * Runs each task on {@code delegate} as a measured task. Vert.x only calls {@link #execute}: the delegate is shared,
     * so this executor never shuts it down.
     */
    private static final class MeasuredExecutor extends AbstractExecutorService {

        private final Executor delegate;

        MeasuredExecutor(Executor delegate) {
            this.delegate = delegate;
        }

        @Override
        public void execute(Runnable command) {
            MeasuredRunnable task = new MeasuredRunnable(command);
            try {
                delegate.execute(task);
            } catch (Throwable e) {
                task.dequeue();
                throw e;
            }
        }

        @Override
        public void shutdown() {
        }

        @Override
        public List<Runnable> shutdownNow() {
            return List.of();
        }

        @Override
        public boolean isShutdown() {
            return false;
        }

        @Override
        public boolean isTerminated() {
            return false;
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) {
            return false;
        }
    }

    /**
     * A task counted as queued from its creation until it starts or is dequeued. Measured on the task's thread: a future
     * listener runs on the event loop, which would add its own delay.
     */
    private abstract static sealed class MeasuredTask permits MeasuredCallable, MeasuredRunnable {

        private final long submitted = System.nanoTime();
        private final AtomicBoolean dequeued = new AtomicBoolean();

        MeasuredTask() {
            QUEUED_TASKS.incrementAndGet();
        }

        final void dequeue() {
            if (dequeued.compareAndSet(false, true)) {
                QUEUED_TASKS.decrementAndGet();
            }
        }

        final long start() {
            dequeue();
            long start = System.nanoTime();
            START_DELAY_TIMER.record(start - submitted, TimeUnit.NANOSECONDS);
            return start;
        }

        static void finish(long start) {
            DURATION_TIMER.record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
        }
    }

    private static final class MeasuredCallable<T> extends MeasuredTask implements Callable<T> {

        private final Callable<T> body;

        MeasuredCallable(Callable<T> body) {
            this.body = body;
        }

        @Override
        public T call() throws Exception {
            long start = start();
            try {
                return body.call();
            } finally {
                finish(start);
            }
        }
    }

    private static final class MeasuredRunnable extends MeasuredTask implements Runnable {

        private final Runnable body;

        MeasuredRunnable(Runnable body) {
            this.body = body;
        }

        @Override
        public void run() {
            long start = start();
            try {
                body.run();
            } finally {
                finish(start);
            }
        }
    }
}
