package com.epam.aidial.core.server.security;

import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Key;
import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.AutoSharedData;
import com.epam.aidial.core.server.data.permission.PerRequestSharedData;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.tracing.BlockingCallTracer;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import org.apache.commons.lang3.mutable.MutableObject;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.Redisson;
import org.redisson.api.RBucket;
import org.redisson.api.RKeys;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisTimeoutException;
import org.redisson.client.codec.Codec;
import org.redisson.client.codec.StringCodec;
import org.redisson.config.ConfigSupport;
import redis.embedded.RedisServer;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
public class ApiKeyStoreTest {

    private static RedisServer redisServer;

    private static RedissonClient redissonClient;

    @Mock
    private AsyncTaskExecutor taskExecutor;

    private ApiKeyStore store;

    @BeforeAll
    public static void beforeAll() throws IOException {
        redisServer = RedisServer.newRedisServer()
                .port(16370)
                .bind("127.0.0.1")
                .setting("maxmemory 16M")
                .setting("maxmemory-policy volatile-lfu")
                .build();
        redisServer.start();
        ConfigSupport configSupport = new ConfigSupport();
        org.redisson.config.Config redisClientConfig = configSupport.fromYAML("""
                {
                  "singleServerConfig": {
                     "address": "redis://localhost:16370"
                  }
                }
                """, org.redisson.config.Config.class);

        redissonClient = Redisson.create(redisClientConfig);
    }

    @AfterAll
    public static void afterAll() throws IOException {
        if (redissonClient != null) {
            redissonClient.shutdown();
        }
        if (redisServer != null) {
            redisServer.stop();
        }
    }

    @BeforeEach
    public void beforeEach() {
        RKeys keys = redissonClient.getKeys();
        for (String key : keys.getKeys()) {
            keys.delete(key);
        }
        store = new ApiKeyStore(taskExecutor, redissonClient, null, new JsonObject(), BlockingCallTracer.NOOP);
    }

    @Test
    public void testAssignApiKey() {
        ApiKeyData apiKeyData = new ApiKeyData();
        store.assignPerRequestApiKey(apiKeyData);
        assertNotNull(apiKeyData.getPerRequestKey());
    }

    @Test
    public void testAddProjectKeys() {
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        Key key1 = new Key();
        key1.setProject("prj1");
        key1.setRole("role1");
        Map<String, Key> projectKeys1 = Map.of("key1", key1);

        store.addProjectKeys(projectKeys1, Map.of());

        ApiKeyData apiKeyData = new ApiKeyData();
        store.assignPerRequestApiKey(apiKeyData);

        Key key2 = new Key();
        key2.setProject("prj1");
        key2.setRole("role1");
        Map<String, Key> projectKeys2 = Map.of("key2", key2);

        store.addProjectKeys(projectKeys2, Map.of());

        // old key must be removed
        assertNull(store.getApiKeyData("key1", null).result());
        // new key must be accessed
        Future<ApiKeyData> res1 = store.getApiKeyData("key2", null);
        assertNotNull(res1.result());
        assertEquals(key2, res1.result().getOriginalKey());
        // existing per request key must be accessed
        assertNotNull(store.getApiKeyData(apiKeyData.getPerRequestKey(), null).result());

    }

    @Test
    public void testAddProjectKeysFileSourced() {
        Key key = new Key();
        key.setProject("prj1");
        key.setRole("role1");
        Map<String, Key> projectKeys = Map.of("secret-value", key);

        store.addProjectKeys(projectKeys, Map.of());

        assertEquals("secret-value", key.getKey());
    }

    @Test
    public void testAddFileProjectKeyWithSlashInSecret() {
        Key key = new Key();
        key.setProject("prj1");
        key.setRole("role1");
        // File-mode secrets may be Base64 and contain '/' — the map key IS the secret and must be
        // back-filled verbatim (no map-key shape inference). See OQ-12.
        Map<String, Key> projectKeys = Map.of("ab/cd+ef==", key);

        store.addProjectKeys(projectKeys, Map.of());

        assertEquals("ab/cd+ef==", key.getKey());
        Future<ApiKeyData> hit = store.getApiKeyData("ab/cd+ef==", null);
        assertNotNull(hit.result());
        assertEquals(key, hit.result().getOriginalKey());
    }

    @Test
    public void testAddProjectKeysApiManaged() {
        Key key = new Key();
        key.setProject("prj1");
        key.setRole("role1");
        key.setKey("api-secret");
        Map<String, Key> projectKeys = Map.of("human-name", key);

        store.addProjectKeys(Map.of(), projectKeys);

        assertEquals("api-secret", key.getKey());
    }

    @Test
    public void testAddProjectKeysApiManagedAuthLookup() {
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        Key key = new Key();
        key.setProject("prj1");
        key.setRole("role1");
        key.setKey("api-secret");
        Map<String, Key> projectKeys = Map.of("human-name", key);

        store.addProjectKeys(Map.of(), projectKeys);

        Future<ApiKeyData> hit = store.getApiKeyData("api-secret", null);
        assertNotNull(hit.result());
        assertEquals(key, hit.result().getOriginalKey());
        assertNull(store.getApiKeyData("human-name", null).result());
    }

    @Test
    public void testAddApiProjectKeyBlankSecretFailsClosed() {
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        Key key = new Key();
        key.setProject("prj1");
        key.setRole("role1");
        // API-sourced entry with no secret after decrypt — must be skipped, never back-filled
        // from the canonical-id map key (fail closed).
        Map<String, Key> projectKeys = Map.of("keys/platform/foo", key);

        store.addProjectKeys(Map.of(), projectKeys);

        assertNull(key.getKey());
        assertNull(store.getApiKeyData("keys/platform/foo", null).result());
    }

    @Test
    public void testAddOrUpdateKey() {
        Key key = new Key();
        key.setProject("prj1");
        key.setRole("role1");
        key.setKey("fast-secret");
        ApiKeyData data = new ApiKeyData();
        data.setOriginalKey(key);

        store.addOrUpdateKey("fast-secret", data);

        Future<ApiKeyData> hit = store.getApiKeyData("fast-secret", null);
        assertNotNull(hit.result());
        assertEquals(data, hit.result());
    }

    @Test
    public void testRemoveKey() {
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        Key key = new Key();
        key.setProject("prj1");
        key.setRole("role1");
        key.setKey("removable");
        ApiKeyData data = new ApiKeyData();
        data.setOriginalKey(key);
        store.addOrUpdateKey("removable", data);

        store.removeKey("removable");

        assertTrue(store.getApiKeyData("removable", null).failed());
    }

    @Test
    public void testPointWriteSurvivesConcurrentRebuildSwap() throws Exception {
        // A redis miss must resolve to a failed future (not NPE), so an in-memory map miss caused by
        // a lost-update is observable below. None of the fast-secret-N keys are written to redis.
        lenient().when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        int writes = 2000;
        // Models the blob store the writer pod persists to. The production ordering is: put the blob,
        // THEN do the locked point-write. The rebuild scans this same store while holding the lock, so
        // any committed point-write is either already in the scan input or applied after the swap.
        Map<String, Key> blobStore = new ConcurrentHashMap<>();
        CyclicBarrier start = new CyclicBarrier(2);
        CountDownLatch writerDone = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicInteger written = new AtomicInteger();

        // Rebuild-style thread: rebuilds the key map from the (live) blob store and atomically swaps
        // the reference, exactly as a full merged-config rebuild does via addProjectKeys. Production's
        // rebuild() holds the SAME lock (rebuildLock == mutationLock) across the whole scan→build→swap:
        // it scans blobs BEFORE re-entering addProjectKeys, all while already holding the lock. This test
        // approximates that single critical section by scanning the live ConcurrentHashMap INSIDE the
        // locked addProjectKeys call — so a point-write that committed its blob before acquiring the lock
        // is visible to the scan, and one that blocks on the lock applies to the post-swap map. Passing
        // the live map (not a pre-call snapshot) is what keeps the scan inside the lock.
        // The mutation lock is not fair, so a rebuilder relocking in a tight loop can starve the writer;
        // it rebuilds again only once the writer has committed another key, which still races each
        // rebuild against the next write.
        Thread rebuilder = new Thread(() -> {
            try {
                start.await();
                int seen = -1;
                while (writerDone.getCount() > 0) {
                    int now = written.get();
                    if (now == seen) {
                        Thread.onSpinWait();
                        continue;
                    }
                    seen = now;
                    store.addProjectKeys(blobStore, Map.of());
                }
            } catch (Throwable t) {
                failure.set(t);
            }
        });

        // Point-write thread: persists the blob, then adds the key via the fast-path mutator while the
        // swap races. With the lost-update bug the put can land in a map the rebuilder is about to
        // orphan, even though the blob was written before the swap snapshot.
        Thread writer = new Thread(() -> {
            try {
                start.await();
                for (int i = 0; i < writes; i++) {
                    String secret = "fast-secret-" + i;
                    Key key = new Key();
                    key.setProject("prj");
                    key.setRole("role");
                    key.setKey(secret);
                    blobStore.put(secret, key);
                    ApiKeyData data = new ApiKeyData();
                    data.setOriginalKey(key);
                    store.addOrUpdateKey(secret, data);
                    written.incrementAndGet();
                }
            } catch (Throwable t) {
                failure.set(t);
            } finally {
                writerDone.countDown();
            }
        });

        rebuilder.start();
        writer.start();
        // checking while the writer still runs would report its pending keys as lost
        writer.join(60_000);
        writerDone.countDown();
        rebuilder.join(5000);

        assertFalse(writer.isAlive(), "The writer did not finish its writes");
        assertNull(failure.get());

        List<Integer> lost = new ArrayList<>();
        for (int i = 0; i < writes; i++) {
            if (store.getApiKeyData("fast-secret-" + i, null).failed()) {
                lost.add(i);
            }
        }
        assertTrue(lost.isEmpty(), "Lost point-written keys after concurrent rebuild swap: " + lost);
    }

    @Test
    public void testGetApiKeyData() {
        ApiKeyData apiKeyData = new ApiKeyData();
        store.assignPerRequestApiKey(apiKeyData);

        assertNotNull(apiKeyData.getPerRequestKey());

        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        Future<ApiKeyData> res1  = store.getApiKeyData(apiKeyData.getPerRequestKey(), null);
        assertNotNull(res1);
        assertEquals(apiKeyData, res1.result());

        assertTrue(store.getApiKeyData("unknown-key", null).failed());
    }

    @Test
    public void testGetApiKeyDataReadsMasterWhenReplicaMisses() {
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });
        ApiKeyData apiKeyData = new ApiKeyData();
        store.assignPerRequestApiKey(apiKeyData);
        ApiKeyStore laggingStore = new ApiKeyStore(taskExecutor, mockLaggingReplica(), null, new JsonObject(), BlockingCallTracer.NOOP);

        assertEquals(apiKeyData, laggingStore.getApiKeyData(apiKeyData.getPerRequestKey(), null).result());

        Future<ApiKeyData> unknown = laggingStore.getApiKeyData(ApiKeyGenerator.generateKey(), null);
        assertTrue(unknown.failed());
        assertEquals(HttpStatus.UNAUTHORIZED, ((HttpException) unknown.cause()).getStatus());
    }

    @Test
    public void testMasterReadFailureKeepsReplicaAnswer() {
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });
        RedissonClient unreachableMaster = mock(RedissonClient.class);
        when(unreachableMaster.getBucket(any(), any())).thenReturn(mock(RBucket.class));
        when(unreachableMaster.getScript(StringCodec.INSTANCE)).thenReturn(mock(RScript.class, invocation -> {
            throw new RedisTimeoutException("master timed out");
        }));
        ApiKeyStore unreachableStore = new ApiKeyStore(taskExecutor, unreachableMaster, null, new JsonObject(), BlockingCallTracer.NOOP);

        Future<ApiKeyData> unknown = unreachableStore.getApiKeyData(ApiKeyGenerator.generateKey(), null);
        assertTrue(unknown.failed());
        assertEquals(HttpStatus.UNAUTHORIZED, ((HttpException) unknown.cause()).getStatus());
        assertNull(unreachableStore.getPerRequestKeyDataOnMaster(ApiKeyGenerator.generateKey()));
    }

    @Test
    public void testUpdateApiKeyReadsMasterWhenReplicaMisses() {
        ApiKeyData apiKeyData = new ApiKeyData();
        store.assignPerRequestApiKey(apiKeyData);
        ApiKeyStore laggingStore = new ApiKeyStore(taskExecutor, mockLaggingReplica(), null, new JsonObject(), BlockingCallTracer.NOOP);
        MutableObject<String> seen = new MutableObject<>();

        laggingStore.updatePerRequestApiKey(apiKeyData.getPerRequestKey(), json -> {
            seen.setValue(json);
            return json;
        });

        assertEquals(apiKeyData, ProxyUtil.convertToObject(seen.getValue(), ApiKeyData.class));
        assertThrows(IllegalArgumentException.class,
                () -> laggingStore.updatePerRequestApiKey(ApiKeyGenerator.generateKey(), json -> json));
    }

    @Test
    @Timeout(30)
    public void testUpdateApiKeyReadsMasterWhenReplicaIsBehind() {
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });
        ApiKeyData apiKeyData = new ApiKeyData();
        store.assignPerRequestApiKey(apiKeyData);
        String key = apiKeyData.getPerRequestKey();
        MutableObject<String> issued = new MutableObject<>();
        store.updatePerRequestApiKey(key, json -> {
            issued.setValue(json);
            return attachFile(json, "a/first.txt");
        });
        // plain reads return the copy from before the first update; everything else goes to the real Redis
        RedissonClient behindRedis = mock(RedissonClient.class);
        when(behindRedis.getBucket(any(), any())).thenAnswer(invocation -> {
            RBucket<String> real = redissonClient.getBucket(invocation.getArgument(0), (Codec) invocation.getArgument(1));
            RBucket<String> bucket = mock(RBucket.class, delegatesTo(real));
            lenient().doReturn(issued.getValue()).when(bucket).get();
            return bucket;
        });
        when(behindRedis.getScript(StringCodec.INSTANCE)).thenReturn(redissonClient.getScript(StringCodec.INSTANCE));
        ApiKeyStore behindStore = new ApiKeyStore(taskExecutor, behindRedis, null, new JsonObject(), BlockingCallTracer.NOOP);

        behindStore.updatePerRequestApiKey(key, json -> attachFile(json, "a/second.txt"));

        assertEquals(Set.of("a/first.txt", "a/second.txt"), store.getApiKeyData(key, null).result().getAttachedFiles().keySet());
    }

    private static String attachFile(String json, String path) {
        ApiKeyData data = ProxyUtil.convertToObject(json, ApiKeyData.class);
        data.getAttachedFiles().put(path, new AutoSharedData(ResourceAccessType.READ_ONLY));
        return ProxyUtil.convertToString(data);
    }

    @Test
    public void testAssignApiKeyAddsCallerPermissionsFromMaster() {
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });
        PerRequestSharedData read = new PerRequestSharedData(Set.of(ResourceAccessType.READ));
        PerRequestSharedData write = new PerRequestSharedData(Set.of(ResourceAccessType.WRITE));
        ApiKeyData caller = new ApiKeyData();
        caller.getPerRequestReceivers().put("app", Map.of("files/bucket/granted.txt", read, "files/bucket/both.txt", read,
                "files/bucket/two-receivers.txt", write));
        caller.getPerRequestReceivers().put("initial-app", Map.of("files/bucket/two-receivers.txt", read));
        caller.getPerRequestReceivers().put("another-app", Map.of("files/bucket/another.txt", read));
        store.assignPerRequestApiKey(caller);
        // built from a copy of the caller's key that had no grant for the receiver yet
        ApiKeyData data = new ApiKeyData();
        data.setCallerKey(caller.getPerRequestKey());
        data.setCallerReceivers(List.of("app", "initial-app"));
        data.getPerRequestSharedResources().put("files/bucket/both.txt", write);

        store.assignPerRequestApiKey(data);

        ApiKeyData stored = store.getApiKeyData(data.getPerRequestKey(), null).result();
        assertNull(stored.getCallerKey(), "the caller's key must not be stored");
        // for a resource granted to two receivers the later one's grant counts, as when the key is built
        assertEquals(Map.of("files/bucket/granted.txt", read, "files/bucket/two-receivers.txt", read,
                        "files/bucket/both.txt", new PerRequestSharedData(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE))),
                stored.getPerRequestSharedResources());
    }

    /**
     * A client whose plain reads find nothing, as a replica behind the master does, and whose scripts run on the real Redis.
     */
    private static RedissonClient mockLaggingReplica() {
        RedissonClient laggingRedis = mock(RedissonClient.class);
        when(laggingRedis.getBucket(any(), any())).thenReturn(mock(RBucket.class));
        when(laggingRedis.getScript(StringCodec.INSTANCE)).thenReturn(redissonClient.getScript(StringCodec.INSTANCE));
        return laggingRedis;
    }

    @Test
    public void testRestrictApiKeyData() {
        String json = """
                {
                  "keys": {
                        "restrictedKey": {
                             "project": "test",
                             "role": "default",
                             "allowedIpAddressRanges": ["198.51.100.14/24", "2002::1234:abcd:ffff:c0a8:101/64"]
                        },
                        "key": {
                             "project": "test",
                             "role": "default"
                        },
                        "forbiddenKey": {
                             "project": "test",
                             "role": "default",
                             "allowedIpAddressRanges": []
                        }
                  }
                }
                """;
        Config config = ProxyUtil.convertToObject(json, Config.class);
        assertNotNull(config);
        store.addProjectKeys(config.getKeys(), Map.of());

        List<String> allowedIpAddresses = List.of("198.51.100.25", "2002:0000:0000:1234:0030:1500:0340:0000");
        List<String> forbiddenIpAddresses = List.of("198.51.99.14", "2002:0000:0000:1233:0000:FB00:0000:0000");

        for (String ip : allowedIpAddresses) {
            Future<ApiKeyData> res = store.getApiKeyData("restrictedKey", ip);
            assertNotNull(res);
            assertTrue(res.succeeded());
            assertEquals("restrictedKey", res.result().getOriginalKey().getKey());
        }

        for (String ip : forbiddenIpAddresses) {
            Future<ApiKeyData> res = store.getApiKeyData("restrictedKey", ip);
            assertNotNull(res);
            assertTrue(res.failed());
            HttpException exception = (HttpException) res.cause();
            assertEquals(HttpStatus.FORBIDDEN, exception.getStatus());
            assertTrue(exception.getMessage().contains(ip));
        }

        List<String> allIps = Stream.concat(allowedIpAddresses.stream(), forbiddenIpAddresses.stream()).toList();

        // no restrictions applied to the key `key`
        for (String ip : allIps) {
            Future<ApiKeyData> res = store.getApiKeyData("key", ip);
            assertNotNull(res);
            assertTrue(res.succeeded());
            assertEquals("key", res.result().getOriginalKey().getKey());
        }

        // the key is forbidden for any client
        for (String ip : allIps) {
            Future<ApiKeyData> res = store.getApiKeyData("forbiddenKey", ip);
            assertNotNull(res);
            assertTrue(res.failed());
            HttpException exception = (HttpException) res.cause();
            assertEquals(HttpStatus.FORBIDDEN, exception.getStatus());
            assertTrue(exception.getMessage().contains(ip));
        }
    }

    @Test
    public void testInvalidateApiKey() {
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });
        ApiKeyData apiKeyData = new ApiKeyData();
        store.assignPerRequestApiKey(apiKeyData);

        assertNotNull(apiKeyData.getPerRequestKey());

        store.invalidatePerRequestApiKey(apiKeyData);

        assertTrue(store.getApiKeyData(apiKeyData.getPerRequestKey(), null).failed());
    }

    @Test
    public void testUpdateApiKey() {
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });
        ApiKeyData apiKeyData = new ApiKeyData();
        store.assignPerRequestApiKey(apiKeyData);

        assertNotNull(apiKeyData.getPerRequestKey());
        MutableObject<ApiKeyData> ref = new MutableObject<>();

        store.updatePerRequestApiKey(apiKeyData.getPerRequestKey(), json -> {
            ApiKeyData current = ProxyUtil.convertToObject(json, ApiKeyData.class);
            current.getAttachedFiles().put("a/b/c/file.txt", new AutoSharedData(ResourceAccessType.READ_ONLY));
            ref.setValue(current);
            return ProxyUtil.convertToString(current);
        });

        Future<ApiKeyData> res1  = store.getApiKeyData(apiKeyData.getPerRequestKey(), null);
        assertNotNull(res1);
        assertEquals(ref.getValue(), res1.result());
    }
}
