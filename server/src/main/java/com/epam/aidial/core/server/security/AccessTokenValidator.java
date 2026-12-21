package com.epam.aidial.core.server.security;

import com.auth0.jwk.JwkProvider;
import com.auth0.jwk.UrlJwkProvider;
import com.auth0.jwt.exceptions.JWTDecodeException;
import com.auth0.jwt.interfaces.DecodedJWT;
import com.epam.aidial.core.config.ResourceAuthSettings;
import com.epam.aidial.core.server.http.HttpProxySelector;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.server.vertx.FutureUtil;
import com.epam.aidial.core.storage.tracing.BlockingCallTracer;
import com.google.common.annotations.VisibleForTesting;
import io.vertx.core.CompositeFuture;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientOptions;
import io.vertx.core.json.JsonObject;
import io.vertx.core.net.ProxyOptions;
import lombok.extern.slf4j.Slf4j;

import java.net.MalformedURLException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import javax.annotation.Nullable;

@Slf4j
public class AccessTokenValidator {

    private static final long USER_INFO_EXP_PERIOD_MS = TimeUnit.MINUTES.toMillis(1);

    private final List<IdentityProvider> providers = new ArrayList<>();

    private final ConcurrentMap<String, Future<UserInfoResult>> userInfoCache = new ConcurrentHashMap<>();

    public AccessTokenValidator(JsonObject idpConfig, Vertx vertx, AsyncTaskExecutor taskExecutor, HttpClient client,
                                String claimsLogLevel) {
        this(idpConfig, vertx, taskExecutor, client, new HttpClientOptions(), claimsLogLevel, BlockingCallTracer.NOOP);
    }

    public AccessTokenValidator(JsonObject idpConfig, Vertx vertx, AsyncTaskExecutor taskExecutor, HttpClient client,
                                HttpClientOptions clientOptions, String claimsLogLevel, BlockingCallTracer blockingCallTracer) {
        int size = idpConfig.size();
        if (size < 1) {
            throw new IllegalArgumentException("At least one identity provider is required");
        }
        GetUserRoleFunctionFactory factory = new GetUserRoleFunctionFactory(client);
        ProxyOptions proxyOptions = clientOptions.getProxyOptions();
        ProxySelector jwksProxySelector = (proxyOptions == null) ? null
                : new HttpProxySelector(proxyOptions, clientOptions.getNonProxyHosts());
        for (String idpKey : idpConfig.fieldNames()) {
            providers.add(new IdentityProvider(idpConfig.getJsonObject(idpKey), vertx, taskExecutor, client, clientOptions, jwksUrl -> {
                try {
                    URI uri = URI.create(jwksUrl);
                    URL url = uri.toURL();
                    Proxy proxy = (jwksProxySelector == null) ? null : jwksProxySelector.select(uri).getFirst();
                    JwkProvider jwkProvider = new UrlJwkProvider(url, null, null, proxy);
                    return kid -> blockingCallTracer.trace("auth.jwks.fetch", () -> jwkProvider.get(kid));
                } catch (MalformedURLException e) {
                    throw new IllegalArgumentException(e);
                }
            }, factory, claimsLogLevel));
        }
        vertx.setPeriodic(0, USER_INFO_EXP_PERIOD_MS, event -> evictExpiredUserInfo());
    }

    private void evictExpiredUserInfo() {
        long currentTime = System.currentTimeMillis();
        for (Map.Entry<String, Future<UserInfoResult>> entry : userInfoCache.entrySet()) {
            UserInfoResult result = entry.getValue().result();
            if (result != null && result.expirationTime() <= currentTime) {
                userInfoCache.remove(entry.getKey());
            }
        }
    }

    public Future<ExtractedClaims> extractClaims(String authHeader) {
        String accessToken = null;
        try {
            if (authHeader == null) {
                return Future.succeededFuture();
            }
            accessToken = Objects.requireNonNull(extractTokenFromHeader(authHeader), "Access token must be presented in Auth header");
            if (providers.size() == 1) {
                IdentityProvider provider =  providers.get(0);
                return extractClaims(accessToken, provider);
            }
            DecodedJWT jwt = IdentityProvider.decodeJwtToken(accessToken);
            return extractClaimsFromJwt(jwt);
        } catch (JWTDecodeException e) {
            log.debug("JWT decoding error occurred: {}. Try to extract claims from user info endpoint.", e.getMessage());
            // access token is not JWT. let's try to extract claims from user info
            return extractClaimsFromUserInfo(accessToken);
        } catch (Throwable e) {
            log.error("Error occurred on processing access token from authorization header", e);
            return Future.failedFuture(e);
        }
    }

    private Future<ExtractedClaims> extractClaims(String accessToken, IdentityProvider provider) {
        if (provider.hasUserinfoUrl()) {
            return extractClaimsFromUserInfo(accessToken, () -> createUserInfoResultFuture(accessToken, provider));
        } else {
            DecodedJWT jwt = IdentityProvider.decodeJwtToken(accessToken);
            return provider.extractClaimsFromJwt(jwt);
        }
    }

    private Future<ExtractedClaims> extractClaimsFromJwt(DecodedJWT jwt) {
        for (IdentityProvider idp : providers) {
            if (idp.match(jwt)) {
                return idp.extractClaimsFromJwt(jwt);
            }
        }
        return Future.failedFuture(new IllegalArgumentException("Unknown Identity Provider"));
    }

    private Future<ExtractedClaims> extractClaimsFromUserInfo(String accessToken) {
        try {
            return extractClaimsFromUserInfo(accessToken, () -> createUserInfoResultFuture(accessToken));
        } catch (Throwable exp) {
            return Future.failedFuture(exp);
        }
    }

    private Future<ExtractedClaims> extractClaimsFromUserInfo(String accessToken, Supplier<Future<UserInfoResult>> fn) {
        return FutureUtil.shareLookup(userInfoCache, accessToken, fn).map(UserInfoResult::claims);
    }

    /**
     * The offline client of the provider that issued the caller's token, or {@code null} when that provider has
     * none configured. The provider itself stays inside this package.
     *
     * @throws IllegalArgumentException when no token is presented or no provider matches.
     * @throws JWTDecodeException when the access token is opaque, so the issuer cannot be read from it.
     */
    public ResourceAuthSettings resolveOfflineClient(String authHeader) {
        return resolveProvider(authHeader).getOfflineClient();
    }

    /**
     * As above, for a recorded issuer — the refresh path, where there is no caller token to match on.
     *
     * @throws IllegalArgumentException when no provider matches.
     */
    public ResourceAuthSettings resolveOfflineClientByIssuer(String issuer) {
        return resolveProviderByIssuer(issuer).getOfflineClient();
    }

    /** The user id the caller's provider derives from an ID token, via the same {@code userIdPath} as a request. */
    public String resolveIdTokenUserId(String authHeader, String idToken) {
        return resolveProvider(authHeader).extractUserIdFromIdToken(idToken);
    }

    /** Issuer claim of an ID token, recorded at sign-in so a later refresh can find the provider again. */
    public String extractIdTokenIssuer(String idToken) {
        return IdentityProvider.decodeJwtToken(idToken).getIssuer();
    }

    /**
     * The provider that issued the caller's token. A userinfo-only provider carries no {@code issuerPattern} and so
     * can never match here, and cannot offer offline credentials.
     *
     * @throws IllegalArgumentException when no token is presented or no provider matches.
     * @throws JWTDecodeException when the access token is opaque, so the issuer cannot be read from it.
     */
    IdentityProvider resolveProvider(String authHeader) {
        String accessToken = extractTokenFromHeader(authHeader);
        if (accessToken == null) {
            throw new IllegalArgumentException("Access token must be presented in Auth header");
        }
        // The single-provider answer never needs the issuer, which keeps opaque tokens usable there.
        if (providers.size() == 1) {
            return providers.get(0);
        }
        return resolveProviderByIssuer(IdentityProvider.decodeJwtToken(accessToken).getIssuer());
    }

    /**
     * The provider for a recorded issuer, for refreshes where there is no caller token to match on.
     *
     * @throws IllegalArgumentException when no provider matches.
     */
    IdentityProvider resolveProviderByIssuer(String issuer) {
        if (providers.size() == 1) {
            IdentityProvider provider = providers.get(0);
            // The only candidate, but an issuer it explicitly disclaims means the record was minted by an identity
            // provider that is no longer configured — refreshing it against this one would use the wrong client.
            if (issuer != null && provider.hasIssuerPattern() && !provider.matchesIssuer(issuer)) {
                throw new IllegalArgumentException("Unknown Identity Provider for issuer: " + issuer);
            }
            return provider;
        }
        for (IdentityProvider idp : providers) {
            if (idp.matchesIssuer(issuer)) {
                return idp;
            }
        }
        throw new IllegalArgumentException("Unknown Identity Provider for issuer: " + issuer);
    }

    private Future<UserInfoResult> createUserInfoResultFuture(String accessToken, IdentityProvider idp) {
        Promise<UserInfoResult> promise = Promise.promise();
        idp.extractClaimsFromUserInfo(accessToken).map(claims -> {
            UserInfoResult result = to(claims);
            promise.complete(result);
            return null;
        }).onFailure(promise::fail);
        return promise.future();
    }

    private Future<UserInfoResult> createUserInfoResultFuture(String accessToken) {
        Promise<UserInfoResult> promise = Promise.promise();
        List<Future<ExtractedClaims>> futures = new ArrayList<>();
        boolean enriched = false;
        for (IdentityProvider idp : providers) {
            if (idp.hasUserinfoUrl()) {
                futures.add(idp.extractClaimsFromUserInfo(accessToken));
                enriched |= idp.hasClaimsEnrichment();
            }
        }
        // with enrichment, wait for every provider: one that owns the token and rejects it must win over another's success
        CompositeFuture answers = enriched ? Future.join(futures) : Future.any(futures);
        answers.onComplete(ignore -> {
            for (int i = 0; i < answers.size(); i++) {
                if (answers.failed(i) && answers.cause(i) instanceof ClaimsEnrichmentRejectedException rejected) {
                    promise.fail(rejected);
                    return;
                }
            }
            for (int i = 0; i < answers.size(); i++) {
                if (answers.succeeded(i)) {
                    promise.complete(to(answers.resultAt(i)));
                    return;
                }
            }
            promise.fail(answers.failed() ? answers.cause()
                    : new IdpNotFoundException("IdP is not found in Core settings to support user info endpoint for extracting user claims from access token."));
        });
        return promise.future();
    }

    private UserInfoResult to(ExtractedClaims claims) {
        return new UserInfoResult(claims, System.currentTimeMillis() + USER_INFO_EXP_PERIOD_MS);
    }

    @Nullable
    public static String extractTokenFromHeader(String authHeader) {
        if (authHeader == null) {
            return null;
        }
        String[] parts = authHeader.split(" ");
        if (parts.length < 2) {
            throw new IllegalArgumentException(String.format("Bad Authorization header format: expected <auth-scheme> <access_token> but got %d parts", parts.length));
        }
        return parts[1];
    }

    @VisibleForTesting
    void setProviders(List<IdentityProvider> providers) {
        this.providers.clear();
        this.providers.addAll(providers);
    }

    private record UserInfoResult(ExtractedClaims claims, long expirationTime) {
    }
}
