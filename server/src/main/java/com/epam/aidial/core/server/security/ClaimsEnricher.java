package com.epam.aidial.core.server.security;

import com.epam.aidial.core.server.vertx.FutureUtil;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientRequest;
import io.vertx.core.http.HttpClientResponse;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.RequestOptions;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.http.HttpHeaders;

import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Adds claims to the claims of an accepted token, from an enrichment service ({@code type: http}: {@code GET {endpoint}}
 * with the caller's token, the allowed fields of a JSON object answer) or from Google Cloud Identity
 * ({@code type: googleWorkspaceGroups}: the user's direct groups under one claim). Answers are kept per user id on this
 * instance.
 */
@Slf4j
class ClaimsEnricher {

    private static final int MAX_BODY_BYTES = 64 * 1024;
    // a full Cloud Identity page (200 memberships, each with its group's description) is larger than an http answer
    private static final int MAX_GOOGLE_BODY_BYTES = 1024 * 1024;

    private static final String GOOGLE_CLOUD_IDENTITY = "https://content-cloudidentity.googleapis.com";
    private static final String GOOGLE_GROUPS_PATH = "/v1/groups/-/memberships:searchDirectGroups?query=member_key_id=='%s'";
    private static final long DEFAULT_TIMEOUT_MS = 2000;
    private static final long DEFAULT_CACHE_TTL_MS = 60_000;
    private static final List<String> DEFAULT_ALLOWED_CLAIMS = List.of("groups");
    private static final String DEFAULT_GROUPS_CLAIM = "groups";
    private static final String ON_FAILURE_CONTINUE = "continue";
    private static final String ON_FAILURE_REJECT = "reject";

    private static final Set<String> STANDARD_CLAIMS = Set.of("sub", "iss", "aud", "exp", "iat", "nbf", "azp", "scp", "scope");

    private static final String LABEL = "[A-Za-z0-9_]([A-Za-z0-9_-]*[A-Za-z0-9_])?";
    // a host name or a bracketed IPv6 literal, then an optional numeric port
    private static final Pattern AUTHORITY = Pattern.compile(
            "(" + LABEL + "(\\." + LABEL + ")*\\.?|\\[[0-9A-Fa-f:.]+])(:[0-9]{1,5})?");

    private final Vertx vertx;
    private final HttpClient client;
    private final Type type;
    private final String endpoint;
    private final String groupsClaim;
    private final Set<String> allowedClaims;
    private final Set<String> reservedClaims;
    private final Set<String> roleClaims;
    private final String rolesDelimiter;
    private final long timeoutMs;
    private final int maxBodyBytes;
    private final long cacheTtlMs;
    private final boolean rejectOnFailure;

    private final ConcurrentHashMap<String, Future<Answer>> answersByUserId = new ConcurrentHashMap<>();

    /**
     * The first segment of each of {@code identityPaths} is never taken from the service. A token string at one of
     * {@code rolePaths} is a list of roles when {@code rolesDelimiter} is set.
     */
    ClaimsEnricher(JsonObject settings, List<String[]> identityPaths, List<String[]> rolePaths, String rolesDelimiter,
                   Vertx vertx, HttpClient client) {
        Set<String> reserved = new HashSet<>(STANDARD_CLAIMS);
        for (String[] path : identityPaths) {
            if (path != null && path.length > 0) {
                reserved.add(path[0]);
            }
        }
        reservedClaims = Set.copyOf(reserved);
        roleClaims = rolePaths.stream().filter(path -> path.length == 1).map(path -> path[0]).collect(Collectors.toUnmodifiableSet());
        this.rolesDelimiter = rolesDelimiter;

        type = Type.of(settings.getString("type"));
        if (type == Type.HTTP) {
            endpoint = settings.getString("endpoint");
            if (endpoint == null || endpoint.isBlank()) {
                throw new IllegalArgumentException("claimsEnrichment.endpoint is missed");
            }
            groupsClaim = null;
            allowedClaims = Set.copyOf(readAllowedClaims(settings));
        } else {
            endpoint = StringUtils.removeEnd(readString(settings, "endpoint", GOOGLE_CLOUD_IDENTITY), "/");
            groupsClaim = readString(settings, "claim", DEFAULT_GROUPS_CLAIM);
            if (reservedClaims.contains(groupsClaim)) {
                throw new IllegalArgumentException("claimsEnrichment.claim cannot be '" + groupsClaim + "': the name is never taken from enrichment");
            }
            allowedClaims = Set.of(groupsClaim);
        }
        checkEndpoint(endpoint);
        maxBodyBytes = type == Type.HTTP ? MAX_BODY_BYTES : MAX_GOOGLE_BODY_BYTES;
        String onFailure = settings.getString("onFailure", ON_FAILURE_CONTINUE);
        if (!ON_FAILURE_CONTINUE.equals(onFailure) && !ON_FAILURE_REJECT.equals(onFailure)) {
            throw new IllegalArgumentException("claimsEnrichment.onFailure must be \"%s\" or \"%s\", got: %s"
                    .formatted(ON_FAILURE_CONTINUE, ON_FAILURE_REJECT, onFailure));
        }
        rejectOnFailure = ON_FAILURE_REJECT.equals(onFailure);
        timeoutMs = readPositive(settings, "timeoutMs", DEFAULT_TIMEOUT_MS);
        cacheTtlMs = readPositive(settings, "cacheTtlMs", DEFAULT_CACHE_TTL_MS);

        this.vertx = vertx;
        this.client = client;
        vertx.setPeriodic(cacheTtlMs, cacheTtlMs, id -> evictExpired());
    }

    private static void checkEndpoint(String endpoint) {
        String error = "claimsEnrichment.endpoint is not an http(s) URL with a valid host and port: " + endpoint;
        URL url;
        try {
            // URL, not URI: URI has no host for a name with '_' (docker-compose service names), which Vert.x accepts
            url = URI.create(endpoint).toURL();
        } catch (IllegalArgumentException | MalformedURLException e) {
            throw new IllegalArgumentException(error, e);
        }
        boolean http = "http".equalsIgnoreCase(url.getProtocol()) || "https".equalsIgnoreCase(url.getProtocol());
        if (!http || url.getAuthority() == null || !AUTHORITY.matcher(url.getAuthority()).matches() || url.getPort() > 65535) {
            throw new IllegalArgumentException(error);
        }
    }

    private static List<String> readAllowedClaims(JsonObject settings) {
        Object value = settings.getValue("allowedClaims");
        if (value == null) {
            return DEFAULT_ALLOWED_CLAIMS;
        }
        if (!(value instanceof JsonArray array)) {
            throw new IllegalArgumentException("claimsEnrichment.allowedClaims must be an array of claim names");
        }
        List<String> names = new ArrayList<>(array.size());
        for (Object name : array) {
            if (!(name instanceof String string) || string.isBlank()) {
                throw new IllegalArgumentException("claimsEnrichment.allowedClaims must be an array of claim names");
            }
            names.add(string);
        }
        return names;
    }

    private static String readString(JsonObject settings, String key, String defaultValue) {
        if (!settings.containsKey(key)) {
            return defaultValue;
        }
        if (!(settings.getValue(key) instanceof String value) || value.isBlank()) {
            throw new IllegalArgumentException("claimsEnrichment." + key + " must be a non-empty string");
        }
        return value;
    }

    private static long readPositive(JsonObject settings, String key, long defaultValue) {
        Object value = settings.getValue(key);
        if (value == null) {
            return defaultValue;
        }
        if (!(value instanceof Number number) || number.longValue() <= 0) {
            throw new IllegalArgumentException("claimsEnrichment." + key + " must be a positive number");
        }
        return number.longValue();
    }

    /**
     * The token's claims with the service's claims merged in. Fails with {@link ClaimsEnrichmentRejectedException} when
     * the service answers 401, and on any other failure when {@code onFailure} is {@code reject}.
     */
    Future<Map<String, Object>> enrich(Map<String, Object> tokenClaims, String userId, String accessToken) {
        return lookup(userId, tokenClaims, accessToken).transform(result -> {
            if (result.succeeded()) {
                return Future.succeededFuture(merge(tokenClaims, result.result().claims()));
            }
            Throwable error = result.cause();
            if (error instanceof ClaimsEnrichmentRejectedException || rejectOnFailure) {
                log.warn("Claims enrichment at '{}' failed, request rejected: {}", endpoint, error.getMessage());
                return Future.failedFuture(error instanceof ClaimsEnrichmentRejectedException
                        ? error : new ClaimsEnrichmentRejectedException(error.getMessage(), error));
            }
            log.warn("Claims enrichment at '{}' failed, continuing with the token's claims: {}", endpoint, error.getMessage());
            return Future.succeededFuture(tokenClaims);
        });
    }

    private Future<Answer> lookup(String userId, Map<String, Object> tokenClaims, String accessToken) {
        if (userId == null || userId.isBlank()) {
            return fetchAnswer(tokenClaims, accessToken);
        }
        Future<Answer> cached = answersByUserId.get(userId);
        if (cached != null && isExpired(cached)) {
            answersByUserId.remove(userId, cached);
        }
        return FutureUtil.shareLookup(answersByUserId, userId, () -> fetchAnswer(tokenClaims, accessToken));
    }

    private boolean isExpired(Future<Answer> future) {
        Answer answer = future.result();
        return answer != null && answer.expiresAt() <= System.currentTimeMillis();
    }

    private void evictExpired() {
        for (Map.Entry<String, Future<Answer>> entry : answersByUserId.entrySet()) {
            if (isExpired(entry.getValue())) {
                answersByUserId.remove(entry.getKey(), entry.getValue());
            }
        }
    }

    private Future<Answer> fetchAnswer(Map<String, Object> tokenClaims, String accessToken) {
        String url = endpoint;
        if (type == Type.GOOGLE_WORKSPACE_GROUPS) {
            if (!(tokenClaims.get(IdentityProvider.USER_EMAIL) instanceof String email)) {
                return Future.failedFuture("no '" + IdentityProvider.USER_EMAIL + "' claim to look up Google groups");
            }
            url = endpoint + GOOGLE_GROUPS_PATH.formatted(email);
        }
        Future<HttpClientRequest> started;
        try {
            started = client.request(new RequestOptions()
                    .setAbsoluteURI(url)
                    .setMethod(HttpMethod.GET)
                    .addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken));
        } catch (RuntimeException e) {
            // a failed future, not a throw: a throw would skip onFailure and reject every caller
            return Future.failedFuture(e);
        }
        Promise<Answer> promise = Promise.promise();
        long timer = vertx.setTimer(timeoutMs, id -> promise.tryFail("no answer within " + timeoutMs + " ms"));
        promise.future().onComplete(ignore -> vertx.cancelTimer(timer));
        started.onFailure(promise::tryFail).onSuccess(request -> {
            promise.future().onFailure(ignore -> request.reset());
            request.send().onFailure(promise::tryFail).onSuccess(response -> readAnswer(response, promise));
        });
        return promise.future();
    }

    private void readAnswer(HttpClientResponse response, Promise<Answer> promise) {
        if (response.statusCode() == 401) {
            // before the body: a body that is too large, late or cut off must not turn the rejection into onFailure
            response.exceptionHandler(ignore -> { }); // the reset that follows is expected, not an error to log
            promise.tryFail(new ClaimsEnrichmentRejectedException("the enrichment service rejected the token", null));
            return;
        }
        Buffer body = Buffer.buffer();
        response.exceptionHandler(promise::tryFail);
        response.handler(chunk -> {
            if (body.length() + chunk.length() > maxBodyBytes) {
                promise.tryFail("answer larger than " + maxBodyBytes + " bytes");
                return;
            }
            body.appendBuffer(chunk);
        });
        response.endHandler(ignore -> {
            if (!promise.future().isComplete()) {
                completeAnswer(response.statusCode(), body, promise);
            }
        });
    }

    private void completeAnswer(int status, Buffer body, Promise<Answer> promise) {
        if (status == 204) {
            promise.tryComplete(new Answer(new JsonObject(), computeExpiry()));
            return;
        }
        if (status != 200) {
            promise.tryFail("status " + status);
            return;
        }
        JsonObject answer;
        try {
            answer = body.toJsonObject();
        } catch (Exception e) {
            promise.tryFail("answer is not a JSON object");
            return;
        }
        try {
            promise.tryComplete(new Answer(type == Type.HTTP ? answer : toGroupsClaims(answer), computeExpiry()));
        } catch (RuntimeException e) {
            promise.tryFail("answer is not a Cloud Identity memberships list: " + e.getMessage());
        }
    }

    private JsonObject toGroupsClaims(JsonObject cloudIdentityAnswer) {
        List<String> groups = extractGroups(cloudIdentityAnswer);
        if (cloudIdentityAnswer.containsKey("nextPageToken")) {
            log.warn("Cloud Identity at '{}' has more groups than one page: only the first {} are used", endpoint, groups.size());
        }
        return groups.isEmpty() ? new JsonObject() : new JsonObject().put(groupsClaim, new JsonArray(groups));
    }

    /** The {@code groupKey.id} of each item of a Cloud Identity {@code searchDirectGroups} answer's {@code memberships}. */
    private static List<String> extractGroups(JsonObject response) {
        JsonArray memberships = response.getJsonArray("memberships");
        List<String> groups = new ArrayList<>();
        if (memberships != null) {
            for (int i = 0; i < memberships.size(); i++) {
                Optional.ofNullable(memberships.getJsonObject(i))
                        .map(membership -> membership.getJsonObject("groupKey"))
                        .map(groupKey -> groupKey.getString("id")).filter(StringUtils::isNotBlank).ifPresent(groups::add);
            }
        }
        return groups;
    }

    private long computeExpiry() {
        return System.currentTimeMillis() + cacheTtlMs;
    }

    private Map<String, Object> merge(Map<String, Object> tokenClaims, JsonObject serviceClaims) {
        if (serviceClaims.isEmpty()) {
            return tokenClaims;
        }
        Map<String, Object> merged = new HashMap<>(tokenClaims);
        for (String name : serviceClaims.fieldNames()) {
            if (!allowedClaims.contains(name) || reservedClaims.contains(name)) {
                continue;
            }
            Object serviceValue = serviceClaims.getValue(name);
            List<String> values = toStringValues(serviceValue);
            if (values == null) {
                continue;
            }
            Object tokenValue = merged.get(name);
            if (tokenValue == null) {
                merged.put(name, serviceValue instanceof String ? serviceValue : values);
            } else if (tokenValue instanceof List<?> tokenList) {
                merged.put(name, mergeValues(tokenList, values));
            } else if (tokenValue instanceof String tokenString && serviceValue instanceof JsonArray) {
                // a list is not split again when roles are read, so a delimited string is split here
                List<String> tokenValues = roleClaims.contains(name)
                        ? IdentityProvider.splitRoles(tokenString, rolesDelimiter) : List.of(tokenString);
                merged.put(name, mergeValues(tokenValues, values));
            }
        }
        return merged;
    }

    /** The value as a list of strings, or null when it is neither a string nor an array of strings. */
    private static List<String> toStringValues(Object value) {
        if (value instanceof String string) {
            return List.of(string);
        }
        if (!(value instanceof JsonArray array)) {
            return null;
        }
        List<String> strings = new ArrayList<>(array.size());
        for (Object item : array) {
            if (!(item instanceof String string)) {
                return null;
            }
            strings.add(string);
        }
        return strings;
    }

    private static List<Object> mergeValues(List<?> tokenValues, List<String> serviceValues) {
        LinkedHashSet<Object> union = new LinkedHashSet<>(tokenValues);
        union.addAll(serviceValues);
        return new ArrayList<>(union);
    }

    private enum Type {
        HTTP("http"), GOOGLE_WORKSPACE_GROUPS("googleWorkspaceGroups");

        private final String setting;

        Type(String setting) {
            this.setting = setting;
        }

        static Type of(String setting) {
            for (Type type : values()) {
                if (type.setting.equals(setting)) {
                    return type;
                }
            }
            String settings = Arrays.stream(values()).map(type -> "\"" + type.setting + "\"").collect(Collectors.joining(" or "));
            throw new IllegalArgumentException("claimsEnrichment.type must be " + settings + ", got: " + setting);
        }
    }

    private record Answer(JsonObject claims, long expiresAt) {
    }
}
