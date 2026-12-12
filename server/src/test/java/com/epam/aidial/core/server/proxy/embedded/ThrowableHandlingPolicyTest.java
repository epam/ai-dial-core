package com.epam.aidial.core.server.proxy.embedded;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The policy itself is tested through {@link PromiseUtilTest}; here, what the action's caller gets back.
 */
class ThrowableHandlingPolicyTest {

    @Test
    void testResultReturnedWhenNothingIsThrown() {
        List<Throwable> handled = new ArrayList<>();

        assertEquals("done", ThrowableHandlingPolicy.call(() -> "done", handled::add));
        assertEquals(List.of(), handled);
    }

    @Test
    void testNullReturnedWhenTheHandlerTookWhatWasThrown() {
        List<Throwable> handled = new ArrayList<>();
        IllegalStateException failure = new IllegalStateException("failed");

        assertNull(ThrowableHandlingPolicy.call(() -> {
            throw failure;
        }, handled::add));
        assertEquals(List.of(failure), handled);
    }

    @Test
    void testRunHandsWhatWasThrownToTheHandler() {
        List<Throwable> handled = new ArrayList<>();
        IllegalStateException failure = new IllegalStateException("failed");

        ThrowableHandlingPolicy.run(() -> {
            throw failure;
        }, handled::add);

        assertEquals(List.of(failure), handled);
    }

    // a fatal error is never swallowed, wherever it is thrown: here by the handler of an Error that is not fatal
    @Test
    void testFatalHandlerFailureGoesUpCarryingTheError() {
        AssertionError error = new AssertionError("defect");
        OutOfMemoryError fatal = new OutOfMemoryError("test");

        OutOfMemoryError thrown = assertThrows(OutOfMemoryError.class, () -> ThrowableHandlingPolicy.run(() -> {
            throw error;
        }, ignored -> {
            throw fatal;
        }));

        assertEquals(fatal, thrown);
        assertArrayEquals(new Throwable[] {error}, thrown.getSuppressed());
    }

    @Test
    void testFatalErrorHandledThenRethrown() {
        List<Throwable> handled = new ArrayList<>();
        OutOfMemoryError fatal = new OutOfMemoryError("test");

        assertEquals(fatal, assertThrows(OutOfMemoryError.class, () -> ThrowableHandlingPolicy.call(() -> {
            throw fatal;
        }, handled::add)));
        assertEquals(List.of(fatal), handled);
    }
}
