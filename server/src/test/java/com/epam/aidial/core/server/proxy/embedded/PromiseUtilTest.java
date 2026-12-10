package com.epam.aidial.core.server.proxy.embedded;

import io.vertx.core.Promise;
import lombok.SneakyThrows;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PromiseUtilTest {

    private final Promise<String> promise = Promise.promise();
    // what the handler was given
    private final AtomicReference<Throwable> handled = new AtomicReference<>();

    @Test
    void testActionThatDoesNotThrowSkipsTheHandler() {
        PromiseUtil.handleOnThrow(promise, p -> p.complete("done"), this::handle);

        assertNull(handled.get());
        assertTrue(promise.future().succeeded());
    }

    @Test
    void testExceptionGoesToTheHandler() {
        IllegalStateException error = new IllegalStateException("plugin failed");

        assertDoesNotThrow(() -> PromiseUtil.handleOnThrow(promise, p -> {
            throw error;
        }, this::handle));

        assertSame(error, handled.get());
        assertSame(error, promise.future().cause());
    }

    @Test
    void testErrorGoesToTheHandlerAndIsNotRethrown() {
        AssertionError error = new AssertionError("plugin defect");

        assertDoesNotThrow(() -> PromiseUtil.handleOnThrow(promise, p -> {
            throw error;
        }, this::handle));

        assertSame(error, handled.get());
        assertSame(error, promise.future().cause());
    }

    @Test
    void testVirtualMachineErrorIsRethrownAfterTheHandler() {
        OutOfMemoryError error = new OutOfMemoryError("simulated");

        OutOfMemoryError thrown = assertThrows(OutOfMemoryError.class, () -> PromiseUtil.handleOnThrow(promise, p -> {
            throw error;
        }, this::handle));

        assertSame(error, thrown);
        // the handler ran first: the promise is complete although the error goes on up
        assertSame(error, handled.get());
        assertSame(error, promise.future().cause());
    }

    @Test
    void testVirtualMachineErrorIsRethrownEvenWhenTheHandlerThrows() {
        OutOfMemoryError error = new OutOfMemoryError("simulated");
        IllegalStateException handlerError = new IllegalStateException("handler failed");

        OutOfMemoryError thrown = assertThrows(OutOfMemoryError.class, () -> PromiseUtil.handleOnThrow(promise, p -> {
            throw error;
        }, (p, e) -> {
            throw handlerError;
        }));

        assertSame(error, thrown);
        assertArrayEquals(new Throwable[] {handlerError}, thrown.getSuppressed());
    }

    @Test
    void testErrorKeepsTheHandlerFailureAndIsNotRethrown() {
        AssertionError error = new AssertionError("plugin defect");
        IllegalStateException handlerError = new IllegalStateException("handler failed");

        assertDoesNotThrow(() -> PromiseUtil.handleOnThrow(promise, p -> {
            throw error;
        }, (p, e) -> {
            throw handlerError;
        }));

        assertArrayEquals(new Throwable[] {handlerError}, error.getSuppressed());
    }

    @Test
    void testHandlerFailureGoesOnUpCarryingTheException() {
        IllegalStateException error = new IllegalStateException("plugin failed");
        IllegalArgumentException handlerError = new IllegalArgumentException("handler failed");

        IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class, () -> PromiseUtil.handleOnThrow(promise, p -> {
            throw error;
        }, (p, e) -> {
            throw handlerError;
        }));

        assertSame(handlerError, thrown);
        assertArrayEquals(new Throwable[] {error}, thrown.getSuppressed());
    }

    @Test
    void testHandlerRethrowingWhatItWasGiven() {
        IllegalStateException error = new IllegalStateException("plugin failed");

        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> PromiseUtil.handleOnThrow(promise, p -> {
            throw error;
        }, (p, e) -> {
            throw error;
        }));

        assertSame(error, thrown);
        assertEquals(0, thrown.getSuppressed().length);
    }

    @Test
    void testCheckedHandlerFailureThrownSneakilyIsNotLost() {
        IllegalStateException error = new IllegalStateException("plugin failed");
        IOException handlerError = new IOException("handler failed");

        Throwable thrown = assertThrows(IOException.class, () -> PromiseUtil.handleOnThrow(promise, p -> {
            throw error;
        }, (p, e) -> sneakyThrow(handlerError)));

        assertSame(handlerError, thrown);
        assertArrayEquals(new Throwable[] {error}, thrown.getSuppressed());
    }

    // a checked exception past the compiler, as a handler compiled with @SneakyThrows or in another JVM language throws it
    @SneakyThrows
    private static void sneakyThrow(Exception error) {
        throw error;
    }

    private void handle(Promise<String> promise, Throwable error) {
        handled.set(error);
        promise.tryFail(error);
    }
}
