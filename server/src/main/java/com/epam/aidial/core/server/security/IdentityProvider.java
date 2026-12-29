package com.epam.aidial.core.server.security;

import com.auth0.jwk.Jwk;
import com.auth0.jwk.JwkException;
import com.auth0.jwk.JwkProvider;
import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.interfaces.Claim;
import com.auth0.jwt.interfaces.DecodedJWT;
import com.auth0.jwt.interfaces.Verification;
import com.epam.aidial.core.config.AuthenticationType;
import com.epam.aidial.core.config.ResourceAuthSettings;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.server.vertx.FutureUtil;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientOptions;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.RequestOptions;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.http.HttpHeaders;
import org.slf4j.event.Level;

import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPublicKey;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static java.util.Collections.EMPTY_LIST;

@Slf4j
public class IdentityProvider {

    public static final String USER_SUB = "sub";
    public static final String USER_OID = "oid";
    public static final String USER_EMAIL = "email";

    // for an opaque-token provider, stands for rolePath GOOGLE_GROUPS_CLAIM plus GOOGLE_GROUPS_ENRICHMENT
    private static final String GOOGLE_GROUPS_ROLE_PATH = "fn:getGoogleWorkspaceGroups";
    private static final String GOOGLE_GROUPS_CLAIM = "groups";
    private static final JsonObject GOOGLE_GROUPS_ENRICHMENT = new JsonObject()
            .put("type", "googleWorkspaceGroups").put("claim", GOOGLE_GROUPS_CLAIM).put("onFailure", "reject").put("timeoutMs", 10_000);

    // path(s) to the claim of user roles in JWT
    private final List<String[]> rolePaths = new ArrayList<>();

    // path to the claim containing the cost object
    private final String[] costObjectPath;

    // Delimiter to split the roles if they are set as a single String
    private final String rolesDelimiter;

    private JwkProvider jwkProvider;

    private URL userInfoUrl;

    // in memory cache store results obtained from JWK provider
    private final ConcurrentHashMap<String, Future<JwkResult>> cache = new ConcurrentHashMap<>();

    // the name of the claim in JWT to extract user email
    private final String loggingKey;
    // random salt is used to digest user email
    private final String loggingSalt;

    // the flag determines if user email should be obfuscated
    private final boolean obfuscateUserEmail;

    private final AsyncTaskExecutor taskExecutor;

    private final HttpClient client;
    private final HttpClientOptions clientOptions;

    // the duration is how many milliseconds success JWK result should be stored in the cache
    private final long positiveCacheExpirationMs;

    // the duration is how many milliseconds failed JWK result should be stored in the cache
    private final long negativeCacheExpirationMs;

    // the pattern is used to match if the given JWT can be verified by the current provider
    private Pattern issuerPattern;

    // the flag disables JWT verification
    private final boolean disableJwtVerification;

    private final String audience;

    /** OAuth client used to obtain offline credentials on a user's behalf; null unless configured. */
    @Getter
    private final ResourceAuthSettings offlineClient;

    /**
     * The path to the claim to extract user display name
     */
    private final String[] userDisplayName;

    /**
     * The path to the claim to extract user ID
     */
    private final String[] userIdPath;

    /**
     * The path to the claim to extract the user's email address
     */
    private final String[] userEmailPath;

    /**
     * Claim paths to log for debugging purposes
     */
    private final Map<String, String[]> claimPathsToLog;

    /**
     * The log level for claim logging. Defaults to DEBUG.
     */
    private final Level claimsLogLevel;

    // null without a claimsEnrichment block or the fn:getGoogleWorkspaceGroups alias
    private final ClaimsEnricher enricher;

    IdentityProvider(JsonObject settings, Vertx vertx, AsyncTaskExecutor taskExecutor, HttpClient client,
                            Function<String, JwkProvider> jwkProviderSupplier, String claimsLogLevel) {
        this(settings, vertx, taskExecutor, client, new HttpClientOptions(), jwkProviderSupplier, claimsLogLevel);
    }

    IdentityProvider(JsonObject settings, Vertx vertx, AsyncTaskExecutor taskExecutor, HttpClient client, HttpClientOptions clientOptions,
                            Function<String, JwkProvider> jwkProviderSupplier, String claimsLogLevel) {
        if (settings == null) {
            throw new IllegalArgumentException("Identity provider settings are missed");
        }
        this.claimsLogLevel = Level.valueOf(claimsLogLevel.toUpperCase());
        this.taskExecutor = taskExecutor;
        this.client = client;
        this.clientOptions = clientOptions;

        positiveCacheExpirationMs = settings.getLong("positiveCacheExpirationMs", TimeUnit.MINUTES.toMillis(10));
        negativeCacheExpirationMs = settings.getLong("negativeCacheExpirationMs", TimeUnit.SECONDS.toMillis(10));

        disableJwtVerification = settings.getBoolean("disableJwtVerification", false);
        String jwksUrl = settings.getString("jwksUrl");
        String userinfoEndpoint = settings.getString("userInfoEndpoint");
        boolean supportJwt = jwksUrl != null || disableJwtVerification;
        boolean supportUserInfo = userinfoEndpoint != null;

        if ((!supportJwt && !supportUserInfo) || (supportJwt && supportUserInfo)) {
            throw new IllegalArgumentException("Either jwksUrl or userinfoEndpoint must be provided or disableJwtVerification is set to true");
        } else if (supportJwt) {
            if (jwksUrl != null) {
                jwkProvider = jwkProviderSupplier.apply(jwksUrl);
            }
            String issuerPatternStr = settings.getString("issuerPattern");
            if (issuerPatternStr != null) {
                issuerPattern = Pattern.compile(issuerPatternStr);
            }
        } else {
            try {
                userInfoUrl = (new URI(userinfoEndpoint)).toURL();
            } catch (MalformedURLException | URISyntaxException e) {
                throw new IllegalArgumentException(e);
            }
        }

        Object rolePathObj = Objects.requireNonNull(settings.getValue("rolePath"), "rolePath is missed");
        List<String> rolePathList;
        JsonObject enrichment = settings.getJsonObject("claimsEnrichment");

        if (rolePathObj instanceof String rolePathStr) {
            rolePathList = List.of(rolePathStr);
        } else if (rolePathObj instanceof JsonArray rolePathArray) {
            rolePathList = rolePathArray.stream().map(o -> (String) o).toList();
        } else {
            throw new IllegalArgumentException("rolePath should be either String or Array");
        }
        if (enrichment != null && rolePathList.stream().anyMatch(path -> path.startsWith("fn:"))) {
            throw new IllegalArgumentException("claimsEnrichment cannot be set with a function rolePath: a provider has one enricher");
        }
        // opaque-token providers only: a JWT provider reads this rolePath as a claim path
        if (userInfoUrl != null && rolePathObj instanceof String rolePath && GOOGLE_GROUPS_ROLE_PATH.equals(rolePath)) {
            enrichment = GOOGLE_GROUPS_ENRICHMENT.copy();
            rolePathList = List.of(GOOGLE_GROUPS_CLAIM);
        }
        if (userInfoUrl != null && rolePathList.stream().anyMatch(path -> path.startsWith("fn:"))) {
            throw new IllegalArgumentException("rolePath has an unknown function: an opaque-token provider supports only \""
                    + GOOGLE_GROUPS_ROLE_PATH + "\" as the whole rolePath");
        }

        for (String rolePath : rolePathList) {
            rolePaths.add(rolePath.split("\\."));
        }

        costObjectPath = getCostObjectPath(settings);
        rolesDelimiter = settings.getString("rolesDelimiter");

        loggingKey = settings.getString("loggingKey");
        if (loggingKey != null) {
            loggingSalt = Objects.requireNonNull(settings.getString("loggingSalt"), "loggingSalt is missed");
        } else {
            loggingSalt = null;
        }

        obfuscateUserEmail = settings.getBoolean("obfuscateUserEmail", true);

        audience = settings.getString("audience", null);

        offlineClient = parseOfflineClient(settings.getJsonObject("offlineClient"));

        userDisplayName = getClaimPath(settings, "userDisplayName", null);

        userIdPath = getClaimPath(settings, "userIdPath", new String[]{USER_SUB});

        userEmailPath = getClaimPath(settings, "userEmailPath", new String[]{USER_EMAIL});

        claimPathsToLog = getAsStringList(settings, "claimPathsToLog", List.of(USER_SUB, USER_OID, USER_EMAIL)).stream()
                        .collect(Collectors.toMap(
                                Function.identity(),
                                IdentityProvider::parseClaimPath,
                                (a, b) -> a,
                                LinkedHashMap::new));

        String[] loggingKeyPath = loggingKey == null ? null : parseClaimPath(loggingKey);
        enricher = enrichment == null ? null : new ClaimsEnricher(enrichment,
                Arrays.asList(userIdPath, userEmailPath, userDisplayName, costObjectPath, loggingKeyPath), rolePaths, rolesDelimiter, vertx, client);

        long period = Math.min(negativeCacheExpirationMs, positiveCacheExpirationMs);
        vertx.setPeriodic(0, period, event -> evictExpiredJwks());
    }

    /**
     * {@code costObjectPath}, or the deprecated {@code projectPath} when only that one is set.
     */
    private static String[] getCostObjectPath(JsonObject settings) {
        if (settings.containsKey("projectPath")) {
            if (settings.containsKey("costObjectPath")) {
                log.warn("Identity provider setting projectPath is ignored: costObjectPath is set");
            } else {
                log.warn("Identity provider setting projectPath is deprecated, use costObjectPath");
            }
        }
        return getClaimPath(settings, "costObjectPath", getClaimPath(settings, "projectPath", null));
    }

    private static String[] getClaimPath(JsonObject settings, String claimName, String[] defaultPath) {
        return settings.containsKey(claimName) ? parseClaimPath(settings.getString(claimName)) : defaultPath;
    }

    /** Modelled as {@link ResourceAuthSettings} so the token service handles it without a parallel code path. */
    private static ResourceAuthSettings parseOfflineClient(JsonObject offlineClient) {
        if (offlineClient == null) {
            return null;
        }
        String clientId = Objects.requireNonNull(offlineClient.getString("clientId"), "offlineClient.clientId is missed");
        String tokenEndpoint = Objects.requireNonNull(offlineClient.getString("tokenEndpoint"), "offlineClient.tokenEndpoint is missed");
        String authorizationEndpoint = Objects.requireNonNull(
                offlineClient.getString("authorizationEndpoint"), "offlineClient.authorizationEndpoint is missed");
        return ResourceAuthSettings.builder()
                .authenticationType(AuthenticationType.OAUTH)
                .clientId(clientId)
                .clientSecret(offlineClient.getString("clientSecret"))
                .authorizationEndpoint(authorizationEndpoint)
                .tokenEndpoint(tokenEndpoint)
                .redirectUri(offlineClient.getString("redirectUri"))
                .scopesSupported(getAsStringList(offlineClient, "scopes", List.of("openid", "offline_access")))
                .build();
    }

    private static List<String> getAsStringList(JsonObject settings, String key, List<String> defaultValue) {
        if (!settings.containsKey(key)) {
            return defaultValue;
        }
        Object value = settings.getValue(key);
        if (value instanceof String string) {
            if (StringUtils.isBlank(string)) {
                throw new IllegalArgumentException(key + " should not contain blank values");
            }
            return List.of(string);
        }

        if (value instanceof JsonArray array) {
            List<String> result = new ArrayList<>(array.size());
            for (int i = 0; i < array.size(); i++) {
                String string = array.getString(i);
                if (StringUtils.isBlank(string)) {
                    throw new IllegalArgumentException(key + " should not contain blank values");
                }
                result.add(string);
            }
            return result;
        }

        throw new IllegalArgumentException(key + " should be either String or Array");
    }

    private static String[] parseClaimPath(String claimPath) {
        return claimPath.split("\\.");
    }

    private void evictExpiredJwks() {
        long currentTime = System.currentTimeMillis();
        for (Map.Entry<String, Future<JwkResult>> entry : cache.entrySet()) {
            Future<JwkResult> future = entry.getValue();
            if (future.result() != null && future.result().expirationTime() <= currentTime) {
                cache.remove(entry.getKey());
            }
        }
    }

    private List<String> extractUserRoles(Map<String, Object> map) {
        List<String> result = new ArrayList<>();
        for (String[] rolePath : rolePaths) {
            result.addAll(extractUserRoles(map, rolePath));
        }
        return result;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private List<String> extractUserRoles(Map<String, Object> map, String[] rolePath) {
        Object field = extractClaim(map, rolePath);

        if (field instanceof List list) {
            return list;
        }
        if (field instanceof String string) {
            return splitRoles(string, rolesDelimiter);
        }
        return EMPTY_LIST;
    }

    static List<String> splitRoles(String rolesString, String rolesDelimiter) {
        if (rolesDelimiter == null) {
            return List.of(rolesString);
        }
        return Arrays.stream(rolesString.split(rolesDelimiter))
                .filter(s -> !s.isBlank())
                .toList();
    }

    public static DecodedJWT decodeJwtToken(String encodedToken) {
        return JWT.decode(encodedToken);
    }

    private Future<JwkResult> getJwk(String kid) {
        return FutureUtil.shareLookup(cache, kid, () -> taskExecutor.submit(() -> {
            JwkResult jwkResult;
            long currentTime = System.currentTimeMillis();
            try {
                Jwk jwk = jwkProvider.get(kid);
                jwkResult = new JwkResult(jwk, null, currentTime + positiveCacheExpirationMs);
            } catch (Exception e) {
                jwkResult = new JwkResult(null, e, currentTime + negativeCacheExpirationMs);
            }
            return jwkResult;
        }));
    }

    private Future<DecodedJWT> verifyJwt(DecodedJWT jwt) {
        String kid = jwt.getKeyId();
        Future<JwkResult> future = getJwk(kid);
        return future.map(jwkResult -> verifyJwt(jwt, jwkResult));
    }

    private DecodedJWT verifyJwt(DecodedJWT jwt, JwkResult jwkResult) {
        Exception error = jwkResult.error();
        if (error != null) {
            throw new RuntimeException(error);
        }
        Jwk jwk = jwkResult.jwk();
        try {
            Verification verification = JWT.require(Algorithm.RSA256((RSAPublicKey) jwk.getPublicKey(), null));
            if (audience != null) {
                verification.withAudience(audience);
            }
            return verification.build().verify(jwt);
        } catch (JwkException e) {
            throw new RuntimeException(e);
        }
    }

    private static String extractStringClaim(Map<String, Object> claims, String[] path) {
        if (path == null) {
            return null;
        }
        Object field = extractClaim(claims, path);

        if (field instanceof String value) {
            return value;
        }
        return null;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object extractClaim(Map<String, Object> claims, String[] claimPath) {
        for (int i = 0; i < claimPath.length - 1; i++) {
            if (claims.get(claimPath[i]) instanceof Map next) {
                claims = next;
            } else {
                return null;
            }
        }
        return claims.get(claimPath[claimPath.length - 1]);
    }

    private String extractUserHash(String keyClaim) {
        if (keyClaim != null && obfuscateUserEmail) {
            String keyClaimWithSalt = loggingSalt + keyClaim;
            byte[] hash;
            try {
                // a digest per call: MessageDigest is not thread-safe, and requests are validated on several event loops at once
                hash = MessageDigest.getInstance("SHA-256").digest(keyClaimWithSalt.getBytes(StandardCharsets.UTF_8));
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }

            StringBuilder hashString = new StringBuilder();
            for (byte b : hash) {
                hashString.append(String.format("%02x", b));
            }

            return hashString.toString();
        }

        return keyClaim;
    }

    /**
     * Extracts user claims from user context. Currently only strings or list of strings/primitives supported.
     * If any other type provided - claim value will not be extracted, see IdentityProviderTest.testExtractClaims_13()
     *
     * @param map - user context
     * @return map of extracted user claims
     */
    private ObjectNode extractUserClaims(Map<String, Object> map) {
        return ProxyUtil.MAPPER.valueToTree(map);
    }

    Future<ExtractedClaims> extractClaimsFromJwt(DecodedJWT decodedJwt) {
        if (decodedJwt == null) {
            return Future.failedFuture(new IllegalArgumentException("decoded JWT must not be null"));
        }
        if (disableJwtVerification) {
            return from(decodedJwt);
        }
        return verifyJwt(decodedJwt).compose(this::from);
    }

    Future<ExtractedClaims> extractClaimsFromUserInfo(String accessToken) {
        RequestOptions options = new RequestOptions()
                .setAbsoluteURI(userInfoUrl)
                .setMethod(HttpMethod.GET)
                .setConnectTimeout(clientOptions.getConnectTimeout())
                .setIdleTimeout(clientOptions.getIdleTimeout());

        Promise<ExtractedClaims> promise = Promise.promise();
        client.request(options).onFailure(promise::fail).onSuccess(request -> {
            request.putHeader(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken);
            request.send().onFailure(promise::fail).onSuccess(response -> {
                if (response.statusCode() != 200) {
                    promise.fail(String.format("UserInfo endpoint '%s' is failed with http code %d", userInfoUrl, response.statusCode()));
                    return;
                }
                response.body().map(body -> {
                    try {
                        JsonObject json = body.toJsonObject();
                        from(accessToken, json, promise);
                    } catch (Throwable e) {
                        promise.fail(e);
                    }
                    return null;
                }).onFailure(promise::fail);
            });
        });
        return promise.future().onFailure(error -> log.warn("Can't extract claims from user info endpoint '{}':", userInfoUrl, error));
    }

    private static Map<String, Object> claimsOf(DecodedJWT jwt) {
        Map<String, Object> map = new HashMap<>();
        for (Map.Entry<String, Claim> e : jwt.getClaims().entrySet()) {
            map.put(e.getKey(), e.getValue().as(Object.class));
        }
        return map;
    }

    private Future<ExtractedClaims> from(DecodedJWT jwt) {
        String userKey = jwt.getClaim(loggingKey).asString();
        return enrich(claimsOf(jwt), jwt.getToken()).map(merged -> {
            logClaims(merged);
            return toExtractedClaims(merged, userKey);
        });
    }

    private void from(String accessToken, JsonObject userInfo, Promise<ExtractedClaims> promise) {
        String userKey = loggingKey == null ? null : userInfo.getString(loggingKey);
        Map<String, Object> map = userInfo.getMap();
        // map, not onSuccess: a throw in an onSuccess handler would leave the promise incomplete
        enrich(map, accessToken).map(merged -> {
            logClaims(merged);
            return toExtractedClaims(merged, userKey);
        }).onComplete(promise);
    }

    private Future<Map<String, Object>> enrich(Map<String, Object> claims, String accessToken) {
        if (enricher == null) {
            return Future.succeededFuture(claims);
        }
        return enricher.enrich(claims, extractStringClaim(claims, userIdPath), accessToken);
    }

    private ExtractedClaims toExtractedClaims(Map<String, Object> map, String userKey) {
        return new ExtractedClaims(
                extractStringClaim(map, userIdPath),
                extractUserRoles(map),
                extractUserHash(userKey),
                extractUserClaims(map),
                extractStringClaim(map, costObjectPath),
                extractStringClaim(map, userDisplayName),
                extractStringClaim(map, userEmailPath),
                costObjectPath != null);
    }

    private void logClaims(Map<String, Object> claims) {
        if (claimPathsToLog.isEmpty()) {
            return;
        }

        if (log.isEnabledForLevel(claimsLogLevel)) {
            String message = claimPathsToLog.keySet().stream()
                    .map(claim -> claim + "=" + extractClaim(claims, claimPathsToLog.get(claim)))
                    .collect(Collectors.joining(", "));
            log.atLevel(claimsLogLevel).log("User login: {}", message);
        }
    }

    /** The user id this provider would derive from an ID token, via the same {@code userIdPath} as a request. */
    String extractUserIdFromIdToken(String idToken) {
        return extractStringClaim(claimsOf(decodeJwtToken(idToken)), userIdPath);
    }

    boolean matchesIssuer(String issuer) {
        return issuerPattern != null && issuer != null && issuerPattern.matcher(issuer).matches();
    }

    /** Whether the provider can disclaim an issuer at all — without a pattern, a non-match proves nothing. */
    boolean hasIssuerPattern() {
        return issuerPattern != null;
    }

    boolean match(DecodedJWT jwt) {
        return matchesIssuer(jwt.getIssuer());
    }

    boolean hasClaimsEnrichment() {
        return enricher != null;
    }

    boolean hasUserinfoUrl() {
        return userInfoUrl != null;
    }

    private record JwkResult(Jwk jwk, Exception error, long expirationTime) {
    }
}
