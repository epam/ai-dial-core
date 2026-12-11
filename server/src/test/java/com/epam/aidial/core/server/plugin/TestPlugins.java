package com.epam.aidial.core.server.plugin;

import io.vertx.core.impl.WorkerPool;
import io.vertx.core.json.JsonObject;

import java.util.concurrent.Executors;

/** The plugin registry as Core loads it, for tests that have no {@code AsyncTaskExecutor} of their own. */
public final class TestPlugins {

    /** A virtual thread per task, as Core's default: leaves no thread behind. */
    public static final WorkerPool WORKER_POOL = new WorkerPool(Executors.newVirtualThreadPerTaskExecutor(), null);

    private TestPlugins() {
    }

    public static PluginRegistry load(JsonObject settings) {
        return PluginRegistry.load(settings, WORKER_POOL);
    }
}
