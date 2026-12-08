package com.epam.aidial.core.server.service;

import com.epam.aidial.core.server.ProxyContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings("unchecked")
class ResourceConsentDeclineServiceTest {

    private static final String KEY = "resource_consent_decline:prefix/Users/user/app1";
    private static final Duration PERIOD = Duration.ofMinutes(10);

    private final RedissonClient redis = mock(RedissonClient.class);
    private final RBucket<String> bucket = mock(RBucket.class);
    private final ProxyContext context = mock(ProxyContext.class);
    private final ResourceConsentDeclineService service = new ResourceConsentDeclineService(redis, "prefix", PERIOD);

    @BeforeEach
    void setUp() {
        when(context.getUserId()).thenReturn("user");
        when(redis.<String>getBucket(KEY, StringCodec.INSTANCE)).thenReturn(bucket);
    }

    @Test
    void declineKeepsTheNoForThePeriod() {
        service.decline(context, "app1");

        verify(bucket).set("1", PERIOD);
    }

    @Test
    void isDeclinedWhileTheKeyExists() {
        when(bucket.isExists()).thenReturn(true, false);

        assertTrue(service.isDeclined(context, "app1"));
        assertFalse(service.isDeclined(context, "app1"));
    }

    @Test
    void clearDeletesTheKey() {
        service.clear(context, "app1");

        verify(bucket).delete();
    }
}
