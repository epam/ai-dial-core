package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;
import org.junit.jupiter.api.Test;

import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ResourceOperationControllerTest {

    @Test
    void subscribableTypesArePublishedOnResourceTopic() {
        assertTrue(ResourceTypes.EVENT_TYPES.containsAll(ResourceOperationController.SUBSCRIPTION_ALLOWED_TYPES));
    }

    @Test
    void subscriptionRequestIsParsedInTheTask() throws Exception {
        ProxyContext context = contextWithBody("not json");
        AsyncTaskExecutor executor = mock(AsyncTaskExecutor.class);
        AtomicReference<Callable<?>> submitted = new AtomicReference<>();
        when(executor.submit(any(Callable.class))).thenAnswer(invocation -> {
            submitted.set(invocation.getArgument(0));
            // the task never finishes, so nothing after it runs
            return Promise.promise().future();
        });

        controller(context, executor).subscribe();

        // the event loop only hands the work over: nothing is parsed or answered until the task runs
        verify(context, never()).respond(any(HttpStatus.class), any(String.class));
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> submitted.get().call());
        assertTrue(error.getMessage().contains("Invalid body provided"));
    }

    @Test
    void malformedSubscriptionBodyIsBadRequest() {
        ProxyContext context = contextWithBody("not json");
        AsyncTaskExecutor executor = mock(AsyncTaskExecutor.class);
        when(executor.submit(any(Callable.class))).thenAnswer(invocation -> {
            try {
                return Future.succeededFuture(invocation.<Callable<?>>getArgument(0).call());
            } catch (Exception e) {
                return Future.failedFuture(e);
            }
        });

        controller(context, executor).subscribe();

        verify(context).respond(HttpStatus.BAD_REQUEST, "Invalid body provided");
    }

    private static ProxyContext contextWithBody(String body) {
        ProxyContext context = mock(ProxyContext.class);
        HttpServerRequest request = mock(HttpServerRequest.class);
        when(request.body()).thenReturn(Future.succeededFuture(Buffer.buffer(body)));
        when(context.getRequest()).thenReturn(request);
        when(context.getResponse()).thenReturn(mock(HttpServerResponse.class));
        return context;
    }

    private static ResourceOperationController controller(ProxyContext context, AsyncTaskExecutor executor) {
        Proxy proxy = mock(Proxy.class);
        when(proxy.getTaskExecutor()).thenReturn(executor);
        return new ResourceOperationController(proxy, context);
    }
}
