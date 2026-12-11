package com.epam.aidial.core.server.function;

import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.ResponseMetadata;
import com.epam.aidial.core.server.service.ResponseMetadataService;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResponseIdUtil;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import io.vertx.core.Future;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SaveResponseMetadataFnTest {
    @Test
    void capturesOuterRequestMetadataAndSavesOnceAcrossStreamingEvents() throws Exception {
        Proxy proxy = mock(Proxy.class);
        ProxyContext context = mock(ProxyContext.class);
        ResponseMetadataService service = mock(ResponseMetadataService.class);
        AsyncTaskExecutor executor = mock(AsyncTaskExecutor.class);
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        when(context.getUserId()).thenReturn("owner");
        when(proxy.getResponseMetadataService()).thenReturn(service);
        when(proxy.getTaskExecutor()).thenReturn(executor);
        when(executor.submit(any())).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });
        SaveResponseMetadataFn fn = new SaveResponseMetadataFn(proxy, context, "outer-model", true);
        String id = ResponseIdUtil.createResponseId("serving-model", "original", "upstream");
        fn.apply(ProxyUtil.MAPPER.readTree("{\"response\":{\"id\":\"" + id + "\"}}"));
        fn.apply(ProxyUtil.MAPPER.readTree("{\"response\":{\"id\":\"" + id + "\"}}"));
        fn.save(id);
        verify(service).saveMetadata(id, ResponseMetadata.builder()
                .deploymentName("outer-model").initiatorBucket("Users/owner/").build());
    }

    @Test
    void interceptorHopsNeverSaveMetadata() {
        Proxy proxy = mock(Proxy.class);
        ProxyContext context = mock(ProxyContext.class);
        ApiKeyData apiKey = new ApiKeyData();
        apiKey.setPerRequestKey("interceptor-key");
        apiKey.setInterceptors(List.of("interceptor"));
        apiKey.setInterceptorIndex(0);
        when(context.getApiKeyData()).thenReturn(apiKey);
        new SaveResponseMetadataFn(proxy, context, "model", true)
                .save(ResponseIdUtil.createResponseId("model", "original"));
        verify(proxy, never()).getResponseMetadataService();
        verify(proxy, never()).getTaskExecutor();
    }

    @Test
    void statelessRequestsNeverSaveMetadata() {
        Proxy proxy = mock(Proxy.class);
        ProxyContext context = mock(ProxyContext.class);
        new SaveResponseMetadataFn(proxy, context, "model", false)
                .save(ResponseIdUtil.createResponseId("model", "original"));
        verify(proxy, never()).getResponseMetadataService();
        verify(proxy, never()).getTaskExecutor();
    }

    @Test
    void metadataSaveFailureIsPropagatedToTheResponseHandler() {
        Proxy proxy = mock(Proxy.class);
        ProxyContext context = mock(ProxyContext.class);
        AsyncTaskExecutor executor = mock(AsyncTaskExecutor.class);
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        when(context.getUserId()).thenReturn("owner");
        when(proxy.getTaskExecutor()).thenReturn(executor);
        when(executor.submit(any())).thenReturn(Future.failedFuture("storage unavailable"));
        Future<Void> saved = new SaveResponseMetadataFn(proxy, context, "model", true)
                .save(ResponseIdUtil.createResponseId("model", "original"));
        assertTrue(saved.failed());
    }
}
