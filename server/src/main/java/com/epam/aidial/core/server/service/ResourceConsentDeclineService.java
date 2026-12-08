package com.epam.aidial.core.server.service;

import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.util.BucketBuilder;
import com.epam.aidial.core.storage.blobstore.BlobStorageUtil;
import lombok.RequiredArgsConstructor;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

import java.time.Duration;

/**
 * The user's No to an application that asked for a resource consent during a call, kept for
 * {@code applications.resourceConsentDeclinePeriod} (default 10 minutes): one Redis key per user and application name,
 * which a resource consent to the application deletes. While it exists a refusal does not ask and {@code resource/consent}
 * is answered {@code "denied"}. Every method reads or writes Redis, so none runs on an event loop.
 */
@RequiredArgsConstructor
public class ResourceConsentDeclineService {

    private final RedissonClient redis;
    private final String prefix;
    private final Duration period;

    public void decline(ProxyContext context, String applicationName) {
        bucket(context, applicationName).set("1", period);
    }

    public boolean isDeclined(ProxyContext context, String applicationName) {
        return bucket(context, applicationName).isExists();
    }

    public void clear(ProxyContext context, String applicationName) {
        bucket(context, applicationName).delete();
    }

    private RBucket<String> bucket(ProxyContext context, String applicationName) {
        String key = "resource_consent_decline:" + BlobStorageUtil.toStoragePath(prefix,
                BucketBuilder.buildInitiatorBucket(context) + applicationName);
        return redis.getBucket(key, StringCodec.INSTANCE);
    }
}
