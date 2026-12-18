package com.epam.aidial.core.server.vertx.stream;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.epam.aidial.core.server.function.BaseResponseFunction;
import com.epam.aidial.core.server.sse.SseParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.streams.ReadStream;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

public class BufferingReadStreamTest {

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

    @Test
    @SuppressWarnings("unchecked")
    public void testFunctionHoldsBackAndAddsEvents() {
        BaseResponseFunction expanding = new BaseResponseFunction(null, null) {
            private JsonNode last;

            @Override
            public Future<JsonNode> apply(JsonNode tree) {
                last = tree;
                return Future.succeededFuture(tree);
            }

            @Override
            public List<JsonNode> expand(JsonNode result) {
                return switch (last.path("type").asText()) {
                    case "held" -> List.of();
                    case "done" -> List.of(JsonNodeFactory.instance.objectNode().put("type", "added"), result);
                    default -> super.expand(result);
                };
            }
        };
        List<String> seen = new ArrayList<>();
        BaseResponseFunction next = new BaseResponseFunction(null, null) {
            @Override
            public Future<JsonNode> apply(JsonNode tree) {
                seen.add(tree.path("type").asText());
                return Future.succeededFuture(tree);
            }
        };
        ReadStream<Buffer> upstream = mock(ReadStream.class);
        BufferingReadStream stream = new BufferingReadStream(upstream, 16, new BufferingReadStream.BaseEventListener(List.of(expanding, next)));
        List<Buffer> received = new ArrayList<>();
        stream.handler(received::add);
        ArgumentCaptor<Handler<Buffer>> chunkHandler = ArgumentCaptor.forClass(Handler.class);
        verify(upstream).handler(chunkHandler.capture());

        chunkHandler.getValue().handle(Buffer.buffer("event: held\ndata: {\"type\":\"held\"}\n\n"
                + "event: done\ndata: {\"type\":\"done\"}\n\n"
                + "data: {\"type\":\"plain\"}\n\n"));

        assertEquals(List.of("added", "done", "plain"), seen);
        assertEquals("event: added\ndata: {\"type\":\"added\"}\n\n"
                + "event: done\ndata: {\"type\":\"done\"}\n\n"
                + "data: {\"type\":\"plain\"}\n\n", received.stream().map(Buffer::toString).reduce("", String::concat));
    }
}
