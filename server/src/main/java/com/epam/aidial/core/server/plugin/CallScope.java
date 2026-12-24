package com.epam.aidial.core.server.plugin;

import com.epam.aidial.core.server.vertx.ContextUtil;
import io.vertx.core.impl.ContextInternal;

import java.util.function.Supplier;

/**
 * How Core enters a plugin directory's code: on a Vert.x context of the plugin's ({@link PluginDirectoryRuntime}),
 * or, where it has none, with the plugin's loader as the thread context class loader alone. Either way the caller's
 * state is restored on synchronous return, nested calls included.
 */
sealed interface CallScope {

    static CallScope ofClassLoader(ClassLoader loader) {
        return new ClassLoaderScope(loader);
    }

    static CallScope ofVertxContext(ContextInternal context) {
        return new VertxContextScope(context);
    }

    <T> T call(Supplier<T> call);

    default void run(Runnable call) {
        call(() -> {
            call.run();
            return null;
        });
    }

    record ClassLoaderScope(ClassLoader loader) implements CallScope {

        @Override
        public <T> T call(Supplier<T> call) {
            Thread thread = Thread.currentThread();
            ClassLoader previous = thread.getContextClassLoader();
            thread.setContextClassLoader(loader);
            try {
                return call.get();
            } finally {
                thread.setContextClassLoader(previous);
            }
        }
    }

    record VertxContextScope(ContextInternal context) implements CallScope {

        @Override
        public <T> T call(Supplier<T> call) {
            return ContextUtil.dispatch(context, call);
        }
    }
}
