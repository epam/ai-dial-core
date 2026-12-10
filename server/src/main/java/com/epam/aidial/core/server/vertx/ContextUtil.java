package com.epam.aidial.core.server.vertx;

import io.vertx.core.Handler;
import io.vertx.core.impl.ContextInternal;
import lombok.experimental.UtilityClass;

import java.util.function.Supplier;

@UtilityClass
public class ContextUtil {

    /**
     * Runs {@code call} with {@code context} as the current context, and so with its class loader as the thread context
     * class loader, restoring both on return. Inline, on whichever thread calls it.
     */
    public static <T> T dispatch(ContextInternal context, Supplier<T> call) {
        if (context.isRunningOnContext()) {
            return call.get();
        }
        ContextInternal previous = context.beginDispatch();
        try {
            return call.get();
        } finally {
            context.endDispatch(previous);
        }
    }

    /**
     * {@code handler} run on {@code context}: inline on the context's event loop, from another thread a task on that
     * loop. An exception the handler throws goes to the context's exception handler, not to the caller.
     */
    public static <E> Handler<E> emitOn(ContextInternal context, Handler<E> handler) {
        return handler == null ? null : event -> context.emit(event, handler);
    }
}
