package com.epam.aidial.core.server.vertx.stream;

import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.blobstore.BlobStorageUtil;
import com.epam.aidial.core.storage.data.FileMetadata;
import com.epam.aidial.core.storage.data.ResourceUpload;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.service.ResourceService;
import com.epam.aidial.core.storage.util.EtagHeader;
import io.vertx.core.AsyncResult;
import io.vertx.core.Context;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.streams.WriteStream;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

/**
 * Implementation of vertx {@link io.vertx.core.streams.WriteStream} that handles data chunks (from {@link io.vertx.core.streams.ReadStream}) and writes them to the blob storage.
 * If file content is bigger than 5MB - multipart upload will be used.
 * Chunk size can be configured via {@link #setWriteQueueMaxSize(int)} method, but should be no less than 5 MB according to the s3 specification.
 * If any exception is caught in between - multipart upload will be aborted.
 *
 * <p>The stream state is confined to the event loop of the context the stream is created on: {@link #write} runs there,
 * and the completion of every storage task comes back there. A storage task only gets a part it owns, and at most
 * one part is uploaded at a time.
 */
@Slf4j
public class BlobWriteStream implements WriteStream<Buffer> {

    public static final int MIN_PART_SIZE_BYTES = 5 * 1024 * 1024;

    private final AsyncTaskExecutor taskExecutor;
    private final ResourceService resourceService;
    private final ResourceDescriptor resource;
    private final EtagHeader etag;
    private final String contentType;
    private final String author;
    private final Context context;

    private Buffer chunkBuffer = Buffer.buffer();
    private volatile int chunkSize = MIN_PART_SIZE_BYTES;
    private ResourceUpload resourceUpload;
    private boolean flushing;
    private boolean ended;
    private Future<Void> lastFlush = Future.succeededFuture();
    @Getter
    private FileMetadata metadata;

    private Throwable exception;

    private volatile Handler<Throwable> errorHandler;

    // set by the pipe, which may run on another thread
    private volatile Handler<Void> drainHandler;

    public BlobWriteStream(AsyncTaskExecutor taskExecutor,
                           ResourceService resourceService,
                           ResourceDescriptor resource,
                           EtagHeader etag,
                           String contentType) {
        this(taskExecutor, resourceService, resource, etag, contentType, null);
    }

    public BlobWriteStream(AsyncTaskExecutor taskExecutor,
                           ResourceService resourceService,
                           ResourceDescriptor resource,
                           EtagHeader etag,
                           String contentType,
                           String author) {
        this.taskExecutor = taskExecutor;
        this.resourceService = resourceService;
        this.resource = resource;
        this.etag = etag;
        this.contentType = contentType != null ? contentType : BlobStorageUtil.getContentType(resource.getName());
        this.author = author;
        this.context = Vertx.currentContext();
    }

    @Override
    public WriteStream<Buffer> exceptionHandler(Handler<Throwable> handler) {
        this.errorHandler = handler;
        return this;
    }

    @Override
    public Future<Void> write(Buffer data) {
        Promise<Void> promise = Promise.promise();
        write(data, promise);
        return promise.future();
    }

    @Override
    public void write(Buffer data, Handler<AsyncResult<Void>> handler) {
        if (exception != null) {
            handler.handle(Future.failedFuture(exception));
            return;
        }

        chunkBuffer.appendBuffer(data);
        if (!flushing && chunkBuffer.length() > chunkSize) {
            flush();
        }

        handler.handle(Future.succeededFuture());
    }

    /**
     * Hands the buffered data over to a storage task as the next part and starts collecting into a new buffer.
     */
    private void flush() {
        Buffer part = chunkBuffer;
        chunkBuffer = Buffer.buffer();
        flushing = true;
        lastFlush = startUpload()
                .compose(upload -> taskExecutor.submit(() -> {
                    upload.addChunk(part.getByteBuf());
                    return null;
                }))
                .<Void>mapEmpty()
                .andThen(this::handleFlushResult);
    }

    private Future<ResourceUpload> startUpload() {
        if (resourceUpload != null) {
            return Future.succeededFuture(resourceUpload);
        }
        return taskExecutor.submit(() -> resourceService.initFileUpload(resource, contentType, etag, author))
                .onSuccess(upload -> resourceUpload = upload);
    }

    private void handleFlushResult(AsyncResult<Void> result) {
        flushing = false;
        if (result.failed()) {
            // nothing more is uploaded: the next write fails, and the pipe aborts the upload
            exception = result.cause();
            chunkBuffer = Buffer.buffer();
        } else if (!ended && chunkBuffer.length() > chunkSize) {
            flush();
            return;
        }

        Handler<Void> handler = drainHandler;
        if (handler != null) {
            handler.handle(null);
        }
    }

    @Override
    public void end(Handler<AsyncResult<Void>> handler) {
        context.runOnContext(ignore -> {
            ended = true;
            Future<Void> result = lastFlush.transform(flushResult -> finishUpload())
                    .map(fileMetadata -> {
                        metadata = fileMetadata;
                        return null;
                    });
            if (handler != null) {
                result.onComplete(handler);
            }
        });
    }

    private Future<FileMetadata> finishUpload() {
        if (exception != null) {
            return Future.failedFuture(exception);
        }

        Buffer lastChunk = chunkBuffer;
        ResourceUpload upload = resourceUpload;
        return taskExecutor.submit(() -> {
            if (upload == null) {
                log.info("Resource is too small for multipart upload, sending as a regular blob");
                return resourceService.putFile(resource, lastChunk.getBytes(), etag, contentType, author);
            }

            if (lastChunk.length() != 0) {
                upload.addChunk(lastChunk.getByteBuf());
            }

            FileMetadata fileMetadata = resourceService.finishFileUpload(resource, upload, etag);
            log.info("Multipart upload committed, bytes handled {}", upload.getContentLength());
            return fileMetadata;
        });
    }

    @Override
    public WriteStream<Buffer> setWriteQueueMaxSize(int maxSize) {
        assert maxSize > MIN_PART_SIZE_BYTES;
        chunkSize = maxSize;
        return this;
    }

    @Override
    public boolean writeQueueFull() {
        return flushing;
    }

    @Override
    public WriteStream<Buffer> drainHandler(Handler<Void> handler) {
        this.drainHandler = handler;
        return this;
    }

    public void abortUpload(Throwable ex) {
        context.runOnContext(ignore -> lastFlush.onComplete(flushResult -> {
            ResourceUpload upload = resourceUpload;
            if (upload != null) {
                taskExecutor.submit(() -> {
                    upload.abort();
                    return null;
                }).onFailure(error -> log.warn("Failed to abort multipart upload", error));
            }
        }));
        Handler<Throwable> handler = errorHandler;
        if (handler != null) {
            handler.handle(ex);
        }

        log.warn("Multipart upload aborted", ex);
    }
}
