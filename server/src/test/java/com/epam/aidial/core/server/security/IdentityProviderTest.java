package com.epam.aidial.core.server.security;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.auth0.jwk.Jwk;
import com.auth0.jwk.JwkException;
import com.auth0.jwk.JwkProvider;
import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.interfaces.DecodedJWT;
import com.epam.aidial.core.config.AuthenticationType;
import com.epam.aidial.core.config.ResourceAuthSettings;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.Context;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientRequest;
import io.vertx.core.http.HttpClientResponse;
import io.vertx.core.http.RequestOptions;
import io.vertx.core.impl.ContextInternal;
import io.vertx.core.impl.future.FutureInternal;
import io.vertx.core.json.Json;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
public class IdentityProviderTest {

    @Mock
    private JwkProvider jwkProvider;

    @Mock
    private Vertx vertx;
    
    @Mock
    private AsyncTaskExecutor taskExecutor;

    @Mock
    private HttpClient client;

    private JsonObject settings;

    private static KeyPair keyPair;

    @BeforeAll
    public static void beforeAll() throws NoSuchAlgorithmException {
        keyPair = generateRsa256Pair();
    }

    @BeforeEach
    public void beforeEach() {
        settings = new JsonObject();
        settings.put("jwksUrl", "http://host/jwks");
        settings.put("rolePath", "roles");
        settings.put("issuerPattern", "issuer");
        settings.put("loggingKey", "email");
        settings.put("loggingSalt", "salt");
    }

    @Test
    public void testExtractClaims_00() {
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(null);

        assertNotNull(result);

        result.onComplete(res -> {
            assertTrue(res.failed());
            assertNotNull(res.cause());
        });
    }

    @Test
    public void testLogClaimsDefaultIncludesEmail() {
        try (LogContext logContext = LogContext.create()) {
            settings.put("disableJwtVerification", Boolean.TRUE);
            // claimPathsToLog NOT set - should default to [sub, oid, email]
            IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
            Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

            String token = JWT.create().withHeader(Map.of("kid", "kid1"))
                    .withClaim("roles", List.of("role"))
                    .withClaim("sub", "sub-value")
                    .withClaim("oid", "oid-value")
                    .withClaim("email", "user@test.com").sign(algorithm);

            Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

            verifyNoInteractions(jwkProvider);

            assertNotNull(result);
            result.onComplete(res -> {
                assertTrue(res.succeeded());
                logContext.assertMessages("[DEBUG] User login: sub=sub-value, oid=oid-value, email=user@test.com");
            });
        }
    }

    @Test
    public void testExtractClaims_03() throws JwkException {
        try (LogContext logContext = LogContext.create()) {
            settings.put("claimPathsToLog", List.of("roles"));
            IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
            Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

            String token = JWT.create().withHeader(Map.of("kid", "kid1")).withClaim("roles", List.of("manager")).sign(algorithm);
            Jwk jwk = mock(Jwk.class);
            when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
            when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
            when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
                Callable<?> callable = invocation.getArgument(0);
                return Future.succeededFuture(callable.call());
            });

            Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

            assertNotNull(result);
            result.onComplete(res -> {
                assertTrue(res.succeeded());
                ExtractedClaims claims = res.result();
                assertNotNull(claims);
                assertEquals(List.of("manager"), claims.userRoles());
                logContext.assertMessages("[DEBUG] User login: roles=[manager]");
            });
        }
    }

    @Test
    public void testExtractClaims_04() throws JwkException {
        settings.put("rolePath", "p0.p1.p2.p3");
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

        Jwk jwk = mock(Jwk.class);
        when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
        when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });
        Map<String, Object> claim = Map.of("some", "val", "k1", 12, "p1", Map.of("p2", Map.of("p3", List.of("r1", "r2"))));
        String token = JWT.create().withHeader(Map.of("kid", "kid1")).withClaim("p0", claim).sign(algorithm);

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        assertNotNull(result);
        result.onComplete(res -> {
            assertTrue(res.succeeded());
            ExtractedClaims claims = res.result();
            assertNotNull(claims);
            assertEquals(List.of("r1", "r2"), claims.userRoles());
        });
    }

    @Test
    public void testUserHashUnderConcurrentValidation() throws Exception {
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

        Jwk jwk = mock(Jwk.class);
        when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
        when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });
        List<String> emails = IntStream.range(0, 1000).mapToObj(i -> "user" + i + "@test.com").toList();
        List<String> tokens = emails.stream()
                .map(email -> JWT.create().withHeader(Map.of("kid", "kid1")).withClaim("email", email).sign(algorithm))
                .toList();
        // caches the key, so each validation below hashes on its own calling thread, as on several event loops
        identityProvider.extractClaimsFromJwt(JWT.decode(tokens.get(0)));

        ExtractedClaims[] claims = new ExtractedClaims[tokens.size()];
        ExecutorService executor = Executors.newFixedThreadPool(8);
        try {
            CompletableFuture.allOf(IntStream.range(0, tokens.size())
                    .mapToObj(i -> CompletableFuture.runAsync(() -> claims[i] = identityProvider.extractClaimsFromJwt(JWT.decode(tokens.get(i)))
                            .toCompletionStage().toCompletableFuture().join(), executor))
                    .toArray(CompletableFuture[]::new)).get(1, TimeUnit.MINUTES);
        } finally {
            executor.shutdown();
        }

        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (int i = 0; i < emails.size(); i++) {
            String expected = HexFormat.of().formatHex(digest.digest(("salt" + emails.get(i)).getBytes(StandardCharsets.UTF_8)));
            assertEquals(expected, claims[i].userHash(), emails.get(i));
        }
    }

    @Test
    public void testExtractClaims_05() throws JwkException {
        settings.put("rolePath", "p0.p1");
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

        Jwk jwk = mock(Jwk.class);
        when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
        when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });
        Map<String, Object> claim = Map.of("some", "val", "k1", 12, "p1", List.of("r1", "r2"));
        String token = JWT.create().withHeader(Map.of("kid", "kid1")).withClaim("p0", claim).sign(algorithm);

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        assertNotNull(result);
        result.onComplete(res -> {
            assertTrue(res.succeeded());
            ExtractedClaims claims = res.result();
            assertNotNull(claims);
            assertEquals(List.of("r1", "r2"), claims.userRoles());
        });
    }

    @Test
    public void testExtractClaims_06() throws JwkException {
        settings.put("rolePath", "p0.p1.p2.p3");
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());
        Jwk jwk = mock(Jwk.class);
        when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
        when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });
        Map<String, Object> claim = Map.of("some", "val", "k1", 12, "p1", Map.of("p2", List.of("p3", List.of("r1", "r2"))));
        String token = JWT.create().withHeader(Map.of("kid", "kid1")).withClaim("p0", claim).sign(algorithm);

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        assertNotNull(result);
        result.onComplete(res -> {
            assertTrue(res.succeeded());
            ExtractedClaims claims = res.result();
            assertNotNull(claims);
            assertEquals(Collections.emptyList(), claims.userRoles());
        });
    }

    @Test
    public void testExtractClaims_07() throws JwkException {
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());
        Jwk jwk = mock(Jwk.class);
        when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
        when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });
        String token = JWT.create().withHeader(Map.of("kid", "kid1")).withClaim("roles", List.of("manager")).sign(algorithm);

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        assertNotNull(result);
        result.onComplete(res -> {
            assertTrue(res.succeeded());
            ExtractedClaims claims = res.result();
            assertNotNull(claims);
            assertEquals(List.of("manager"), claims.userRoles());
        });
    }

    @Test
    public void testExtractClaims_08() throws JwkException {
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());
        when(jwkProvider.get(eq("kid1"))).thenThrow(new JwkException("no key found by kid1"));
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });
        String token = JWT.create().withHeader(Map.of("kid", "kid1")).withClaim("roles", List.of("manager")).sign(algorithm);

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        assertNotNull(result);
        result.onComplete(res -> {
            assertTrue(res.failed());
            ExtractedClaims claims = res.result();
            assertNull(claims);
        });
    }

    @Test
    public void testExtractClaims_10() throws JwkException, NoSuchAlgorithmException {
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        KeyPair wrongKeyPair = generateRsa256Pair();
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) wrongKeyPair.getPublic(), (RSAPrivateKey) wrongKeyPair.getPrivate());
        Jwk jwk = mock(Jwk.class);
        when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
        when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });
        String token = JWT.create().withHeader(Map.of("kid", "kid1")).withClaim("roles", List.of("manager")).sign(algorithm);

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        assertNotNull(result);
        result.onComplete(res -> {
            assertTrue(res.failed());
            assertNotNull(res.cause());
        });
    }

    @Test
    public void testExtractClaims_11() throws JwkException {
        settings.put("rolePath", "p0.p1.p2.p3");
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());
        Jwk jwk = mock(Jwk.class);
        when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
        when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });
        String token = JWT.create().withHeader(Map.of("kid", "kid1")).withClaim("some", "val").sign(algorithm);

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        assertNotNull(result);
        result.onComplete(res -> {
            assertTrue(res.succeeded());
            ExtractedClaims claims = res.result();
            assertNotNull(claims);
            assertEquals(Collections.emptyList(), claims.userRoles());
        });
    }

    @Test
    public void testExtractClaims_12() {
        try (LogContext logContext = LogContext.create()) {
            settings.put("disableJwtVerification", Boolean.TRUE);
            settings.put("claimPathsToLog", List.of("email"));
            IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
            Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

            String token = JWT.create().withHeader(Map.of("kid", "kid1"))
                    .withClaim("roles", List.of("role"))
                    .withClaim("email", "test@email.com")
                    .withClaim("sub", "sub").sign(algorithm);

            Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

            verifyNoInteractions(jwkProvider);

            assertNotNull(result);
            result.onComplete(res -> {
                assertTrue(res.succeeded());
                ExtractedClaims claims = res.result();
                assertNotNull(claims);
                assertEquals(List.of("role"), claims.userRoles());
                assertEquals("sub", claims.userId());
                assertNotNull(claims.userHash());
                logContext.assertMessages("[DEBUG] User login: email=test@email.com");
            });
        }
    }

    @Test
    public void testExtractClaims_13() {
        settings.put("disableJwtVerification", Boolean.TRUE);
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

        String token = JWT.create().withHeader(Map.of("kid", "kid1"))
                .withClaim("roles", List.of("role"))
                .withClaim("email", "test@email.com")
                .withClaim("id", 15)
                .withClaim("title", "title")
                .withClaim("access", List.of("read", "write"))
                .withClaim("expire", new Date(1713355825858L))
                .withClaim("numberList", List.of("15", "17", "34"))
                .withClaim("map", Map.of("a", List.of("b")))
                .withClaim("sub", "sub").sign(algorithm);

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        verifyNoInteractions(jwkProvider);

        assertNotNull(result);
        result.onComplete(res -> {
            assertTrue(res.succeeded());
            ExtractedClaims claims = res.result();
            assertNotNull(claims);
            assertEquals(List.of("role"), claims.userRoles());
            assertEquals("sub", claims.userId());
            assertNotNull(claims.userHash());
            ObjectNode userClaims = claims.userClaims();
            // assert user claim
            assertEquals(9, userClaims.size());
        });
    }

    @Test
    public void testExtractClaims_14() {
        settings.put("disableJwtVerification", Boolean.TRUE);
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

        String token = JWT.create().withHeader(Map.of("kid", "kid1"))
                // test with a single role as a string field
                .withClaim("roles", "role")
                .withClaim("email", "test@email.com")
                .withClaim("id", 15)
                .withClaim("title", "title")
                .withClaim("access", List.of("read", "write"))
                .withClaim("expire", new Date(1713355825858L))
                .withClaim("numberList", List.of("15", "17", "34"))
                .withClaim("map", Map.of("a", List.of("b")))
                .withClaim("sub", "sub").sign(algorithm);

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        verifyNoInteractions(jwkProvider);

        assertNotNull(result);
        result.onComplete(res -> {
            assertTrue(res.succeeded());
            ExtractedClaims claims = res.result();
            assertNotNull(claims);
            assertEquals(List.of("role"), claims.userRoles());
            assertEquals("sub", claims.userId());
            assertNotNull(claims.userHash());
            JsonNode userClaims = claims.userClaims();
            // assert user claim
            assertEquals(9, userClaims.size());
        });
    }

    @Test
    public void testExtractClaims_15() throws JwkException {
        settings.put("rolesDelimiter", " ");
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

        String token = JWT.create().withHeader(Map.of("kid", "kid1")).withClaim("roles", "r1 r2 r3").sign(algorithm);
        Jwk jwk = mock(Jwk.class);
        when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
        when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        assertNotNull(result);
        result.onComplete(res -> {
            assertTrue(res.succeeded());
            ExtractedClaims claims = res.result();
            assertNotNull(claims);
            assertEquals(List.of("r1", "r2", "r3"), claims.userRoles());
        });
    }

    @Test
    public void testExtractClaims_16() throws JwkException {
        settings.put("rolesDelimiter", ":");
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

        String token = JWT.create().withHeader(Map.of("kid", "kid1")).withClaim("roles", "r1 r2 r3").sign(algorithm);
        Jwk jwk = mock(Jwk.class);
        when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
        when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        assertNotNull(result);
        result.onComplete(res -> {
            assertTrue(res.succeeded());
            ExtractedClaims claims = res.result();
            assertNotNull(claims);
            assertEquals(List.of("r1 r2 r3"), claims.userRoles());
        });
    }

    @Test
    public void testExtractClaims_17() throws JwkException {
        settings.put("rolesDelimiter", " ");
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

        String token = JWT.create().withHeader(Map.of("kid", "kid1")).withClaim("roles", List.of("r1", "r2 r3")).sign(algorithm);
        Jwk jwk = mock(Jwk.class);
        when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
        when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        assertNotNull(result);
        result.onComplete(res -> {
            assertTrue(res.succeeded());
            ExtractedClaims claims = res.result();
            assertNotNull(claims);
            assertEquals(List.of("r1", "r2 r3"), claims.userRoles());
        });
    }

    @Test
    public void testExtractClaims_18() throws JwkException {
        settings.put("rolesDelimiter", " ");
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

        String token = JWT.create().withHeader(Map.of("kid", "kid1")).withClaim("roles", (String) null).sign(algorithm);
        Jwk jwk = mock(Jwk.class);
        when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
        when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        assertNotNull(result);
        result.onComplete(res -> {
            assertTrue(res.succeeded());
            ExtractedClaims claims = res.result();
            assertNotNull(claims);
            assertEquals(Collections.EMPTY_LIST, claims.userRoles());
        });
    }

    @Test
    public void testExtractClaims_19() throws JwkException {
        settings.put("rolesDelimiter", " ");
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

        String token = JWT.create().withHeader(Map.of("kid", "kid1")).withClaim("roles", "").sign(algorithm);
        Jwk jwk = mock(Jwk.class);
        when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
        when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        assertNotNull(result);
        result.onComplete(res -> {
            assertTrue(res.succeeded());
            ExtractedClaims claims = res.result();
            assertNotNull(claims);
            assertEquals(Collections.emptyList(), claims.userRoles());
        });
    }

    @Test
    public void testExtractClaims_20() throws JwkException {
        settings.put("rolesDelimiter", " ");
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

        String token = JWT.create().withHeader(Map.of("kid", "kid1")).withClaim("roles", "r1 r2  r3   r4").sign(algorithm);
        Jwk jwk = mock(Jwk.class);
        when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
        when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        assertNotNull(result);
        result.onComplete(res -> {
            assertTrue(res.succeeded());
            ExtractedClaims claims = res.result();
            assertNotNull(claims);
            assertEquals(List.of("r1", "r2", "r3", "r4"), claims.userRoles());
        });
    }

    @Test
    public void testExtractClaims_21() throws JwkException {
        settings.put("rolePath", List.of("roles", "roles2"));
        settings.put("rolesDelimiter", " ");
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

        String token = JWT.create().withHeader(Map.of("kid", "kid1"))
                .withClaim("roles", "r1 r2 r3")
                .withClaim("roles2", "r4 r5 r6")
                .sign(algorithm);
        Jwk jwk = mock(Jwk.class);
        when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
        when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        assertNotNull(result);
        result.onComplete(res -> {
            assertTrue(res.succeeded());
            ExtractedClaims claims = res.result();
            assertNotNull(claims);
            assertEquals(List.of("r1", "r2", "r3", "r4", "r5", "r6"), claims.userRoles());
        });
    }

    @Test
    public void testExtractClaims_22() throws JwkException {
        settings.put("rolePath", List.of("roles", "roles2"));
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

        String token = JWT.create().withHeader(Map.of("kid", "kid1"))
                .withClaim("roles", "r1")
                .withClaim("roles2", "r2")
                .sign(algorithm);
        Jwk jwk = mock(Jwk.class);
        when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
        when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        assertNotNull(result);
        result.onComplete(res -> {
            assertTrue(res.succeeded());
            ExtractedClaims claims = res.result();
            assertNotNull(claims);
            assertEquals(List.of("r1", "r2"), claims.userRoles());
        });
    }

    @Test
    public void testExtractClaims_23() throws JwkException {
        settings.put("rolePath", List.of("roles", "roles2"));
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

        String token = JWT.create().withHeader(Map.of("kid", "kid1"))
                .withClaim("roles", List.of("r1", "r2", "r3"))
                .sign(algorithm);
        Jwk jwk = mock(Jwk.class);
        when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
        when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        assertNotNull(result);
        result.onComplete(res -> {
            assertTrue(res.succeeded());
            ExtractedClaims claims = res.result();
            assertNotNull(claims);
            assertEquals(List.of("r1", "r2", "r3"), claims.userRoles());
        });
    }

    @Test
    public void testExtractClaims_24() throws JwkException {
        settings.put("rolePath", List.of("roles", "roles2"));
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

        String token = JWT.create().withHeader(Map.of("kid", "kid1"))
                .withClaim("roles", List.of("r1", "r2", "r3"))
                .withClaim("roles2", "r4")
                .sign(algorithm);
        Jwk jwk = mock(Jwk.class);
        when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
        when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        assertNotNull(result);
        result.onComplete(res -> {
            assertTrue(res.succeeded());
            ExtractedClaims claims = res.result();
            assertNotNull(claims);
            assertEquals(List.of("r1", "r2", "r3", "r4"), claims.userRoles());
        });
    }

    @Test
    public void testExtractClaims_25() throws JwkException {
        settings.put("rolePath", List.of("p0.p1.p2.p3", "p0.p1.p2.p4"));
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

        Jwk jwk = mock(Jwk.class);
        when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
        when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });
        Map<String, Object> claim = Map.of("some", "val", "k1", 12, "p1",
                Map.of("p2", Map.of("p3", List.of("r1", "r2"), "p4", List.of("r3", "r4"))));

        String token = JWT.create().withHeader(Map.of("kid", "kid1")).withClaim("p0", claim).sign(algorithm);

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        assertNotNull(result);
        result.onComplete(res -> {
            assertTrue(res.succeeded());
            ExtractedClaims claims = res.result();
            assertNotNull(claims);
            assertEquals(List.of("r1", "r2", "r3", "r4"), claims.userRoles());
        });
    }

    @Test
    public void testExtractClaims_26() throws JwkException {
        settings.put("projectPath", "p0.p1.p2.p3");
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

        Map<String, Object> claim = Map.of("some", "val", "k1", 12, "p1",
                Map.of("p2", Map.of("p3", "project1")));

        String token = JWT.create().withHeader(Map.of("kid", "kid1")).withClaim("p0", claim).sign(algorithm);

        Jwk jwk = mock(Jwk.class);
        when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
        when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        assertNotNull(result);
        result.onComplete(res -> {
            assertTrue(res.succeeded());
            ExtractedClaims claims = res.result();
            assertNotNull(claims);
            assertEquals("project1", claims.project());
        });
    }

    @Test
    public void testExtractClaims_27() throws JwkException {
        settings.put("projectPath", "p0");
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

        Map<String, Object> claim = Map.of("some", "val", "k1", 12, "p1",
                Map.of("p2", Map.of("p3", "project1")));

        String token = JWT.create().withHeader(Map.of("kid", "kid1")).withClaim("p0", claim).sign(algorithm);

        Jwk jwk = mock(Jwk.class);
        when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
        when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        assertNotNull(result);
        result.onComplete(res -> {
            assertTrue(res.succeeded());
            ExtractedClaims claims = res.result();
            assertNotNull(claims);
            assertNull(claims.project());
        });
    }

    @Test
    public void testExtractClaims_28() throws JwkException {
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

        Map<String, Object> claim = Map.of("some", "val", "k1", 12, "p1",
                Map.of("p2", Map.of("p3", "project1")));

        String token = JWT.create().withHeader(Map.of("kid", "kid1")).withClaim("p0", claim).sign(algorithm);

        Jwk jwk = mock(Jwk.class);
        when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
        when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        assertNotNull(result);
        result.onComplete(res -> {
            assertTrue(res.succeeded());
            ExtractedClaims claims = res.result();
            assertNotNull(claims);
            assertNull(claims.project());
        });
    }

    @Test
    public void testExtractClaims_29() throws JwkException {
        settings.put("projectPath", "azp");
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

        String token = JWT.create().withHeader(Map.of("kid", "kid1")).withClaim("azp", "project1").sign(algorithm);

        Jwk jwk = mock(Jwk.class);
        when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
        when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        assertNotNull(result);
        result.onComplete(res -> {
            assertTrue(res.succeeded());
            ExtractedClaims claims = res.result();
            assertNotNull(claims);
            assertEquals("project1", claims.project());
        });
    }

    @Test
    public void testCostObjectPath() throws JwkException {
        settings.put("costObjectPath", "p0");
        try (LogContext logs = LogContext.create()) {
            assertEquals("project1", extractCostObject(Map.of("p0", "project1")));
            assertEquals(List.of(), logs.warnings());
        }
    }

    @Test
    public void testProjectPathIsDeprecated() throws JwkException {
        settings.put("projectPath", "azp");
        try (LogContext logs = LogContext.create()) {
            assertEquals("project1", extractCostObject(Map.of("azp", "project1")));
            assertEquals(List.of("Identity provider setting projectPath is deprecated, use costObjectPath"), logs.warnings());
        }
    }

    @Test
    public void testCostObjectPathWinsOverProjectPath() throws JwkException {
        settings.put("costObjectPath", "p0");
        settings.put("projectPath", "azp");
        try (LogContext logs = LogContext.create()) {
            assertEquals("projA", extractCostObject(Map.of("p0", "projA", "azp", "projB")));
            assertEquals(List.of("Identity provider setting projectPath is ignored: costObjectPath is set"), logs.warnings());
        }
    }

    private String extractCostObject(Map<String, String> claims) throws JwkException {
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());
        var builder = JWT.create().withHeader(Map.of("kid", "kid1"));
        claims.forEach(builder::withClaim);
        String token = builder.sign(algorithm);

        Jwk jwk = mock(Jwk.class);
        when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
        when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));
        assertTrue(result.succeeded());
        return result.result().project();
    }

    @Test
    public void testExtractClaims_30() throws JwkException {
        settings.put("audience", "dial");
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

        String token = JWT.create().withHeader(Map.of("kid", "kid1")).withClaim("aud", "dial").withClaim("roles", List.of("manager")).sign(algorithm);
        Jwk jwk = mock(Jwk.class);
        when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
        when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        assertNotNull(result);
        result.onComplete(res -> {
            assertTrue(res.succeeded());
            ExtractedClaims claims = res.result();
            assertNotNull(claims);
            assertEquals(List.of("manager"), claims.userRoles());
        });
    }

    @Test
    public void testExtractClaims_31() throws JwkException {
        settings.put("audience", "dial");
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

        String token = JWT.create().withHeader(Map.of("kid", "kid1")).withClaim("aud", "wrong_aud").withClaim("roles", List.of("manager")).sign(algorithm);
        Jwk jwk = mock(Jwk.class);
        when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
        when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        assertNotNull(result);
        result.onComplete(res -> {
            assertFalse(res.succeeded());
            ExtractedClaims claims = res.result();
            assertNull(claims);
        });
    }

    @Test
    public void testExtractClaims_32() throws JwkException {
        settings.put("userIdPath", "oid");
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

        String token = JWT.create().withHeader(Map.of("kid", "kid1"))
                .withClaim("roles", List.of("manager")).withClaim("oid", "123").sign(algorithm);
        Jwk jwk = mock(Jwk.class);
        when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
        when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        assertNotNull(result);
        result.onComplete(res -> {
            assertTrue(res.succeeded());
            ExtractedClaims claims = res.result();
            assertNotNull(claims);
            assertEquals("123", claims.userId());
        });
    }

    @Test
    public void testExtractClaims_33() throws JwkException {
        IdentityProvider byDefault = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        settings.put("userEmailPath", "upn");
        IdentityProvider byUpn = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        settings.put("userEmailPath", "profile.mail");
        IdentityProvider byNestedPath = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

        String token = JWT.create().withHeader(Map.of("kid", "kid1"))
                .withClaim("roles", List.of("manager"))
                .withClaim("email", "jane@mail.com")
                .withClaim("upn", "jane@example.com")
                .withClaim("profile", Map.of("mail", "jane@profile.com"))
                .sign(algorithm);
        String tokenWithoutUpn = JWT.create().withHeader(Map.of("kid", "kid1"))
                .withClaim("roles", List.of("manager")).withClaim("email", "jane@mail.com").sign(algorithm);
        Jwk jwk = mock(Jwk.class);
        when(jwk.getPublicKey()).thenReturn(keyPair.getPublic());
        when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        assertEquals("jane@mail.com", byDefault.extractClaimsFromJwt(JWT.decode(token)).result().userEmail());
        assertEquals("jane@example.com", byUpn.extractClaimsFromJwt(JWT.decode(token)).result().userEmail());
        assertEquals("jane@profile.com", byNestedPath.extractClaimsFromJwt(JWT.decode(token)).result().userEmail());
        assertNull(byUpn.extractClaimsFromJwt(JWT.decode(tokenWithoutUpn)).result().userEmail());
    }

    @Test
    public void testExtractClaims_FromUserInfo_01() {
        settings.remove("jwksUrl");
        settings.put("userInfoEndpoint", "http://host/userinfo");
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");

        String token = "opaqueToken";
        HttpClientRequest request = mock(HttpClientRequest.class);
        when(client.request(any(RequestOptions.class))).thenReturn(Future.succeededFuture(request));
        HttpClientResponse response = mock(HttpClientResponse.class);
        when(request.send()).thenReturn(Future.succeededFuture(response));

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromUserInfo(token);

        verifyNoInteractions(jwkProvider);

        assertNotNull(result);
        result.onComplete(res -> {
            assertTrue(res.failed());
        });
    }

    @Test
    public void testExtractClaims_FromUserInfo_02() {
        try (LogContext logContext = LogContext.create()) {
            settings.remove("jwksUrl");
            settings.put("userInfoEndpoint", "http://host/userinfo");
            settings.put("rolePath", "app.roles");
            settings.put("claimPathsToLog", List.of("sub", "oid", "app.roles"));
            IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");

            String token = "opaqueToken";
            HttpClientRequest request = mock(HttpClientRequest.class);
            when(client.request(any(RequestOptions.class))).thenReturn(Future.succeededFuture(request));
            HttpClientResponse response = mock(HttpClientResponse.class);
            when(response.statusCode()).thenReturn(200);
            when(request.send()).thenReturn(Future.succeededFuture(response));
            Buffer buffer = Buffer.buffer("""
                    {
                      "sub": "sub",
                      "email": "email",
                      "app" : {
                        "roles": ["role1"]
                      }
                    }
                    """);
            when(response.body()).thenReturn(Future.succeededFuture(buffer));

            Future<ExtractedClaims> result = identityProvider.extractClaimsFromUserInfo(token);

            verifyNoInteractions(jwkProvider);

            assertNotNull(result);
            result.onComplete(res -> {
                assertTrue(res.succeeded());
                ExtractedClaims claims = res.result();
                assertNotNull(claims);
                assertEquals(List.of("role1"), claims.userRoles());
                assertEquals("sub", claims.userId());
                assertEquals("email", claims.userEmail());
                assertNotNull(claims.userHash());
                logContext.assertMessages("[DEBUG] User login: sub=sub, oid=null, app.roles=[role1]");
            });
        }
    }

    @Test
    public void testFunctionRolePathAlias() {
        settings.remove("jwksUrl");
        settings.put("userInfoEndpoint", "http://host/userinfo");
        settings.put("rolePath", "fn:getGoogleWorkspaceGroups");
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        List<RequestOptions> groupRequests = new ArrayList<>();
        answerUserInfoAndGroups("""
                {"sub": "u1", "email": "u1@example.com"}
                """, 200, """
                {"memberships": [{"groupKey": {"id": "team-a@example.com"}}]}
                """, groupRequests);

        ExtractedClaims claims = identityProvider.extractClaimsFromUserInfo("opaqueToken").result();

        assertEquals(List.of("team-a@example.com"), claims.userRoles());
        assertEquals("team-a@example.com", claims.userClaims().get("groups").get(0).asText());
        assertEquals(1, groupRequests.size());
        assertEquals("content-cloudidentity.googleapis.com", groupRequests.getFirst().getHost());
        assertTrue(groupRequests.getFirst().getURI().endsWith("member_key_id=='u1@example.com'"), groupRequests.getFirst().getURI());
        assertEquals("Bearer opaqueToken", groupRequests.getFirst().getHeaders().get("Authorization"));
        verify(vertx).setTimer(eq(10_000L), any());
        verifyNoInteractions(jwkProvider);
    }

    @Test
    public void testFunctionRolePathGroupsFailure() {
        settings.remove("jwksUrl");
        settings.put("userInfoEndpoint", "http://host/userinfo");
        settings.put("rolePath", "fn:getGoogleWorkspaceGroups");
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        answerUserInfoAndGroups("""
                {"sub": "u1", "email": "u1@example.com"}
                """, 500, "{}", new ArrayList<>());

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromUserInfo("opaqueToken");

        assertTrue(result.failed());
    }

    // userinfo at http://host answers userInfo; every other host is Cloud Identity, answering groupsStatus and groups
    @SuppressWarnings("unchecked")
    private void answerUserInfoAndGroups(String userInfo, int groupsStatus, String groups, List<RequestOptions> groupRequests) {
        when(client.request(any(RequestOptions.class))).thenAnswer(invocation -> {
            RequestOptions options = invocation.getArgument(0);
            HttpClientRequest request = mock(HttpClientRequest.class);
            HttpClientResponse response = mock(HttpClientResponse.class);
            when(request.send()).thenReturn(Future.succeededFuture(response));
            if ("host".equals(options.getHost())) {
                when(response.statusCode()).thenReturn(200);
                when(response.body()).thenReturn(Future.succeededFuture(Buffer.buffer(userInfo)));
            } else {
                groupRequests.add(options);
                when(response.statusCode()).thenReturn(groupsStatus);
                AtomicReference<Handler<Buffer>> data = new AtomicReference<>();
                when(response.handler(any())).thenAnswer(call -> {
                    data.set(call.getArgument(0));
                    return response;
                });
                when(response.endHandler(any())).thenAnswer(call -> {
                    data.get().handle(Buffer.buffer(groups));
                    ((Handler<Void>) call.getArgument(0)).handle(null);
                    return response;
                });
            }
            return Future.succeededFuture(request);
        });
    }

    @Test
    public void testLogClaimsAtInfoLevel_Jwt() {
        try (LogContext logContext = LogContext.create()) {
            settings.put("disableJwtVerification", Boolean.TRUE);
            settings.put("claimPathsToLog", List.of("email", "sub"));
            IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "INFO");
            Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

            String token = JWT.create().withHeader(Map.of("kid", "kid1"))
                    .withClaim("roles", List.of("role"))
                    .withClaim("email", "test@email.com")
                    .withClaim("sub", "sub-value").sign(algorithm);

            Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

            verifyNoInteractions(jwkProvider);

            assertNotNull(result);
            result.onComplete(res -> {
                assertTrue(res.succeeded());
                logContext.assertMessages("[INFO] User login: email=test@email.com, sub=sub-value");
            });
        }
    }

    @Test
    public void testLogClaimsAtDebugLevelByDefault() {
        try (LogContext logContext = LogContext.create()) {
            settings.put("disableJwtVerification", Boolean.TRUE);
            settings.put("claimPathsToLog", List.of("email"));
            // logClaimsAtInfoLevel NOT set - should default to false (DEBUG level)
            IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
            Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());

            String token = JWT.create().withHeader(Map.of("kid", "kid1"))
                    .withClaim("roles", List.of("role"))
                    .withClaim("email", "test@email.com").sign(algorithm);

            Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

            verifyNoInteractions(jwkProvider);

            assertNotNull(result);
            result.onComplete(res -> {
                assertTrue(res.succeeded());
                logContext.assertMessages("[DEBUG] User login: email=test@email.com");
            });
        }
    }

    @Test
    public void testLogClaimsAtInfoLevel_UserInfo() {
        try (LogContext logContext = LogContext.create()) {
            settings.remove("jwksUrl");
            settings.put("userInfoEndpoint", "http://host/userinfo");
            settings.put("rolePath", "app.roles");
            settings.put("claimPathsToLog", List.of("sub", "email"));
            IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "INFO");

            String token = "opaqueToken";
            HttpClientRequest request = mock(HttpClientRequest.class);
            when(client.request(any(RequestOptions.class))).thenReturn(Future.succeededFuture(request));
            HttpClientResponse response = mock(HttpClientResponse.class);
            when(response.statusCode()).thenReturn(200);
            when(request.send()).thenReturn(Future.succeededFuture(response));
            Buffer buffer = Buffer.buffer("""
                    {
                      "sub": "sub",
                      "email": "email@test.com",
                      "app" : {
                        "roles": ["role1"]
                      }
                    }
                    """);
            when(response.body()).thenReturn(Future.succeededFuture(buffer));

            Future<ExtractedClaims> result = identityProvider.extractClaimsFromUserInfo(token);

            verifyNoInteractions(jwkProvider);

            assertNotNull(result);
            result.onComplete(res -> {
                assertTrue(res.succeeded());
                logContext.assertMessages("[INFO] User login: sub=sub, email=email@test.com");
            });
        }
    }

    @Test
    public void testMatch_Failure() {
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());
        String token = JWT.create().withClaim("iss", "bad-iss").sign(algorithm);
        DecodedJWT jwt = JWT.decode(token);

        assertFalse(identityProvider.match(jwt));
    }

    @Test
    public void testMatch_Success() {
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());
        String token = JWT.create().withClaim("iss", "issuer").sign(algorithm);
        DecodedJWT jwt = JWT.decode(token);

        assertTrue(identityProvider.match(jwt));
    }

    private static KeyPair generateRsa256Pair() throws NoSuchAlgorithmException {
        KeyPairGenerator keyGen = KeyPairGenerator.getInstance("RSA");
        keyGen.initialize(512);
        return keyGen.genKeyPair();
    }

    @RequiredArgsConstructor
    private static class LogContext implements AutoCloseable {
        private final Logger logger;
        private final Level previousLevel;
        private final ListAppender<ILoggingEvent> appender;

        @Override
        public void close() {
            logger.detachAppender(appender);
            logger.setLevel(previousLevel);
            appender.stop();
        }

        public void assertMessages(String... expected) {
            List<String> actual = appender.list.stream()
                    .map(event -> "[" + event.getLevel() + "] " + event.getFormattedMessage())
                    .toList();
            assertEquals(List.of(expected), actual);
        }

        public List<String> warnings() {
            return appender.list.stream()
                    .filter(event -> event.getLevel() == Level.WARN)
                    .map(ILoggingEvent::getFormattedMessage)
                    .toList();
        }

        public static LogContext create() {
            Logger logger = (Logger) LoggerFactory.getLogger(IdentityProvider.class);
            Level previousLevel = logger.getLevel();
            ListAppender<ILoggingEvent> appender = new ListAppender<>();
            appender.start();
            logger.addAppender(appender);
            logger.setLevel(Level.DEBUG);

            return new LogContext(logger, previousLevel, appender);
        }
    }

    @Test
    public void testOfflineClientAbsentByDefault() {
        IdentityProvider provider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        assertNull(provider.getOfflineClient());
    }

    @Test
    public void testOfflineClientParsedFromSettings() {
        settings.put("offlineClient", new JsonObject()
                .put("clientId", "dial-credentials-manager")
                .put("clientSecret", "s3cret")
                .put("authorizationEndpoint", "http://idp/auth")
                .put("tokenEndpoint", "http://idp/token")
                .put("scopes", new JsonArray().add("openid").add("offline_access").add("dial")));

        IdentityProvider provider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        ResourceAuthSettings offline = provider.getOfflineClient();

        assertNotNull(offline);
        assertEquals(AuthenticationType.OAUTH, offline.getAuthenticationType());
        assertEquals("dial-credentials-manager", offline.getClientId());
        assertEquals("http://idp/token", offline.getTokenEndpoint());
        assertEquals("http://idp/auth", offline.getAuthorizationEndpoint());
        assertEquals(List.of("openid", "offline_access", "dial"), offline.getScopesSupported());
    }

    @Test
    public void testOfflineClientRejectsIncompleteSettings() {
        settings.put("offlineClient", new JsonObject().put("clientId", "dial-credentials-manager"));

        assertThrows(NullPointerException.class,
                () -> new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG"));
    }

    @Test
    public void testCachedJwkFutureDoesNotPinRequestContext() throws Exception {
        Vertx realVertx = Vertx.vertx();
        try {
            ContextInternal requestContext = (ContextInternal) realVertx.getOrCreateContext();
            IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
            Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());
            String token = JWT.create().withHeader(Map.of("kid", "kid1")).sign(algorithm);
            Jwk jwk = mock(Jwk.class);
            when(jwkProvider.get(eq("kid1"))).thenReturn(jwk);
            // like AsyncTaskExecutor: the lookup's future is bound to the calling request's context
            when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
                Callable<?> callable = invocation.getArgument(0);
                return requestContext.succeededFuture(callable.call());
            });

            identityProvider.extractClaimsFromJwt(JWT.decode(token));

            // the cache keeps a context-less future, so it cannot pin the first request's context for the cache TTL
            Field field = IdentityProvider.class.getDeclaredField("cache");
            field.setAccessible(true);
            Map<?, ?> cache = (Map<?, ?>) field.get(identityProvider);
            FutureInternal<?> cached = (FutureInternal<?>) cache.get("kid1");
            assertNotNull(cached);
            assertNull(cached.context());
        } finally {
            realVertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    public void testWaiterOnSharedJwkContinuesOnItsOwnContext() throws Exception {
        Vertx realVertx = Vertx.vertx();
        try {
            IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
            Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());
            DecodedJWT jwt = JWT.decode(JWT.create().withHeader(Map.of("kid", "kid1")).sign(algorithm));
            Promise<Object> lookup = Promise.promise();
            when(taskExecutor.submit(any(Callable.class))).thenReturn(lookup.future());

            // one event loop: the three tasks below run in order, so the second request is always a waiter
            ContextInternal loop = (ContextInternal) realVertx.getOrCreateContext();
            ContextInternal first = loop.duplicate();
            ContextInternal second = loop.duplicate();
            CompletableFuture<Context> continuedOn = new CompletableFuture<>();
            first.runOnContext(v -> identityProvider.extractClaimsFromJwt(jwt));
            second.runOnContext(v -> identityProvider.extractClaimsFromJwt(jwt).onComplete(res -> continuedOn.complete(Vertx.currentContext())));
            first.runOnContext(v -> lookup.fail(new JwkException("no key")));

            // the second request continues on its own context, not on the first request's which completed the lookup
            assertSame(second, continuedOn.get(5, TimeUnit.SECONDS));
        } finally {
            realVertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    public void testFailedJwkLookupIsNotCached() {
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate());
        DecodedJWT jwt = JWT.decode(JWT.create().withHeader(Map.of("kid", "kid1")).sign(algorithm));
        // an Error escapes the lookup's own catch: the shared future fails and carries no result for the evictor to expire
        when(taskExecutor.submit(any(Callable.class))).thenReturn(Future.failedFuture(new NoClassDefFoundError("jwk")));

        identityProvider.extractClaimsFromJwt(jwt);
        identityProvider.extractClaimsFromJwt(jwt);

        verify(taskExecutor, times(2)).submit(any(Callable.class));
    }

    @Test
    public void testEnrichmentWithFunctionRolePathRefused() {
        settings.put("rolePath", "fn:getGoogleWorkspaceGroups");
        settings.put("claimsEnrichment", new JsonObject().put("type", "http").put("endpoint", "http://enrich/claims"));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG"));
        assertTrue(error.getMessage().contains("rolePath"), error.getMessage());
    }

    @Test
    public void testEnrichmentWithFunctionInRolePathArrayRefused() {
        settings.put("rolePath", new JsonArray().add("roles").add("fn:getGoogleWorkspaceGroups"));
        settings.put("claimsEnrichment", new JsonObject().put("type", "http").put("endpoint", "http://enrich/claims"));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG"));
        assertTrue(error.getMessage().contains("rolePath"), error.getMessage());
    }

    @Test
    public void testEnrichmentWithFunctionRolePathOnOpaqueProviderRefused() {
        settings.remove("jwksUrl");
        settings.put("userInfoEndpoint", "http://host/userinfo");
        settings.put("rolePath", "fn:getGoogleWorkspaceGroups");
        settings.put("claimsEnrichment", new JsonObject().put("type", "http").put("endpoint", "http://enrich/claims"));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG"));
        assertTrue(error.getMessage().contains("rolePath"), error.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"fn:getGoogleWorkspaceGroup\"", "[\"fn:getGoogleWorkspaceGroups\"]", "[\"roles\", \"fn:other\"]"})
    public void testUnknownFunctionRolePathOnOpaqueProviderRefused(String rolePath) {
        settings.remove("jwksUrl");
        settings.put("userInfoEndpoint", "http://host/userinfo");
        settings.put("rolePath", Json.decodeValue(rolePath));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG"));
        assertTrue(error.getMessage().contains("rolePath"), error.getMessage());
    }

    @Test
    public void testGoogleGroupsClaimOfProviderIdentityPathRefused() {
        settings.put("userDisplayName", "upn");
        settings.put("claimsEnrichment", new JsonObject().put("type", "googleWorkspaceGroups").put("claim", "upn"));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG"));
        assertTrue(error.getMessage().contains("claimsEnrichment.claim"), error.getMessage());
    }

    @Test
    public void testFunctionRolePathOnJwtProviderMakesNoCall() {
        settings.put("disableJwtVerification", Boolean.TRUE);
        settings.put("rolePath", "fn:getGoogleWorkspaceGroups");
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        String token = JWT.create().withHeader(Map.of("kid", "kid1"))
                .withClaim("sub", "u1")
                .withClaim("email", "u1@example.com")
                .withClaim("groups", List.of("jwt-group"))
                .sign(Algorithm.RSA256((RSAPublicKey) keyPair.getPublic(), (RSAPrivateKey) keyPair.getPrivate()));

        Future<ExtractedClaims> result = identityProvider.extractClaimsFromJwt(JWT.decode(token));

        assertTrue(result.succeeded());
        assertEquals(List.of(), result.result().userRoles());
        verifyNoInteractions(client);
    }

    @Test
    public void testProviderWithoutEnrichmentMakesNoCall() {
        settings.remove("jwksUrl");
        settings.put("disableJwtVerification", true);
        IdentityProvider identityProvider = new IdentityProvider(settings, vertx, taskExecutor, client, url -> jwkProvider, "DEBUG");
        DecodedJWT jwt = JWT.decode(JWT.create().withClaim("sub", "u1").withClaim("roles", List.of("r1")).sign(Algorithm.none()));

        ExtractedClaims claims = identityProvider.extractClaimsFromJwt(jwt).result();

        assertEquals("u1", claims.userId());
        assertEquals(List.of("r1"), claims.userRoles());
        verifyNoInteractions(client);
    }

}
