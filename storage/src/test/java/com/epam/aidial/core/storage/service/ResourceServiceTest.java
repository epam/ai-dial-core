package com.epam.aidial.core.storage.service;

import com.epam.aidial.core.storage.FileUtil;
import com.epam.aidial.core.storage.blobstore.BlobStorage;
import com.epam.aidial.core.storage.blobstore.Storage;
import com.epam.aidial.core.storage.data.FileMetadata;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.data.UserMetadata;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.util.EtagHeader;
import com.epam.aidial.core.storage.util.RedisUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.SneakyThrows;
import org.apache.commons.lang3.tuple.Pair;
import org.jclouds.ContextBuilder;
import org.jclouds.blobstore.BlobStoreContext;
import org.jclouds.blobstore.domain.Blob;
import org.jclouds.blobstore.domain.MutableBlobMetadata;
import org.jclouds.io.MutableContentMetadata;
import org.jclouds.io.Payload;
import org.jclouds.io.payloads.ByteArrayPayload;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockito.AdditionalAnswers;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;
import org.redisson.Redisson;
import org.redisson.api.RMap;
import org.redisson.api.RTopic;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisException;
import org.redisson.client.codec.Codec;
import org.redisson.config.Config;
import redis.embedded.RedisServer;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.file.FileSystemException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ResourceServiceTest {

    private RedisServer server;
    private RedissonClient client;
    private ResourceService service;
    private ResourceService.Settings settings;
    private BlobStorage storage;
    private BlobStorage realStorage;
    private Path testDir;

    @BeforeEach
    void init() throws IOException {
        try {
            server = RedisServer.newRedisServer()
                    .port(16371)
                    .bind("127.0.0.1")
                    .setting("maxmemory 8M")
                    .setting("maxmemory-policy volatile-lfu")
                    .build();
            server.start();

            Config config = new Config();
            config.useSingleServer().setAddress("redis://localhost:16371");

            client = Redisson.create(config);

            testDir = FileUtil.baseTestPath(ResourceServiceTest.class);
            FileUtil.deleteDir(testDir);
            FileUtil.createDir(testDir.resolve("test"));
            ObjectMapper mapper = new ObjectMapper();
            // the path must be JSON-encoded, otherwise a Windows path breaks parsing on its backslashes
            String blobStorageConfig = """
                    {
                        "bucket": "test",
                        "provider": "filesystem",
                        "identity": "access-key",
                        "credential": "secret-key",
                        "prefix": "test-2",
                        "overrides": {
                          "jclouds.filesystem.basedir": %s
                        }
                      }
                    """.formatted(mapper.writeValueAsString(testDir.toString()));
            Storage storageConfig = mapper.readValue(blobStorageConfig, Storage.class);
            realStorage = new BlobStorage(storageConfig);
            storage = File.separatorChar == '\\' ? createStorageSpy(realStorage) : realStorage;

            TimerService timerService = Mockito.mock(TimerService.class);
            LockService lockService = new LockService(client, null);

            String serviceConfig = """
                    {
                     "maxSize" : 67108864,
                     "maxSizeToCache": 1048576,
                     "syncPeriod": 60000,
                     "syncDelay": 120000,
                     "syncBatch": 4096,
                     "cacheExpiration": 300000,
                     "compressionMinSize": 256,
                     "heartbeatPeriod": 60000
                    }
                    """;
            settings = mapper.readValue(serviceConfig, ResourceService.Settings.class);
            service = new ResourceService(timerService, client, storage, lockService, settings, null);
        } catch (Throwable e) {
            destroy();
            throw e;
        }
    }

    @AfterEach
    void destroy() throws IOException {
        try {
            if (client != null) {
                client.shutdown();
            }
            if (realStorage != null) {
                storage = realStorage;
                realStorage.close();
            }
        } finally {
            if (server != null) {
                server.stop();
            }
            FileUtil.deleteDir(testDir);
        }
    }

    @Test
    public void testListResources() {
        byte[] body = "1234567890".getBytes();
        ResourceDescriptor resourceDescriptor = new ResourceDescriptor(ResourceTypes.APPLICATION, null, List.of(), "public", "public/", true);
        String path = resourceDescriptor.getAbsoluteFilePath();
        for (int i = 0; i < 589; i++) {
            storage.store(path + "/" + "app_" + i, "application/octet-stream", null, Map.of("author", "user"), body);
        }
        List<Pair<ResourceItemMetadata, String>> result = service.listResources(resourceDescriptor, resourceFolderMetadata -> {
        });
        assertNotNull(result);
        assertEquals(589, result.size());
        TreeSet<Integer> ids = new TreeSet<>();
        for (var item : result) {
            String name = item.getKey().getName();
            assertEquals("user", item.getKey().getAuthor());
            int id = Integer.parseInt(name.substring(name.indexOf('_') + 1));
            ids.add(id);
        }
        assertEquals(589, ids.size());
        assertEquals(0, ids.getFirst());
        assertEquals(588, ids.getLast());

        // previous resources should be already in Redis
        // but these resources are missed
        for (int i = 589; i < 700; i++) {
            storage.store(path + "/" + "app_" + i, "application/octet-stream", null, Map.of("author", "user"), body);
        }

        result = service.listResources(resourceDescriptor, resourceFolderMetadata -> {
        });
        assertNotNull(result);
        assertEquals(700, result.size());

        ids = new TreeSet<>();
        for (var item : result) {
            String name = item.getKey().getName();
            assertEquals("user", item.getKey().getAuthor());
            int id = Integer.parseInt(name.substring(name.indexOf('_') + 1));
            ids.add(id);
        }
        assertEquals(700, ids.size());
        assertEquals(0, ids.getFirst());
        assertEquals(699, ids.getLast());
    }


    @Test
    public void testEncode() {
        assertNull(ResourceService.encode(null));
        assertEquals("", ResourceService.encode(""));
        assertEquals("base58_24SWdWXor", ResourceService.encode("{abñ}"));
    }

    @Test
    public void testDecode() {
        assertNull(ResourceService.decode(null));
        assertEquals("", ResourceService.decode(""));
        assertEquals("{abc}", ResourceService.decode("{abc}"));
        assertEquals("{abñ}", ResourceService.decode("base58_24SWdWXor"));
    }

    @Test
    public void testCleanupTempFolder() throws Exception {
        byte[] body = "1234567890".getBytes();
        DateTimeFormatter formatter = TempFolderCleaner.FOLDER_FORMATTER;
        LocalDateTime now = LocalDateTime.now();

        String expiredFolder = now.minusHours(3).format(formatter);
        String recentFolder = now.minusMinutes(30).format(formatter);
        String currentFolder = now.format(formatter);

        String expiredFile = ResourceService.TEMP_FOLDER + "/" + expiredFolder + "/expired";
        String recentFile = ResourceService.TEMP_FOLDER + "/" + recentFolder + "/recent";
        String currentFile = ResourceService.TEMP_FOLDER + "/" + currentFolder + "/current";

        // Real staging timestamps contain colons, which cannot be represented by a Windows filesystem folder.
        try (BlobStoreContext context = ContextBuilder.newBuilder("transient").buildView(BlobStoreContext.class)) {
            context.getBlobStore().createContainerInLocation(null, "test");
            BlobStorage temporaryStorage = Mockito.spy(realStorage);
            Field field = BlobStorage.class.getDeclaredField("blobStore");
            field.setAccessible(true);
            field.set(temporaryStorage, context.getBlobStore());
            ResourceService temporaryService = serviceWithBlobStorage(temporaryStorage, "cleanup-temp");
            temporaryStorage.store(expiredFile, "application/octet-stream", null, Map.of(), body);
            temporaryStorage.store(recentFile, "application/octet-stream", null, Map.of(), body);
            temporaryStorage.store(currentFile, "application/octet-stream", null, Map.of(), body);

            temporaryService.cleanupTempFolder();

            assertFalse(temporaryStorage.exists(expiredFile));
            // A file uploaded within the last hour is kept because its folder hour may still be in progress.
            assertTrue(temporaryStorage.exists(recentFile));
            assertTrue(temporaryStorage.exists(currentFile));
        }
    }

    @Test
    public void testLoadEmpty() {
        assertEquals(Map.of(), load(service, List.of()));
    }

    /**
     * 120 items span three Redis pipelines, so this covers the chunking loop.
     */
    @Test
    public void testLoadAcrossMultipleChunks() {
        List<ResourceDescriptor> descriptors = new ArrayList<>();
        for (int i = 0; i < 120; i++) {
            ResourceDescriptor descriptor = resource("chunked_" + i);
            service.putResource(descriptor, "body_" + i, EtagHeader.NEW_ONLY);
            descriptors.add(descriptor);
        }

        Map<ResourceDescriptor, String> result = load(service, descriptors);

        assertEquals(120, result.size());
        for (int i = 0; i < 120; i++) {
            assertEquals("body_" + i, result.get(descriptors.get(i)));
        }
    }

    @Test
    public void testLoadOmitsMissingAndDeleted() {
        ResourceDescriptor existing = resource("existing");
        ResourceDescriptor deleted = resource("deleted");
        ResourceDescriptor neverCreated = resource("never_created");
        service.putResource(existing, "body", EtagHeader.NEW_ONLY);
        service.putResource(deleted, "body", EtagHeader.NEW_ONLY);
        assertTrue(service.deleteResource(deleted, EtagHeader.ANY));

        Map<ResourceDescriptor, String> result = load(service, List.of(existing, deleted, neverCreated));

        assertEquals(Map.of(existing, "body"), result);
    }

    /**
     * A delete leaves a tombstone in Redis, so the item must be answered from the cache without a blob
     * call - that is the whole point of distinguishing a cache miss from a cached absence. A tombstone
     * also carries no body, so returning it would fail on decoding.
     */
    @Test
    public void testLoadSkipsBlobCallForResourceCachedAsAbsent() {
        BlobStorage spy = createStorageSpy(realStorage);
        ResourceService spied = serviceWithBlobStorage(spy, "cached-absent");

        ResourceDescriptor deleted = resource("cached_absent");
        spied.putResource(deleted, "body", EtagHeader.NEW_ONLY);
        assertTrue(spied.deleteResource(deleted, EtagHeader.ANY));
        Mockito.clearInvocations(spy);

        assertEquals(Map.of(), load(spied, List.of(deleted)));
        Mockito.verify(spy, Mockito.never()).load(Mockito.anyString());
    }

    /**
     * Resources present in blob storage but absent from Redis: every item is a cache miss, so this drives
     * the blob fallback across more than one chunk.
     */
    @Test
    public void testLoadFallsBackToBlobStorage() {
        List<ResourceDescriptor> descriptors = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            ResourceDescriptor descriptor = resource("blob_only_" + i);
            storage.store(descriptor.getAbsoluteFilePath(), "application/json", null,
                    Map.of("author", "user"), ("body_" + i).getBytes());
            descriptors.add(descriptor);
        }

        Map<ResourceDescriptor, String> result = load(service, descriptors);

        assertEquals(60, result.size());
        for (int i = 0; i < 60; i++) {
            assertEquals("body_" + i, result.get(descriptors.get(i)));
        }
    }

    /**
     * A failing blob read must surface rather than be swallowed into a partial result. It arrives wrapped,
     * as it always has on this path - the bulk read deliberately does not cancel its siblings, because
     * interrupting an in-flight blob read can leave the underlying handle open.
     */
    @Test
    public void testLoadPropagatesBlobFailure() {
        BlobStorage failing = Mockito.mock(BlobStorage.class);
        Mockito.when(failing.load(Mockito.anyString())).thenThrow(new IllegalStateException("blob is down"));
        ResourceService broken = serviceWithBlobStorage(failing, "failing-blob");

        ExecutionException error = assertThrows(ExecutionException.class,
                () -> load(broken, List.of(resource("unreadable"))));
        // wrapped once per future the read passed through - the chunk task and the per-resource fallback
        Throwable root = error;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        assertEquals("blob is down", root.getMessage());
    }

    /**
     * The blob store's own metadata may not report a content length (observed in production
     * against GCS: https://github.com/epam/ai-dial-core/issues/1971). getResourceMetadata must
     * not NPE when unboxing it into FileMetadata's primitive field.
     */
    @Test
    public void testGetResourceMetadataToleratesNullContentLengthFromBlobMetadata() {
        ResourceDescriptor descriptor = fileResource("null_content_length");
        storage.store(descriptor.getAbsoluteFilePath(), "application/octet-stream", null,
                Map.of("author", "user"), "body".getBytes());

        BlobStorage spy = blobStorageWithNullContentLength(descriptor.getAbsoluteFilePath());
        ResourceService spied = serviceWithBlobStorage(spy, "null-content-length-meta");

        ResourceItemMetadata metadata = spied.getResourceMetadata(descriptor);

        assertNotNull(metadata);
        assertEquals(0L, ((FileMetadata) metadata).getContentLength());
    }

    /**
     * Same null-content-length hazard, but on the getResourceStream path, which reads the blob's
     * metadata directly rather than through getResourceMetadata.
     */
    @Test
    public void testGetResourceStreamToleratesNullContentLengthFromBlobMetadata() throws IOException {
        ResourceDescriptor descriptor = fileResource("null_content_length_stream");
        storage.store(descriptor.getAbsoluteFilePath(), "application/octet-stream", null,
                Map.of("author", "user"), "body".getBytes());

        BlobStorage spy = blobStorageWithNullContentLength(descriptor.getAbsoluteFilePath());
        ResourceService spied = serviceWithBlobStorage(spy, "null-content-length-stream");

        try (ResourceService.ResourceStream stream = spied.getResourceStream(descriptor, EtagHeader.ANY)) {
            assertNotNull(stream);
            assertEquals(4L, stream.contentLength());
        }
    }

    @Test
    void testCopyResourceOrdersRecordKeysAndClosesLocksOnFailure() {
        ResourceDescriptor source = fileResource("z-source");
        ResourceDescriptor destination = fileResource("a-destination");
        LockService lockService = Mockito.mock(LockService.class);
        LockService.Lock sourceLock = Mockito.mock(LockService.Lock.class);
        Mockito.when(lockService.lock("file:bucket/files/z-source")).thenReturn(sourceLock);
        Mockito.when(lockService.lock("file:bucket/files/a-destination")).thenThrow(new IllegalStateException("second lock failed"));
        ResourceService target = new ResourceService(Mockito.mock(TimerService.class), client, storage, lockService, settings, null);
        assertThrows(IllegalStateException.class, () -> target.copyResource(source, destination));
        InOrder order = Mockito.inOrder(lockService, sourceLock);
        order.verify(lockService).lock("file:bucket/files/z-source");
        order.verify(lockService).lock("file:bucket/files/a-destination");
        order.verify(sourceLock).close();
    }

    @Test
    @Timeout(10)
    void testLockedMovePreservesConcurrentPlainReplacement() throws Exception {
        ResourceDescriptor source = fileResource("concurrent-source");
        ResourceDescriptor destination = fileResource("concurrent-destination");
        service.putFile(source, "original".getBytes(), EtagHeader.ANY, "text/plain", "author");
        CountDownLatch started = new CountDownLatch(1);
        CompletableFuture<FileMetadata> writer;
        try (var sourceLock = service.lockResource(source); var destinationLock = service.lockResource(destination)) {
            writer = CompletableFuture.supplyAsync(() -> {
                started.countDown();
                return service.putFile(source, "replacement".getBytes(), EtagHeader.ANY, "text/plain", "author");
            });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertFalse(writer.isDone());
            assertTrue(service.copyResourceLocked(source, destination, null, true));
            assertTrue(service.deleteResource(source, EtagHeader.ANY, false));
        }
        assertNotNull(writer.get(5, TimeUnit.SECONDS));
        assertEquals("replacement", new String(service.getResourceBytes(source)));
        assertEquals("original", new String(service.getResourceBytes(destination)));
    }

    @Test
    @Timeout(10)
    void testCopyResourceLockedPreservesMetadataWithoutReentry() {
        ResourceDescriptor source = fileResource("locked-source");
        ResourceDescriptor destination = fileResource("locked-destination");
        FileMetadata original = service.putFile(source, "source".getBytes(), EtagHeader.ANY, "application/x-custom", "author");
        service.putFile(destination, "old".getBytes(), EtagHeader.ANY, "text/plain", "other");
        try (var sourceLock = service.lockResource(source); var destinationLock = service.lockResource(destination)) {
            assertFalse(service.copyResourceLocked(source, destination, null, false));
            assertTrue(service.copyResourceLocked(source, destination, null, true));
            assertEquals("source", service.getResource(destination, EtagHeader.ANY, false));
            FileMetadata copied = (FileMetadata) service.getResourceMetadata(destination);
            assertEquals(original.getEtag(), copied.getEtag());
            assertEquals(original.getAuthor(), copied.getAuthor());
            assertEquals(original.getCreatedAt(), copied.getCreatedAt());
            assertEquals(original.getUpdatedAt(), copied.getUpdatedAt());
            assertEquals(original.getContentType(), copied.getContentType());
        }
        assertFalse(service.copyResourceLocked(fileResource("absent"), destination, null, true));
        assertFalse(service.copyResourceLocked(source, source, null, false));
        assertTrue(service.copyResourceLocked(source, source, null, true));
    }

    @Test
    void testCopyResourceLockedOverridesUserMetadata() {
        ResourceDescriptor source = fileResource("metadata-source");
        ResourceDescriptor destination = fileResource("metadata-destination");
        service.putFile(source, "body".getBytes(), EtagHeader.ANY, "application/x-custom", "original");
        UserMetadata userMetadata = new UserMetadata();
        userMetadata.setAuthor("copier");
        userMetadata.setCreatedAt(100L);
        userMetadata.setUpdatedAt(200L);
        userMetadata.setEtag("copied-etag");
        userMetadata.setResourceType(ResourceTypes.FILE.name());
        assertTrue(service.copyResourceLocked(source, destination, userMetadata, false));
        FileMetadata copied = (FileMetadata) service.getResourceMetadata(destination);
        assertEquals("copier", copied.getAuthor());
        assertEquals(100L, copied.getCreatedAt());
        assertEquals(200L, copied.getUpdatedAt());
        assertEquals("\"copied-etag\"", copied.getEtag());
        assertEquals("application/x-custom", copied.getContentType());
    }

    @Test
    @Timeout(10)
    void testDeleteResourceUnderHeldLockProviderFailureLeavesBlobToSync() {
        ResourceDescriptor source = fileResource("delete-failed-source");
        ResourceDescriptor destination = fileResource("delete-failed-destination");
        service.putFile(source, "source".getBytes(), EtagHeader.ANY, "application/x-custom", "author");
        service.copyResource(source, fileResource("flush-delete-source"));
        BlobStorage failingStorage = createStorageSpy(realStorage);
        Mockito.doThrow(new IllegalStateException("provider delete failed")).when(failingStorage).delete(source.getAbsoluteFilePath());
        ResourceService target = serviceWithBlobStorage(failingStorage, "delete-failure");
        assertEquals("source", new String(target.getResourceBytes(source)));
        try (var sourceLock = target.lockResource(source); var destinationLock = target.lockResource(destination)) {
            assertTrue(target.copyResourceLocked(source, destination, null, true));
            assertThrows(IllegalStateException.class, () -> target.deleteResource(source, EtagHeader.ANY, false));
            // The Redis tombstone committed the deletion; the sync deletes the remaining blob.
            assertNull(target.getResource(source, EtagHeader.ANY, false));
            assertFalse(target.deleteResource(source, EtagHeader.ANY, false));
            assertEquals("source", target.getResource(destination, EtagHeader.ANY, false));
            assertNotNull(failingStorage.load(source.getAbsoluteFilePath()));
        }
    }

    @Test
    @Timeout(10)
    void testDeleteResourceUnderHeldLockRedisFailureAfterTombstoneLeavesSourceDeleted() {
        for (boolean failSync : List.of(false, true)) {
            ResourceDescriptor source = fileResource("redis-delete-source-" + failSync);
            service.putFile(source, "source".getBytes(), EtagHeader.ANY, "application/x-custom", "original author");
            service.copyResource(source, fileResource("flush-redis-delete-source-" + failSync));
            RedissonClient failingRedis = Mockito.mock(RedissonClient.class, AdditionalAnswers.delegatesTo(client));
            String sourceKey = "file:" + source.getAbsoluteFilePath();
            AtomicBoolean failed = new AtomicBoolean();
            Mockito.doAnswer(invocation -> {
                Codec codec = invocation.getArgument(1);
                RMap<String, byte[]> map = Mockito.spy(client.<String, byte[]>getMap(sourceKey, codec));
                Answer<Object> failAfterWrite = write -> {
                    Object result = write.callRealMethod();
                    if (failed.compareAndSet(false, true)) {
                        throw new RedisException("lost source deletion acknowledgement");
                    }
                    return result;
                };
                if (failSync) {
                    Mockito.doAnswer(failAfterWrite).when(map).put(Mockito.eq("synced"), Mockito.any(byte[].class));
                } else {
                    Mockito.doAnswer(failAfterWrite).when(map).putAll(Mockito.anyMap());
                }
                return map;
            }).when(failingRedis).getMap(Mockito.eq(sourceKey), Mockito.any(Codec.class));
            ResourceService target = new ResourceService(Mockito.mock(TimerService.class), failingRedis, storage,
                    new LockService(client, null), settings, null);
            try (var ignored = target.lockResource(source)) {
                assertThrows(RedisException.class, () -> target.deleteResource(source, EtagHeader.ANY, false));
                assertNull(target.getResource(source, EtagHeader.ANY, false));
                // A failed tombstone acknowledgement stops before the provider deletion, left to the sync.
                assertEquals(!failSync, storage.meta(source.getAbsoluteFilePath()) != null);
            }
        }
    }

    @Test
    void testDeleteResourceUnderHeldLockEventFailureKeepsCommittedDeletion() throws Exception {
        ResourceDescriptor source = fileResource("event-delete-source");
        service.putFile(source, "source".getBytes(), EtagHeader.ANY, "text/plain", "author");
        Field field = ResourceTopic.class.getDeclaredField("topic");
        field.setAccessible(true);
        RTopic topic = Mockito.spy((RTopic) field.get(service.getTopic()));
        Mockito.doThrow(new RedisException("event broker unavailable")).when(topic).publish(Mockito.any());
        field.set(service.getTopic(), topic);
        try (var ignored = service.lockResource(source)) {
            assertThrows(RedisException.class, () -> service.deleteResource(source, EtagHeader.ANY, false));
            assertNull(service.getResource(source, EtagHeader.ANY, false));
            assertNull(storage.meta(source.getAbsoluteFilePath()));
        }
    }

    @Test
    void testDeleteResourceUnderHeldLockValidatesConditionsBeforeProviderDeletion() {
        ResourceDescriptor source = fileResource("delete-condition");
        service.putFile(source, "source".getBytes(), EtagHeader.ANY, "text/plain", "author");
        service.copyResource(source, fileResource("flush-delete-condition"));
        BlobStorage spy = createStorageSpy(realStorage);
        ResourceService target = serviceWithBlobStorage(spy, "delete-condition");
        assertThrows(HttpException.class, () -> target.deleteResource(source, EtagHeader.fromHeader("wrong", null, "DELETE"), false));
        Mockito.verify(spy, Mockito.never()).delete(source.getAbsoluteFilePath());
        assertEquals("source", new String(target.getResourceBytes(source)));
    }

    @Test
    @Timeout(10)
    void testGetResourceBytesAlreadyLockedUsesConditions() {
        ResourceDescriptor source = fileResource("locked-read");
        FileMetadata metadata = service.putFile(source, "body".getBytes(), EtagHeader.ANY, "text/plain", "author");
        service.copyResource(source, fileResource("flush-read"));
        try (var ignored = service.lockResource(source)) {
            assertEquals("body", service.getResource(source, EtagHeader.fromHeader(metadata.getEtag(), null, "GET"), false));
            assertThrows(HttpException.class, () -> service.getResource(source, EtagHeader.fromHeader("wrong", null, "GET"), false));
            assertNull(service.getResource(fileResource("absent-read"), EtagHeader.ANY, false));
        }
    }

    private static BlobStorage createStorageSpy(BlobStorage original) {
        BlobStorage storage = Mockito.spy(original);
        if (File.separatorChar == '\\') {
            Mockito.doAnswer(invocation -> FileUtil.retryFilesystemCall(() -> callRealStorage(invocation))).when(storage)
                    .store(Mockito.anyString(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(byte[].class));
            Mockito.doAnswer(invocation -> FileUtil.retryFilesystemCall(() -> callRealStorage(invocation))).when(storage)
                    .copy(Mockito.anyString(), Mockito.anyString(), Mockito.any());
            // JClouds filesystem removeBlob logs an IOException instead of returning it to the caller.
            Mockito.doAnswer(invocation -> FileUtil.retryFilesystemCall(() -> {
                callRealStorage(invocation);
                String path = invocation.getArgument(0);
                if (original.exists(path)) {
                    throw new FileSystemException(path, null, "Filesystem provider left the deleted blob in place");
                }
                return null;
            })).when(storage).delete(Mockito.anyString());
        }
        return storage;
    }

    @SneakyThrows
    private static Object callRealStorage(InvocationOnMock invocation) {
        return invocation.callRealMethod();
    }

    @SneakyThrows
    private BlobStorage blobStorageWithNullContentLength(String blobKey) {
        Blob realBlob = storage.load(blobKey);
        // Mockito's retained thenReturn blob must not retain a file-backed payload after this fixture owns it.
        try (Payload payload = realBlob.getPayload(); InputStream stream = payload.openStream()) {
            ByteArrayPayload copied = new ByteArrayPayload(stream.readAllBytes());
            copied.setContentMetadata(payload.getContentMetadata());
            realBlob.setPayload(copied);
        }
        MutableBlobMetadata spiedMeta = Mockito.spy(realBlob.getMetadata());
        MutableContentMetadata spiedContent = Mockito.spy(spiedMeta.getContentMetadata());
        Mockito.when(spiedContent.getContentLength()).thenReturn(null);
        Mockito.when(spiedMeta.getContentMetadata()).thenReturn(spiedContent);

        Blob spiedBlob = Mockito.spy(realBlob);
        Mockito.when(spiedBlob.getMetadata()).thenReturn(spiedMeta);

        BlobStorage spy = createStorageSpy(realStorage);
        Mockito.when(spy.meta(blobKey)).thenReturn(spiedMeta);
        Mockito.when(spy.load(blobKey)).thenReturn(spiedBlob);
        return spy;
    }

    /**
     * The compute reads a blob-only resource, which caches it as synced with a TTL; the put that follows reuses
     * that metadata and must clear the TTL in the same batch as the write.
     */
    @Test
    public void testComputeResourceReusesMetadataAndClearsTtl() {
        ResourceDescriptor descriptor = resource("computed");
        storage.store(descriptor.getAbsoluteFilePath(), "application/json", null,
                Map.of("author", "user", ResourceService.CREATED_AT_ATTRIBUTE, "1000"), "old".getBytes());

        ResourceService spied = Mockito.spy(service);
        ResourceItemMetadata metadata = spied.computeResource(descriptor, EtagHeader.ANY, "other", old -> old + "-new");

        Mockito.verify(spied, Mockito.never()).getResourceMetadata(descriptor);
        assertEquals(1000L, metadata.getCreatedAt());
        assertEquals("user", metadata.getAuthor());
        assertEquals("old-new", service.getResource(descriptor));
        assertEquals(-1, client.getMap(RedisUtil.redisKey(descriptor, null)).remainTimeToLive());
    }

    @Test
    public void testComputeResourceCreatesTheListingStub() {
        ResourceDescriptor descriptor = resource("computed-new");

        ResourceItemMetadata metadata = service.computeResource(descriptor, old -> "new");

        assertTrue(storage.exists(descriptor.getAbsoluteFilePath()), "a new resource is listable before its first sync");
        assertEquals(metadata.getCreatedAt(), metadata.getUpdatedAt());
    }

    @Test
    public void testComputeResourceDeletesWithoutRereadingMetadata() {
        ResourceDescriptor descriptor = resource("computed-delete");
        service.putResource(descriptor, "old", EtagHeader.ANY);

        ResourceService spied = Mockito.spy(service);
        assertNotNull(spied.computeResource(descriptor, old -> null));

        Mockito.verify(spied, Mockito.never()).getResourceMetadata(descriptor);
        assertNull(service.getResource(descriptor));
        assertFalse(storage.exists(descriptor.getAbsoluteFilePath()));
    }

    /**
     * A synced hash must get the cache TTL, or it stays in Redis forever: after a cache fill (putIfAbsent) and after a delete
     * (redisSync, the batched PEXPIRE).
     */
    @Test
    public void testSyncedWritesSetTtl() {
        ResourceDescriptor descriptor = resource("synced-ttl");
        storage.store(descriptor.getAbsoluteFilePath(), "application/json", null, Map.of(), "v1".getBytes());
        String redisKey = RedisUtil.redisKey(descriptor, null);

        assertEquals("v1", service.getResource(descriptor)); // cache fill
        long ttl = client.getMap(redisKey).remainTimeToLive();
        assertTrue(ttl > 0 && ttl <= settings.getCacheExpiration(), "cache fill TTL: " + ttl);

        assertTrue(service.deleteResource(descriptor, EtagHeader.ANY)); // redisSync
        ttl = client.getMap(redisKey).remainTimeToLive();
        assertTrue(ttl > 0 && ttl <= settings.getCacheExpiration(), "delete TTL: " + ttl);
    }

    @Test
    public void testComputeResourceRejectsFolder() {
        ResourceDescriptor folder = new ResourceDescriptor(ResourceTypes.CONVERSATION, null, List.of(), "bucket", "bucket/", true);
        assertThrows(IllegalArgumentException.class, () -> service.computeResource(folder, EtagHeader.ANY, null, old -> {
            throw new AssertionError("fn must not run for a folder");
        }));
    }

    private static ResourceDescriptor fileResource(String name) {
        return new ResourceDescriptor(ResourceTypes.FILE, name, List.of(), "bucket", "bucket/", false);
    }

    private static Map<ResourceDescriptor, String> load(ResourceService target, List<ResourceDescriptor> descriptors) {
        List<Pair<ResourceItemMetadata, String>> loaded = new ArrayList<>();
        target.load(descriptors.stream().map(ResourceItemMetadata::new).toList(), loaded);
        return bodies(loaded);
    }

    private static Map<ResourceDescriptor, String> bodies(List<Pair<ResourceItemMetadata, String>> loaded) {
        Map<ResourceDescriptor, String> result = new HashMap<>();
        loaded.forEach(pair -> result.put(pair.getKey().getDescriptor(), pair.getValue()));
        return result;
    }

    private ResourceService serviceWithBlobStorage(BlobStorage blobStorage, String prefix) {
        return new ResourceService(Mockito.mock(TimerService.class), client, blobStorage,
                new LockService(client, prefix), settings, prefix);
    }

    private static ResourceDescriptor resource(String name) {
        return new ResourceDescriptor(ResourceTypes.CONVERSATION, name, List.of(), "bucket", "bucket/", false);
    }
}
