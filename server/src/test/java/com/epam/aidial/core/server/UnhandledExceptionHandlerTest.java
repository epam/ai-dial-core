package com.epam.aidial.core.server;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.vertx.core.VertxException;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class UnhandledExceptionHandlerTest {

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
