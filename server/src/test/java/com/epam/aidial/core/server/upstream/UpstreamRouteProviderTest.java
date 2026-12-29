package com.epam.aidial.core.server.upstream;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.Upstream;
import com.epam.aidial.core.config.UpstreamInterface;
import com.epam.aidial.core.server.data.cache.CacheBreakpointContext;
import com.epam.aidial.core.server.data.cache.CachePolicy;
import com.epam.aidial.core.server.data.cache.CachedUpstreamEntry;
import com.epam.aidial.core.server.service.UpstreamCacheService;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import io.vertx.core.Vertx;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
public class UpstreamRouteProviderTest {

    @Mock
    private Vertx vertx;

    @Mock
    private AsyncTaskExecutor taskExecutor;

    @Mock
    private UpstreamCacheService upstreamCacheService;

    @Mock
    private Random generator;

    @Test
    public void testGet_UpstreamsNotChanged() {
        UpstreamRouteProvider provider = new UpstreamRouteProvider(vertx, taskExecutor, () -> generator, upstreamCacheService);
        Application application = new Application();
        application.setName("app");
        UpstreamRoute route1 = provider.get(application, null);
        route1.next();
        route1.fail(HttpStatus.TOO_MANY_REQUESTS);
        assertThrows(HttpException.class, route1::next);
        // make sure new router doesn't have any upstreams for the same application
        UpstreamRoute route2 = provider.get(application, null);
        assertNotNull(route2.next());
        assertThrows(HttpException.class, route2::next);
    }

    @Test
    public void testGet_UpstreamsChanged() {
        Model model = new Model();
        model.setName("model");
        Upstream upstream1 = new Upstream();
        upstream1.setEndpoint("test");
        upstream1.setTier(0);
        upstream1.setWeight(2);
        model.setUpstreams(List.of(upstream1));

        UpstreamRouteProvider provider = new UpstreamRouteProvider(vertx, taskExecutor, () -> generator, upstreamCacheService);
        CacheBreakpointContext cacheBreakpointContext = new CacheBreakpointContext(List.of(), Map.of(), CachePolicy.AVAILABILITY_PRIORITY);
        UpstreamRoute route1 = provider.get(model, cacheBreakpointContext);
        route1.next();
        route1.fail(HttpStatus.TOO_MANY_REQUESTS);
        assertThrows(HttpException.class, route1::next);

        Upstream upstream2 = new Upstream();
        upstream2.setEndpoint("test2");
        upstream2.setTier(0);
        upstream2.setWeight(1);
        model.setUpstreams(List.of(upstream2));
        // change upstreams in the model
        UpstreamRoute route2 = provider.get(model, cacheBreakpointContext);
        route2.next();
        // the upstream is found
        assertTrue(route2.available());
    }

    @Test
    public void testGet_CachedUpstreamPresent() {
        Model model = new Model();
        model.setName("model");
        Upstream upstream1 = new Upstream();
        upstream1.setEndpoint("upstream1");
        upstream1.setTier(0);
        upstream1.setWeight(2);
        Upstream upstream2 = new Upstream();
        upstream2.setEndpoint("upstream2");
        upstream2.setTier(1);
        upstream2.setWeight(2);
        model.setUpstreams(List.of(upstream1, upstream2));

        UpstreamRouteProvider provider = new UpstreamRouteProvider(vertx, taskExecutor, () -> generator, upstreamCacheService);
        CacheBreakpointContext cacheBreakpointContext = new CacheBreakpointContext(List.of(), Map.of(), CachePolicy.AVAILABILITY_PRIORITY);
        CachedUpstreamEntry entry = new CachedUpstreamEntry("upstream2", null, "prefix", null);
        when(upstreamCacheService.getCacheEntry(eq(cacheBreakpointContext), eq(model))).thenReturn(entry);

        UpstreamRoute route1 = provider.get(model, cacheBreakpointContext);
        Upstream result = route1.next();

        assertEquals(upstream2, result);
    }

    @Test
    public void testGet_CachedUpstreamMissed() {
        Model model = new Model();
        model.setName("model");
        Upstream upstream1 = new Upstream();
        upstream1.setEndpoint("upstream1");
        upstream1.setTier(0);
        upstream1.setWeight(2);
        Upstream upstream2 = new Upstream();
        upstream2.setEndpoint("upstream2");
        upstream2.setTier(1);
        upstream2.setWeight(2);
        model.setUpstreams(List.of(upstream1, upstream2));

        UpstreamRouteProvider provider = new UpstreamRouteProvider(vertx, taskExecutor, () -> generator, upstreamCacheService);
        CacheBreakpointContext cacheBreakpointContext = new CacheBreakpointContext(List.of(), Map.of(), CachePolicy.AVAILABILITY_PRIORITY);
        CachedUpstreamEntry entry = new CachedUpstreamEntry("test", null, "prefix", null);
        when(upstreamCacheService.getCacheEntry(eq(cacheBreakpointContext), eq(model))).thenReturn(entry);

        List<ILoggingEvent> warnings = captureWarnings(() -> assertEquals(upstream1, provider.get(model, cacheBreakpointContext).next()));

        assertEquals(1, warnings.size(), warnings::toString);
    }

    @Test
    public void testGet_PinnedRequestWithCacheEntryOfAnotherUpstreamLogsNoWarning() {
        Model model = new Model();
        model.setName("model");
        Upstream up1 = new Upstream();
        up1.setId("up-1");
        up1.setEndpoint("upstream1");
        Upstream up2 = new Upstream();
        up2.setId("up-2");
        up2.setEndpoint("upstream2");
        model.setUpstreams(List.of(up1, up2));

        UpstreamRouteProvider provider = new UpstreamRouteProvider(vertx, taskExecutor, () -> generator, upstreamCacheService);
        CacheBreakpointContext cacheBreakpointContext = new CacheBreakpointContext(List.of(), Map.of(), CachePolicy.AVAILABILITY_PRIORITY);
        CachedUpstreamEntry entry = new CachedUpstreamEntry(null, "up-1", "prefix", null);
        when(upstreamCacheService.getCacheEntry(eq(cacheBreakpointContext), eq(model))).thenReturn(entry);

        List<ILoggingEvent> warnings = captureWarnings(() -> assertEquals(up2,
                provider.get(model, cacheBreakpointContext, Deployment::getEndpoint, "up-2").next()));

        assertTrue(warnings.isEmpty(), warnings::toString);
    }

    @Test
    public void testGet_IdOnlyPinOfRemovedUpstreamWarns() {
        Model model = new Model();
        model.setName("model");
        Upstream upstream1 = new Upstream();
        upstream1.setId("up-1");
        upstream1.setEndpoint("upstream1");
        model.setUpstreams(List.of(upstream1));

        UpstreamRouteProvider provider = new UpstreamRouteProvider(vertx, taskExecutor, () -> generator, upstreamCacheService);
        CacheBreakpointContext cacheBreakpointContext = new CacheBreakpointContext(List.of(), Map.of(), CachePolicy.AVAILABILITY_PRIORITY);
        // the usual pin of an upstream configured through interfaces: an id and no endpoint
        CachedUpstreamEntry entry = new CachedUpstreamEntry(null, "gone", "prefix", null);
        when(upstreamCacheService.getCacheEntry(eq(cacheBreakpointContext), eq(model))).thenReturn(entry);

        List<ILoggingEvent> warnings = captureWarnings(() -> assertEquals(upstream1, provider.get(model, cacheBreakpointContext).next()));

        assertEquals(1, warnings.size(), warnings::toString);
    }

    @Test
    public void testGet_PinMissLogsNoWarning() {
        Model model = new Model();
        model.setName("model");
        Upstream upstream1 = new Upstream();
        upstream1.setEndpoint("upstream1");
        model.setUpstreams(List.of(upstream1));

        UpstreamRouteProvider provider = new UpstreamRouteProvider(vertx, taskExecutor, () -> generator, upstreamCacheService);
        CacheBreakpointContext cacheBreakpointContext = new CacheBreakpointContext(List.of(), Map.of(), CachePolicy.AVAILABILITY_PRIORITY);
        // what getCacheEntry returns when no candidate prefix has a pin
        CachedUpstreamEntry entry = new CachedUpstreamEntry(null, null, "prefix", null);
        when(upstreamCacheService.getCacheEntry(eq(cacheBreakpointContext), eq(model))).thenReturn(entry);

        List<ILoggingEvent> warnings = captureWarnings(() -> assertEquals(upstream1, provider.get(model, cacheBreakpointContext).next()));

        assertTrue(warnings.isEmpty(), warnings::toString);
    }

    @Test
    public void testGet_UpstreamId_Match() {
        Model model = new Model();
        model.setName("model");
        Upstream upstream1 = new Upstream();
        upstream1.setId("alpha");
        upstream1.setEndpoint("ep1");
        Upstream upstream2 = new Upstream();
        upstream2.setId("beta");
        upstream2.setEndpoint("ep2");
        model.setUpstreams(List.of(upstream1, upstream2));

        UpstreamRouteProvider provider = new UpstreamRouteProvider(vertx, taskExecutor, () -> generator, upstreamCacheService);
        UpstreamRoute route = provider.get(model, null, Deployment::getEndpoint, "beta");
        Upstream result = route.next();

        assertEquals(upstream2, result);
        assertThrows(HttpException.class, route::next);
    }

    @Test
    public void testGet_UpstreamId_Unknown() {
        Model model = new Model();
        model.setName("model");
        Upstream upstream1 = new Upstream();
        upstream1.setId("alpha");
        upstream1.setEndpoint("ep1");
        model.setUpstreams(List.of(upstream1));

        UpstreamRouteProvider provider = new UpstreamRouteProvider(vertx, taskExecutor, () -> generator, upstreamCacheService);
        HttpException ex = assertThrows(HttpException.class, () -> provider.get(model, null, Deployment::getEndpoint, "missing"));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatus());
        assertEquals("Unknown upstream id missing", ex.getMessage());
    }

    @Test
    public void testGet_UpstreamId_MatchesInterfacesConfiguredUpstreamById() {
        // an upstream configured through interfaces carries no endpoint, so its id is what addresses it
        Model model = new Model();
        model.setName("model");
        Upstream legacy = new Upstream();
        legacy.setId("alpha");
        legacy.setEndpoint("ep1");
        Upstream interfaced = new Upstream();
        interfaced.setId("fireworks");
        interfaced.setBaseUrl("https://provider");
        interfaced.setInterfaces(Map.of(
                InterfaceType.ANTHROPIC_MESSAGES.getValue(), new UpstreamInterface()));
        model.setUpstreams(List.of(legacy, interfaced));

        UpstreamRouteProvider provider = new UpstreamRouteProvider(vertx, taskExecutor, () -> generator, upstreamCacheService);

        assertEquals(interfaced, provider.get(model, null, Deployment::getEndpoint, "fireworks").next());
        assertEquals(legacy, provider.get(model, null, Deployment::getEndpoint, "alpha").next());
    }

    @Test
    public void testGet_UpstreamId_BlankIgnored() {
        Model model = new Model();
        model.setName("model");
        Upstream upstream1 = new Upstream();
        upstream1.setEndpoint("ep1");
        Upstream upstream2 = new Upstream();
        upstream2.setEndpoint("ep2");
        model.setUpstreams(List.of(upstream1, upstream2));

        UpstreamRouteProvider provider = new UpstreamRouteProvider(vertx, taskExecutor, () -> generator, upstreamCacheService);
        UpstreamRoute route = provider.get(model, null, Deployment::getEndpoint, "   ");
        assertNotNull(route.next());
    }

    @Test
    public void testGet_CachedUpstreamMatchedById() {
        Model model = new Model();
        model.setName("model");
        Upstream upstream1 = new Upstream();
        upstream1.setId("alpha");
        upstream1.setEndpoint("shared-endpoint");
        upstream1.setTier(0);
        upstream1.setWeight(2);
        Upstream upstream2 = new Upstream();
        upstream2.setId("beta");
        upstream2.setEndpoint("shared-endpoint");
        upstream2.setTier(0);
        upstream2.setWeight(2);
        model.setUpstreams(List.of(upstream1, upstream2));

        UpstreamRouteProvider provider = new UpstreamRouteProvider(vertx, taskExecutor, () -> generator, upstreamCacheService);
        CacheBreakpointContext cacheBreakpointContext = new CacheBreakpointContext(List.of(), Map.of(), CachePolicy.CACHE_PRIORITY);
        CachedUpstreamEntry entry = new CachedUpstreamEntry("shared-endpoint", "beta", "prefix", null);
        when(upstreamCacheService.getCacheEntry(eq(cacheBreakpointContext), eq(model))).thenReturn(entry);

        UpstreamRoute route = provider.get(model, cacheBreakpointContext);
        Upstream result = route.next();

        assertEquals(upstream2, result);
    }

    private static List<ILoggingEvent> captureWarnings(Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(UpstreamRouteProvider.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        Level previous = logger.getLevel();
        logger.setLevel(Level.WARN);
        try {
            action.run();
            return List.copyOf(appender.list);
        } finally {
            logger.setLevel(previous);
            logger.detachAppender(appender);
        }
    }

    @Test
    public void testNarrowedRouteFailureMakesUpstreamUnavailable() {
        Model model = new Model();
        model.setName("model");
        Upstream upstreamA = new Upstream();
        upstreamA.setId("up-a");
        upstreamA.setEndpoint("a");
        Upstream upstreamB = new Upstream();
        upstreamB.setId("up-b");
        upstreamB.setEndpoint("b");
        Upstream drained = new Upstream();
        drained.setId("up-c");
        drained.setEndpoint("c");
        drained.setWeight(0);
        model.setUpstreams(List.of(upstreamA, upstreamB, drained));
        UpstreamRouteProvider provider = new UpstreamRouteProvider(vertx, taskExecutor, () -> generator, upstreamCacheService);

        assertTrue(provider.isUpstreamAvailable(model, "up-a"));
        assertFalse(provider.isUpstreamAvailable(model, "up-c"));
        assertFalse(provider.isUpstreamAvailable(model, "unknown"));

        UpstreamRoute route = provider.get(model, null, Deployment::getEndpoint, "up-a");
        route.next();
        route.fail(HttpStatus.SERVICE_UNAVAILABLE);

        assertFalse(provider.isUpstreamAvailable(model, "up-a"));
        assertTrue(provider.isUpstreamAvailable(model, "up-b"));
    }
}
