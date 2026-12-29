package com.epam.aidial.core.server.proxy.embedded;

import com.epam.aidial.core.server.util.TestEncodings;
import io.vertx.core.Context;
import io.vertx.core.Handler;
import io.vertx.core.MultiMap;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.streams.ReadStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DecodingStreamCoalescingTest {

    private static Vertx vertx;

    @BeforeAll
    static void startVertx() {
        vertx = Vertx.vertx();
    }

    @AfterAll
    static void stopVertx() throws Exception {
        vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test
    void testJoinedGzipMembersProduceOneDecodedChunk() throws Exception {
        List<Buffer> plain = List.of(Buffer.buffer("first member"), Buffer.buffer("second member"));
        byte[] expected = "first membersecond member".getBytes(StandardCharsets.UTF_8);

        assertSingleDecodedChunk(joinedEncoding("gzip-concatenated-joined", plain), expected);
    }

    @Test
    void testHighlyCompressibleGzipProducesOneDecodedChunk() throws Exception {
        byte[] expected = new byte[5 * 1024 * 1024];

        assertSingleDecodedChunk(joinedEncoding("gzip", List.of(Buffer.buffer(expected))), expected);
    }

    private static Buffer joinedEncoding(String encoding, List<Buffer> plain) {
        Buffer compressed = Buffer.buffer();
        TestEncodings.encode(encoding, plain).chunks().forEach(compressed::appendBuffer);
        return compressed;
    }

    @SuppressWarnings("unchecked")
    private void assertSingleDecodedChunk(Buffer compressed, byte[] expected) throws Exception {
        ReadStream<Buffer> source = mock(ReadStream.class);
        AtomicReference<Handler<Buffer>> data = new AtomicReference<>();
        AtomicReference<Handler<Void>> end = new AtomicReference<>();
        when(source.handler(any())).thenAnswer(invocation -> {
            data.set(invocation.getArgument(0));
            return source;
        });
        when(source.endHandler(any())).thenAnswer(invocation -> {
            end.set(invocation.getArgument(0));
            return source;
        });
        Context request = vertx.getOrCreateContext();
        CompletableFuture<Void> checked = new CompletableFuture<>();
        request.runOnContext(ignored -> {
            try {
                DecodingStream stream = DecodingStream.of(MultiMap.caseInsensitiveMultiMap().add(HttpHeaders.CONTENT_ENCODING, "gzip"), source, request);
                try {
                    List<Buffer> callbacks = new ArrayList<>();
                    List<Throwable> failures = new ArrayList<>();
                    AtomicInteger ends = new AtomicInteger();
                    stream.exceptionHandler(failures::add).endHandler(last -> ends.incrementAndGet()).handler(callbacks::add).resume();

                    // Both fixtures are whole compressed bodies delivered in one source event, not arbitrary header chunks.
                    data.get().handle(compressed);
                    assertDecodedChunk(expected, callbacks);
                    assertEquals(0, ends.get(), "a compressed chunk must not end the source prematurely");
                    end.get().handle(null);
                    assertDecodedChunk(expected, callbacks);
                    assertEquals(1, ends.get(), "the decoded stream must end once");
                    assertEquals(List.of(), failures, "the complete compressed body must not fail");
                } finally {
                    stream.close();
                }
                checked.complete(null);
            } catch (Throwable failure) {
                checked.completeExceptionally(failure);
            }
        });
        checked.get(5, TimeUnit.SECONDS);
    }

    private static void assertDecodedChunk(byte[] expected, List<Buffer> callbacks) {
        Buffer content = Buffer.buffer();
        callbacks.forEach(content::appendBuffer);
        assertAll(
                () -> assertEquals(1, callbacks.size(), "one compressed input chunk must produce one decoded callback"),
                () -> assertArrayEquals(expected, content.getBytes(), "coalescing must preserve every decoded byte")
        );
    }
}
