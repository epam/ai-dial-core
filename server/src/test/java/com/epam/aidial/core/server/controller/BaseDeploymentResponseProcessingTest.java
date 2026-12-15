package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.function.CollectResponseAttachmentsFn;
import com.epam.aidial.core.server.proxy.ProxyResponse;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BaseDeploymentResponseProcessingTest {
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @SuppressWarnings("unchecked")
    void brokenStreamWaitsForBackgroundRegistration(boolean recorded) throws Exception {
        ProxyContext context = mock(ProxyContext.class);
        Proxy proxy = mock(Proxy.class, RETURNS_DEEP_STUBS);
        Promise<Boolean> registration = Promise.promise();
        when(context.isBackgroundJob()).thenReturn(true);
        when(context.getBackgroundJobRegistration()).thenReturn(registration.future());
        when(proxy.getLogStore().isErrorRowsEnabled()).thenReturn(true);
        when(proxy.getTokenStatsTracker().readSecuredBelow(context)).thenReturn(Future.succeededFuture());
        BaseDeploymentPostController controller = new BaseDeploymentPostController(proxy, context);
        var method = BaseDeploymentPostController.class.getDeclaredMethod("saveBrokenStreamRow");
        method.setAccessible(true);
        Future<Void> completion = (Future<Void>) method.invoke(controller);

        assertFalse(completion.isComplete());
        verify(proxy.getLogStore(), never()).saveErrorRow(context);
        registration.complete(recorded);
        assertTrue(completion.succeeded());
        if (recorded) {
            verify(proxy.getLogStore(), never()).saveErrorRow(context);
        } else {
            verify(proxy.getLogStore()).saveErrorRow(context);
        }
    }

    @Test
    void non200ResponseSkipsJsonParsingAndAttachmentCollection() {
        ProxyContext context = mock(ProxyContext.class);
        ProxyResponse response = mock(ProxyResponse.class);
        when(context.getProxyResponse()).thenReturn(response);
        when(response.statusCode()).thenReturn(400);
        CollectResponseAttachmentsFn attachments = mock(CollectResponseAttachmentsFn.class);
        BaseDeploymentPostController controller = new BaseDeploymentPostController(mock(Proxy.class), context);
        assertTrue(controller.collectResponseAttachments(Buffer.buffer("not JSON"), attachments).succeeded());
        verify(attachments, never()).apply(any());
    }

    @Test
    void non200StreamDoesNotCreateTransformationOrAttachmentListener() {
        ProxyContext context = mock(ProxyContext.class);
        ProxyResponse response = mock(ProxyResponse.class, RETURNS_DEEP_STUBS);
        when(response.statusCode()).thenReturn(500);
        AtomicInteger listeners = new AtomicInteger();
        BaseDeploymentPostController controller = new BaseDeploymentPostController(mock(Proxy.class), context);
        controller.createResponseStream(response, () -> {
            listeners.incrementAndGet();
            return new ResponsesSseListener(List.of());
        });
        assertEquals(0, listeners.get());
    }

    @Test
    void successfulStreamCreatesItsListener() {
        ProxyContext context = mock(ProxyContext.class);
        when(context.isStreamingRequest()).thenReturn(true);
        ProxyResponse response = mock(ProxyResponse.class, RETURNS_DEEP_STUBS);
        when(response.statusCode()).thenReturn(200);
        when(response.getHeader(HttpHeaders.CONTENT_TYPE)).thenReturn("text/event-stream");
        AtomicInteger listeners = new AtomicInteger();
        BaseDeploymentPostController controller = new BaseDeploymentPostController(mock(Proxy.class), context);
        controller.createResponseStream(response, () -> {
            listeners.incrementAndGet();
            return new ResponsesSseListener(List.of());
        });
        assertEquals(1, listeners.get());
    }
}
