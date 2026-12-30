package com.epam.aidial.core.server.vertx.stream;

import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.data.FileMetadata;
import com.epam.aidial.core.storage.data.ResourceUpload;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.service.ResourceService;
import com.epam.aidial.core.storage.util.EtagHeader;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.vertx.core.AsyncResult;
import io.vertx.core.Context;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@Timeout(60)
class BlobWriteStreamTest {

    private static final int PART_SIZE = BlobWriteStream.MIN_PART_SIZE_BYTES;
    // not a divisor of the part size, so parts end in the middle of a piece
    private static final int PIECE_SIZE = 64 * 1024 + 17;

    private final ResourceService resourceService = mock(ResourceService.class);
    private final ResourceDescriptor resource = mock(ResourceDescriptor.class);
    private final FileMetadata fileMetadata = mock(FileMetadata.class);
    // a fake rather than a mock: it checks each part as it arrives and keeps no data
    private final CheckingUpload upload = new CheckingUpload();

    private final List<Integer> partSizes = Collections.synchronizedList(new ArrayList<>());
    private final List<Integer> mismatchedParts = Collections.synchronizedList(new ArrayList<>());
    private final AtomicInteger activeParts = new AtomicInteger();
    private final AtomicInteger maxActiveParts = new AtomicInteger();
    private final CountDownLatch partStarted = new CountDownLatch(1);
    private final CountDownLatch aborted = new CountDownLatch(1);
    private volatile CountDownLatch partGate = new CountDownLatch(0);
    private volatile IOException partFailure;
    private volatile byte[] expectedContent;
    private volatile int storedLength;

    private Vertx vertx;
    private Context context;
    private AsyncTaskExecutor taskExecutor;

    @BeforeEach
    void setUp() {
        vertx = Vertx.vertx();
        context = vertx.getOrCreateContext();
        taskExecutor = new AsyncTaskExecutor(vertx, new JsonObject());

        when(resourceService.initFileUpload(any(), any(), any(), any())).thenReturn(upload);
        when(resourceService.finishFileUpload(any(), any(), any())).thenReturn(fileMetadata);
        when(resourceService.putFile(any(), any(), any(), any(), any())).thenReturn(fileMetadata);
    }

    @AfterEach
    void tearDown() throws Exception {
        try {
            vertx.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
        } finally {
            // the inline mock maker keeps every spy and mock, with its recorded calls, until cleared
            Mockito.framework().clearInlineMocks();
        }
    }

    @Test
    void testDrainHandlerRegisteredBeforeFirstWrite() throws Exception {
        // Vert.x 4.5.37+ pipes register the drain handler before the first write
        byte[] content = expectContent(3 * PART_SIZE + 12_345);
        BlobWriteStream stream = onContext(this::createStream);
        ContentWriter writer = onContext(() -> {
            ContentWriter contentWriter = new ContentWriter(stream, content, true);
            stream.drainHandler(contentWriter::handleDrain);
            contentWriter.writeMore();
            return contentWriter;
        });

        await(writer.written.future());
        await(onContext(stream::end));

        assertStoredContent();
        assertEquals(4, partSizes.size());
        assertTrue(partSizes.subList(0, 3).stream().allMatch(size -> size >= PART_SIZE), () -> "part sizes: " + partSizes);
        assertEquals(1, maxActiveParts.get());
        assertSame(fileMetadata, onContext(stream::getMetadata));
        verify(resourceService).initFileUpload(any(), any(), any(), any());
        verify(resourceService).finishFileUpload(any(), any(), any());
    }

    @Test
    void testKeepsWritingWhilePartUploads() throws Exception {
        byte[] content = expectContent(3 * PART_SIZE + 12_345);
        BlobWriteStream stream = onContext(this::createStream);
        ContentWriter writer = onContext(() -> {
            ContentWriter contentWriter = new ContentWriter(stream, content, false);
            contentWriter.writeMore();
            return contentWriter;
        });
        await(writer.written.future());

        // what arrived while the first part was uploading goes out as the next part, before the stream ends
        waitFor(() -> partSizes.size() == 2);
        await(onContext(stream::end));

        assertStoredContent();
        assertEquals(2, partSizes.size());
        assertEquals(1, maxActiveParts.get());
        verify(resourceService).finishFileUpload(any(), any(), any());
    }

    @Test
    void testEndWaitsForThePartInFlight() throws Exception {
        partGate = new CountDownLatch(1);
        byte[] content = expectContent(2 * PART_SIZE + 12_345);
        BlobWriteStream stream = onContext(this::createStream);
        Future<Void> ended = onContext(() -> {
            new ContentWriter(stream, content, false).writeMore();
            return stream.end();
        });

        assertTrue(partStarted.await(10, TimeUnit.SECONDS));
        verify(resourceService, after(300).never()).finishFileUpload(any(), any(), any());
        partGate.countDown();
        await(ended);

        // the rest, buffered while the first part was uploading, is the last part
        assertStoredContent();
        assertEquals(2, partSizes.size());
        assertEquals(1, maxActiveParts.get());
        verify(resourceService).finishFileUpload(any(), any(), any());
    }

    @Test
    void testSmallFileIsStoredAsRegularBlob() throws Exception {
        byte[] content = expectContent(3 * PIECE_SIZE);
        BlobWriteStream stream = onContext(this::createStream);
        ContentWriter writer = onContext(() -> {
            ContentWriter contentWriter = new ContentWriter(stream, content, true);
            stream.drainHandler(contentWriter::handleDrain);
            contentWriter.writeMore();
            return contentWriter;
        });

        await(writer.written.future());
        await(onContext(stream::end));

        ArgumentCaptor<byte[]> body = ArgumentCaptor.forClass(byte[].class);
        verify(resourceService).putFile(any(), body.capture(), any(), any(), any());
        verify(resourceService, never()).initFileUpload(any(), any(), any(), any());
        assertArrayEquals(content, body.getValue());
        assertSame(fileMetadata, onContext(stream::getMetadata));
    }

    @Test
    void testFailedPartFailsTheStreamAndAbortsTheUpload() throws Exception {
        partFailure = new IOException("storage is down");
        byte[] content = expectContent(2 * PART_SIZE);
        List<Throwable> streamErrors = Collections.synchronizedList(new ArrayList<>());
        BlobWriteStream stream = onContext(this::createStream);
        ContentWriter writer = onContext(() -> {
            stream.exceptionHandler(streamErrors::add);
            ContentWriter contentWriter = new ContentWriter(stream, content, true);
            contentWriter.writeMore();
            return contentWriter;
        });

        ExecutionException writeError = assertThrows(ExecutionException.class, () -> await(writer.written.future()));
        assertSame(partFailure, writeError.getCause());
        ExecutionException endError = assertThrows(ExecutionException.class, () -> await(onContext(stream::end)));
        assertSame(partFailure, endError.getCause());

        onContext(() -> {
            stream.abortUpload(partFailure);
            return null;
        });

        assertTrue(aborted.await(10, TimeUnit.SECONDS));
        verify(resourceService, never()).finishFileUpload(any(), any(), any());
        assertEquals(List.of(partFailure), streamErrors);
    }

    private BlobWriteStream createStream() {
        return new BlobWriteStream(taskExecutor, resourceService, resource, EtagHeader.ANY, "application/octet-stream");
    }

    private byte[] expectContent(int length) {
        // a lost or duplicated range shifts the pattern, so it cannot go unnoticed
        byte[] content = new byte[length];
        for (int i = 0; i < length; i++) {
            content[i] = (byte) (i % 251);
        }
        expectedContent = content;
        return content;
    }

    private void assertStoredContent() {
        assertEquals(List.of(), mismatchedParts, () -> "part sizes: " + partSizes);
        assertEquals(expectedContent.length, storedLength);
    }

    private <T> T onContext(Supplier<T> action) throws Exception {
        CompletableFuture<T> result = new CompletableFuture<>();
        context.runOnContext(ignore -> {
            try {
                result.complete(action.get());
            } catch (Throwable error) {
                result.completeExceptionally(error);
            }
        });
        return result.get(30, TimeUnit.SECONDS);
    }

    private static <T> T await(Future<T> future) throws Exception {
        return future.toCompletionStage().toCompletableFuture().get(30, TimeUnit.SECONDS);
    }

    private static void waitFor(Supplier<Boolean> condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!condition.get()) {
            assertTrue(System.nanoTime() < deadline, "condition not met in time");
            Thread.sleep(10);
        }
    }

    /**
     * Checks each part against the expected content as it arrives and keeps no data; the stream uploads parts one at
     * a time, which {@code maxActiveParts} confirms.
     */
    private final class CheckingUpload extends ResourceUpload {

        private CheckingUpload() {
            super(null, null, "application/octet-stream", Map.of(), "temp");
        }

        @Override
        public void addChunk(ByteBuf part) throws IOException {
            int active = activeParts.incrementAndGet();
            maxActiveParts.accumulateAndGet(active, Math::max);
            try {
                partStarted.countDown();
                if (!partGate.await(30, TimeUnit.SECONDS)) {
                    throw new IOException("part gate was not opened");
                }
                if (partFailure != null) {
                    throw partFailure;
                }
                // widens the window in which writes and the end of the stream can overlap the upload
                Thread.sleep(50);
                checkPart(part);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException();
            } finally {
                activeParts.decrementAndGet();
            }
        }

        private void checkPart(ByteBuf part) {
            int length = part.readableBytes();
            int offset = storedLength;
            boolean matches = offset + length <= expectedContent.length
                    && ByteBufUtil.equals(part, part.readerIndex(), Unpooled.wrappedBuffer(expectedContent), offset, length);
            if (!matches) {
                mismatchedParts.add(partSizes.size());
            }
            partSizes.add(length);
            storedLength = offset + length;
        }

        @Override
        public void abort() {
            aborted.countDown();
        }
    }

    /**
     * Writes the content in pieces on the stream's context, the way a pipe does; when asked to, it pauses while the
     * write queue is full and continues on drain.
     */
    private static final class ContentWriter {
        private final BlobWriteStream stream;
        private final byte[] content;
        private final boolean pauseWhenFull;
        private final Promise<Void> written = Promise.promise();
        private int offset;
        private boolean paused;

        private ContentWriter(BlobWriteStream stream, byte[] content, boolean pauseWhenFull) {
            this.stream = stream;
            this.content = content;
            this.pauseWhenFull = pauseWhenFull;
        }

        private void handleDrain(Void ignore) {
            if (paused) {
                paused = false;
                writeMore();
            }
        }

        private void writeMore() {
            while (offset < content.length) {
                int length = Math.min(PIECE_SIZE, content.length - offset);
                stream.write(Buffer.buffer(Arrays.copyOfRange(content, offset, offset + length)), this::handleWriteResult);
                offset += length;
                if (written.future().isComplete()) {
                    return;
                }
                if (pauseWhenFull && stream.writeQueueFull()) {
                    paused = true;
                    stream.drainHandler(this::handleDrain);
                    return;
                }
            }
            written.tryComplete();
        }

        private void handleWriteResult(AsyncResult<Void> result) {
            if (result.failed()) {
                written.tryFail(result.cause());
            }
        }
    }
}
