package com.epam.aidial.core.server.proxy.embedded;

import io.vertx.core.Promise;
import lombok.extern.slf4j.Slf4j;

import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Runs an action on a promise and hands any Throwable it throws to a handler, which decides how the promise ends.
 * Logs an Error, and rethrows a {@link VirtualMachineError} after the handler has run. Nothing is lost when the
 * handler throws too: its failure goes on up carrying the original as suppressed, or, for an Error, is attached to it.
 */
@Slf4j
final class PromiseUtil {

    private PromiseUtil() {
    }

    static <T> void handleOnThrow(Promise<T> promise,
                                  Consumer<Promise<T>> action,
                                  BiConsumer<Promise<T>, Throwable> onThrow) {
        try {
            action.accept(promise);
        } catch (Throwable t) {
            tryHanlde(promise, onThrow, t);

            if (t instanceof Error err) {
                log.error("Error while handling a promise", err);
                if (err instanceof VirtualMachineError vmErr) {
                    throw vmErr;
                }
            }
        }
    }

    private static <T> void tryHanlde(Promise<T> promise, BiConsumer<Promise<T>, Throwable> onThrow, Throwable t) {
        try {
            onThrow.accept(promise, t);
        } catch (Throwable handlerError) {
            // any Throwable, a checked one thrown sneakily too; effectively final, so rethrown with no throws clause
            if (!(t instanceof Error)) {
                // the handler's failure goes on up, carrying the exception it failed to handle
                addSuppressed(handlerError, t);
                throw handlerError;
            }
            // logged, and rethrown when fatal, below with the Error it failed to handle
            addSuppressed(t, handlerError);
        }
    }

    private static void addSuppressed(Throwable to, Throwable suppressed) {
        // a handler that rethrows what it was given: nothing to attach, and a throwable cannot suppress itself
        if (to != suppressed) {
            to.addSuppressed(suppressed);
        }
    }
}
