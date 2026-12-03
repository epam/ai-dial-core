package com.epam.aidial.core.server.proxy.embedded;

import com.epam.aidial.core.plugin.Response;
import io.vertx.core.Context;
import io.vertx.core.Handler;
import io.vertx.core.MultiMap;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.impl.ContextInternal;
import io.vertx.core.impl.VertxInternal;
import io.vertx.core.streams.ReadStream;
import lombok.SneakyThrows;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class EmbeddedProxyResponseTest {

    @Test
    @SneakyThrows
    @SuppressWarnings("unchecked")
    void testCoreHandlersRunOnTheRequestContextWhicheverContextThePluginEmitsOn() {
        Vertx vertx = Vertx.vertx();
        try {
            ContextInternal request = ((ContextInternal) vertx.getOrCreateContext()).duplicate();
            // the plugin's context: the same event loop, another class loader
            ContextInternal plugin = ((VertxInternal) vertx).createEventLoopContext(request.nettyEventLoop(), null,
                    new ClassLoader(getClass().getClassLoader()) { });
            ReadStream<Buffer> body = mock(ReadStream.class);
            CompletableFuture<Handler<Buffer>> data = new CompletableFuture<>();
            CompletableFuture<Handler<Void>> end = new CompletableFuture<>();
            when(body.handler(any())).thenAnswer(invocation -> {
                data.complete(invocation.getArgument(0));
                return body;
            });
            when(body.endHandler(any())).thenAnswer(invocation -> {
                end.complete(invocation.getArgument(0));
                return body;
            });
            Response answer = mock(Response.class);
            when(answer.headers()).thenReturn(MultiMap.caseInsensitiveMultiMap());
            when(answer.body()).thenReturn(body);
            List<Object> seen = new CopyOnWriteArrayList<>();
            EmbeddedProxyResponse response = new EmbeddedProxyResponse(answer, request, () -> { });
            response.handler(chunk -> seen.add(contextAndLoader()));
            response.endHandler(ignored -> seen.add(contextAndLoader()));

            CompletableFuture<Void> emitted = new CompletableFuture<>();
            plugin.runOnContext(ignored -> {
                data.join().handle(Buffer.buffer("chunk"));
                end.join().handle(null);
                emitted.complete(null);
            });
            emitted.get(5, TimeUnit.SECONDS);

            List<Object> expected = List.of(request, request.classLoader());
            assertEquals(List.of(expected, expected), seen);
        } finally {
            vertx.close();
        }
    }

    private static List<Object> contextAndLoader() {
        Context current = Vertx.currentContext();
        return List.of(current, Thread.currentThread().getContextClassLoader());
    }
}
