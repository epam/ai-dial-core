package com.epam.aidial.core.server.proxy.embedded;

import io.vertx.core.Promise;

import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Runs an action on a promise and hands any Throwable it throws to a handler, which decides how the promise ends,
 * under {@link ThrowableHandlingPolicy}.
 */
final class PromiseUtil {

    private PromiseUtil() {
    }

    static <T> void handleOnThrow(Promise<T> promise,
                                  Consumer<Promise<T>> action,
                                  BiConsumer<Promise<T>, Throwable> onThrow) {
        ThrowableHandlingPolicy.run(() -> action.accept(promise), t -> onThrow.accept(promise, t));
    }
}
