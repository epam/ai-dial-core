package com.epam.aidial.core.server.proxy.embedded;

import lombok.extern.slf4j.Slf4j;

import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.annotation.Nullable;

/**
 * Runs an action and hands any Throwable it throws to a handler, which decides how what the action was for ends.
 * Logs an Error, and rethrows a {@link VirtualMachineError} after the handler has run. Nothing is lost when the
 * handler throws too: its failure goes on up carrying the original as suppressed, or, for an Error, is attached to it,
 * unless the handler's failure is the fatal one of the two, which then goes on up carrying the Error.
 */
@Slf4j
final class ThrowableHandlingPolicy {

    private ThrowableHandlingPolicy() {
    }

    static void run(Runnable action, Consumer<Throwable> onThrow) {
        call(() -> {
            action.run();
            return null;
        }, onThrow);
    }

    /**
     * @return the action's result; null when it threw and the handler took what it threw
     */
    @Nullable
    static <T> T call(Supplier<T> action, Consumer<Throwable> onThrow) {
        try {
            return action.get();
        } catch (Throwable t) {
            tryHandle(onThrow, t);

            if (t instanceof Error err) {
                log.error("An Error was thrown and handed to its handler", err);
                if (err instanceof VirtualMachineError vmErr) {
                    throw vmErr;
                }
            }
            return null;
        }
    }

    private static void tryHandle(Consumer<Throwable> onThrow, Throwable t) {
        try {
            onThrow.accept(t);
        } catch (Throwable handlerError) {
            // any Throwable, a checked one thrown sneakily too; effectively final, so rethrown with no throws clause
            if (!(t instanceof Error)) {
                // the handler's failure goes on up, carrying the exception it failed to handle
                addSuppressed(handlerError, t);
                throw handlerError;
            }
            if (handlerError instanceof VirtualMachineError && !(t instanceof VirtualMachineError)) {
                // the handler's fatal failure goes on up as any fatal one does, carrying the Error it failed to handle
                log.error("An Error was thrown and its handler failed fatally", t);
                addSuppressed(handlerError, t);
                throw handlerError;
            }
            // logged, and rethrown when fatal, by the caller with the Error it failed to handle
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
