package com.epam.aidial.core.server.function;

import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.Upstream;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResponseIdUtil;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.Future;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EncryptedContentWrapFnTest {
    @Test
    void encodesStreamingIdOnceAndLeavesPersistenceToTheController() throws Exception {
        Proxy proxy = mock(Proxy.class);
        ProxyContext context = mock(ProxyContext.class, RETURNS_DEEP_STUBS);
        Model model = new Model();
        model.setName("model");
        model.setUpstreams(List.of(mock(Upstream.class)));
        when(context.getDeployment()).thenReturn(model);
        when(context.getUpstreamRoute().get().getId()).thenReturn("upstream");
        String expected = ResponseIdUtil.createResponseId("model", "original", "upstream");
        AtomicInteger callbacks = new AtomicInteger();
        EncryptedContentWrapFn fn = new EncryptedContentWrapFn(proxy, context, "upstream", id -> {
            assertEquals(expected, id);
            callbacks.incrementAndGet();
            return Future.succeededFuture();
        });
        for (int i = 0; i < 2; i++) {
            JsonNode event = ProxyUtil.MAPPER.readTree("{\"response\":{\"id\":\"original\"}}");
            fn.apply(event);
            assertEquals(expected, event.path("response").path("id").asText());
        }
        assertEquals(1, callbacks.get());
        verify(proxy, never()).getTaskExecutor();
        verify(proxy, never()).getResponseMetadataService();
        verify(proxy, never()).getBackgroundJobService();
    }

    @Test
    void applicationIdHasNoUpstream() throws Exception {
        ProxyContext context = mock(ProxyContext.class, RETURNS_DEEP_STUBS);
        Application application = new Application();
        application.setName("application");
        when(context.getDeployment()).thenReturn(application);
        JsonNode event = ProxyUtil.MAPPER.readTree("{\"response\":{\"id\":\"original\"}}");
        new EncryptedContentWrapFn(mock(Proxy.class), context).apply(event);
        assertEquals(ResponseIdUtil.createResponseId("application", "original"), event.path("response").path("id").asText());
    }

    @Test
    void storedResponseIdIsReusedWhileReasoningItemsKeepTheirAffinity() throws Exception {
        ProxyContext context = mock(ProxyContext.class, RETURNS_DEEP_STUBS);
        Model model = new Model();
        model.setName("model");
        model.setUpstreams(List.of(mock(Upstream.class)));
        when(context.getDeployment()).thenReturn(model);
        String id = ResponseIdUtil.createResponseId("model", "original", "upstream");
        EncryptedContentWrapFn fn = new EncryptedContentWrapFn(mock(Proxy.class), context, id, ResponseIdUtil.decodeResponseId(id));
        JsonNode event = ProxyUtil.MAPPER.readTree("""
                {"response":{"id":"original","output":[{"type":"reasoning","id":"rs-1","encrypted_content":"ciphertext"}]}}
                """);
        fn.apply(event);
        assertEquals(id, event.path("response").path("id").asText());
        JsonNode reasoning = event.path("response").path("output").get(0);
        ResponseIdUtil.DecodedResponseId itemId = ResponseIdUtil.decodeResponseId(reasoning.path("id").asText());
        assertEquals("model", itemId.deploymentName());
        assertEquals("rs-1", itemId.originalId());
        assertEquals("upstream", itemId.upstreamId());
        assertTrue(reasoning.path("encrypted_content").asText().startsWith("dialenc:"));
        assertTrue(reasoning.path("encrypted_content").asText().endsWith(";ciphertext"));
    }
}
