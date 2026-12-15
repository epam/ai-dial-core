package com.epam.aidial.core.server.vertx.stream;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.epam.aidial.core.server.function.BaseResponseFunction;
import com.epam.aidial.core.server.sse.SseParser;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.Handler;
import io.vertx.core.Promise;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.streams.ReadStream;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class BufferingReadStreamTest {

    @Test
    @SuppressWarnings("unchecked")
    public void testEventProcessingRemainsPendingAfterUpstreamError() {
        ReadStream<Buffer> upstream = mock(ReadStream.class);
        Promise<JsonNode> transformation = Promise.promise();
        BaseResponseFunction function = mock(BaseResponseFunction.class);
        when(function.apply(any())).thenReturn(transformation.future());
        BufferingReadStream stream = new BufferingReadStream(upstream, 16,
                new BufferingReadStream.BaseEventListener(List.of(function)));
        stream.handler(ignored -> { });
        ArgumentCaptor<Handler<Buffer>> chunks = ArgumentCaptor.forClass(Handler.class);
        ArgumentCaptor<Handler<Throwable>> errors = ArgumentCaptor.forClass(Handler.class);
        verify(upstream).handler(chunks.capture());
        verify(upstream).exceptionHandler(errors.capture());
        chunks.getValue().handle(Buffer.buffer("data: {}\n\n"));
        errors.getValue().handle(new IOException("connection reset"));

        assertTrue(stream.endStreamFuture().failed());
        assertFalse(stream.eventProcessingFuture().isComplete());
        transformation.fail("registration failed");
        assertTrue(stream.eventProcessingFuture().isComplete());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testChunkAfterErrorIsIgnored() {
        ReadStream<Buffer> upstream = mock(ReadStream.class);
        BufferingReadStream stream = new BufferingReadStream(upstream, 16, new BufferingReadStream.BaseEventListener(List.of()));
        List<Buffer> received = new ArrayList<>();
        stream.handler(received::add);
        ArgumentCaptor<Handler<Buffer>> chunkHandler = ArgumentCaptor.forClass(Handler.class);
        ArgumentCaptor<Handler<Throwable>> exceptionHandler = ArgumentCaptor.forClass(Handler.class);
        verify(upstream).handler(chunkHandler.capture());
        verify(upstream).exceptionHandler(exceptionHandler.capture());

        Logger logger = (Logger) LoggerFactory.getLogger(SseParser.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            chunkHandler.getValue().handle(Buffer.buffer("data: a\n\n"));
            exceptionHandler.getValue().handle(new IOException("connection reset"));
            chunkHandler.getValue().handle(Buffer.buffer("data: b\n\n"));

            assertEquals(1, received.size());
            assertEquals("data: a\n\n", stream.getContent().toString());
            assertTrue(appender.list.isEmpty(), appender.list::toString);
        } finally {
            logger.detachAppender(appender);
        }
    }
}
