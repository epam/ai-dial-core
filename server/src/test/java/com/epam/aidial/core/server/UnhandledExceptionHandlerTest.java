package com.epam.aidial.core.server;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.vertx.core.Vertx;
import io.vertx.core.VertxException;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServerRequest;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class UnhandledExceptionHandlerTest {

    @Test
    void testClosedConnectionDoesNotLogRequestPath() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(UnhandledExceptionHandler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        Vertx vertx = Vertx.vertx();
        try {
            ProxyContext context = mock(ProxyContext.class);
            HttpServerRequest request = mock(HttpServerRequest.class);
            when(context.getRequest()).thenReturn(request);
            when(request.method()).thenReturn(HttpMethod.GET);
            when(request.path()).thenReturn("/v1/files/bucket/private-name.txt");
            CompletableFuture<Void> completed = new CompletableFuture<>();
            vertx.runOnContext(ignored -> {
                try {
                    ContextManager.setProxyContext(context);
                    new UnhandledExceptionHandler().handle(new VertxException("Connection was closed", true));
                    completed.complete(null);
                } catch (Throwable error) {
                    completed.completeExceptionally(error);
                }
            });
            completed.get(10, TimeUnit.SECONDS);
            verify(request, never()).path();
            String message = appender.list.get(0).getFormattedMessage();
            assertTrue(message.contains("Method: GET"));
            assertFalse(message.contains("private-name.txt"));
        } finally {
            logger.detachAppender(appender);
            vertx.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void testClosedConnectionIsInfoAndOtherErrorsStayErrors() {
        Logger logger = (Logger) LoggerFactory.getLogger(UnhandledExceptionHandler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            UnhandledExceptionHandler handler = new UnhandledExceptionHandler();
            handler.handle(new VertxException("Connection was closed", true));
            handler.handle(new IOException("recvAddress(..) failed: Connection reset by peer"));
            handler.handle(new IllegalStateException("wrapped", new IOException("Connection reset by peer")));
            handler.handle(new IllegalStateException("boom"));
        } finally {
            logger.detachAppender(appender);
        }

        List<Level> levels = appender.list.stream().map(ILoggingEvent::getLevel).toList();
        assertEquals(List.of(Level.INFO, Level.INFO, Level.INFO, Level.ERROR), levels);
    }
}
