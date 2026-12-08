package com.epam.aidial.core.server.plugin;

import io.vertx.core.Future;
import io.vertx.core.Promise;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CallScopeTest {

    private final ClassLoader previous = Thread.currentThread().getContextClassLoader();

    @Test
    void testNestedLoaderScopesRestorePreviousLoader() {
        ClassLoader outer = new ClassLoader(previous) { };
        ClassLoader inner = new ClassLoader(previous) { };
        CallScope.ofClassLoader(outer).run(() -> {
            assertSame(outer, Thread.currentThread().getContextClassLoader());
            CallScope.ofClassLoader(inner).run(() -> assertSame(inner, Thread.currentThread().getContextClassLoader()));
            assertSame(outer, Thread.currentThread().getContextClassLoader());
        });
        assertSame(previous, Thread.currentThread().getContextClassLoader());
    }

    @Test
    void testExceptionRestoresLoader() {
        CallScope scope = CallScope.ofClassLoader(new ClassLoader(previous) { });
        assertThrows(NoClassDefFoundError.class, () -> scope.run(() -> {
            throw new NoClassDefFoundError("private dependency");
        }));
        assertSame(previous, Thread.currentThread().getContextClassLoader());
    }

    @Test
    void testPendingFutureDoesNotRetainLoader() {
        Future<Void> future = CallScope.ofClassLoader(new ClassLoader(previous) { }).call(() -> Promise.<Void>promise().future());
        assertFalse(future.isComplete());
        assertSame(previous, Thread.currentThread().getContextClassLoader());
    }
}
