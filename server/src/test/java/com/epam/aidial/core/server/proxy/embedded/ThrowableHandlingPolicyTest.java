package com.epam.aidial.core.server.proxy.embedded;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The policy itself is tested through {@link PromiseUtilTest}; here, what the action's caller gets back, and the
 * clean-up steps of {@code runAll}.
 */
class ThrowableHandlingPolicyTest {

    // steps that throw nothing run one after another, and nothing is thrown
    @Test
    void testRunAllExecutesSuccessfulStepsInOrder() {
        List<Integer> steps = new ArrayList<>();

        ThrowableHandlingPolicy.runAll(() -> steps.add(1), () -> steps.add(2), () -> steps.add(3));

        assertEquals(List.of(1, 2, 3), steps);
    }

    // a step that throws skips none of the steps after it: the first failure is thrown once all have run, carrying the later
    @Test
    void testRunAllRetainsFirstFailureAndCompletesCleanup() {
        IllegalStateException first = new IllegalStateException("first");
        AssertionError second = new AssertionError("second");
        List<String> steps = new ArrayList<>();

        assertEquals(first, assertThrows(IllegalStateException.class, () -> ThrowableHandlingPolicy.runAll(() -> {
            throw first;
        }, () -> {
            throw second;
        }, () -> steps.add("last"))));

        assertArrayEquals(new Throwable[] {second}, first.getSuppressed());
        assertEquals(List.of("last"), steps);
    }

    // a fatal error is never suppressed under a failure that is not: the first fatal one is thrown, carrying the others
    @Test
    void testRunAllPrefersFirstFatalFailure() {
        IllegalStateException first = new IllegalStateException("first");
        OutOfMemoryError fatal = new OutOfMemoryError("fatal");
        StackOverflowError laterFatal = new StackOverflowError("later fatal");

        assertEquals(fatal, assertThrows(OutOfMemoryError.class, () -> ThrowableHandlingPolicy.runAll(() -> {
            throw first;
        }, () -> {
            throw fatal;
        }, () -> {
            throw laterFatal;
        })));

        assertArrayEquals(new Throwable[] {first, laterFatal}, fatal.getSuppressed());
    }

    // a checked exception a step throws sneakily is kept and thrown as any other failure
    @Test
    void testRunAllRethrowsCheckedFailureThrownSneakily() {
        Exception checked = new Exception("checked");
        List<String> steps = new ArrayList<>();

        assertEquals(checked, assertThrows(Exception.class, () -> ThrowableHandlingPolicy.runAll(
                () -> ThrowableHandlingPolicyTest.<RuntimeException>throwSneakily(checked), () -> steps.add("last"))));

        assertEquals(List.of("last"), steps);
    }

    // steps that throw the same failure: a throwable cannot suppress itself
    @Test
    void testRunAllDoesNotSuppressFailureOntoItself() {
        IllegalStateException failure = new IllegalStateException("same failure");
        Runnable step = () -> {
            throw failure;
        };

        assertEquals(failure, assertThrows(IllegalStateException.class, () -> ThrowableHandlingPolicy.runAll(step, step)));
        assertArrayEquals(new Throwable[0], failure.getSuppressed());
    }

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

    @SuppressWarnings("unchecked")
    private static <E extends Throwable> void throwSneakily(Throwable failure) throws E {
        throw (E) failure;
    }
}
