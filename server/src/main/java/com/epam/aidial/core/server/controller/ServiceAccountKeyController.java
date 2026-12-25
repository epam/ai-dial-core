package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.config.Key;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.config.ConfigPostProcessor;
import com.epam.aidial.core.server.config.KeyValidator;
import com.epam.aidial.core.server.config.MergedConfigStore;
import com.epam.aidial.core.server.config.SecretFieldProcessor;
import com.epam.aidial.core.server.security.ConfigAuthorizationService;
import com.epam.aidial.core.server.security.Operation;
import com.epam.aidial.core.server.service.config.ConfigEntityCodec;
import com.epam.aidial.core.server.util.BucketBuilder;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import com.epam.aidial.core.storage.util.EtagHeader;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.Future;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpMethod;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.tuple.Pair;

import java.nio.charset.StandardCharsets;

/**
 * Serves {@code /v1/keys/<sa-id>/<name>}: the key records stored in the space of a service account, for admins. A key
 * stored here is a record only: it is not registered with the key store or the merged config, so its secret does not
 * authenticate a request.
 */
@Slf4j
public class ServiceAccountKeyController implements Controller {

    private static final String ALLOW_HEADER = "GET, PUT, DELETE";

    private final ProxyContext context;
    private final ConfigAuthorizationService authorizationService;
    private final ResourceService resourceService;
    private final AsyncTaskExecutor taskExecutor;
    private final SecretFieldProcessor secretFieldProcessor;
    private final String bucket;
    private final String path;

    public ServiceAccountKeyController(Proxy proxy, ProxyContext context, String bucket, String path) {
        this.context = context;
        this.authorizationService = proxy.getConfigAuthService();
        this.resourceService = proxy.getResourceService();
        this.taskExecutor = proxy.getTaskExecutor();
        this.secretFieldProcessor = ((MergedConfigStore) proxy.getConfigStore()).getSecretFieldProcessor();
        this.bucket = bucket;
        this.path = path == null ? "" : path;
    }

    // Documented with the keys of the config API: /v1/keys/{bucket}/{path}, where the bucket is `platform` or a service account id.
    @Override
    public Future<?> handle() {
        HttpMethod method = context.getRequest().method();
        Operation operation = method == HttpMethod.GET || method == HttpMethod.HEAD ? Operation.READ : Operation.WRITE;
        if (!authorizationService.isAuthorized(context, ResourceTypes.PROJECT_KEY.urlSegment(), path, bucket, operation)) {
            context.respond(HttpStatus.FORBIDDEN, "Forbidden");
            return Future.succeededFuture();
        }

        if (method == HttpMethod.GET || method == HttpMethod.HEAD) {
            return handleGet();
        }
        if (method == HttpMethod.PUT) {
            return handlePut();
        }
        if (method == HttpMethod.DELETE) {
            return handleDelete();
        }
        context.putHeader("Allow", ALLOW_HEADER);
        context.respond(HttpStatus.METHOD_NOT_ALLOWED, "Not implemented");
        return Future.succeededFuture();
    }

    private ResourceDescriptor describe() {
        if (path.isEmpty() || !ConfigPostProcessor.ENTITY_NAME_PATTERN.matcher(path).matches() || path.indexOf('%') >= 0) {
            throw new HttpException(HttpStatus.BAD_REQUEST, "Invalid key name: must match " + ConfigPostProcessor.ENTITY_NAME_PATTERN.pattern()
                    + " without %");
        }
        return ResourceDescriptorFactory.fromDecoded(ResourceTypes.PROJECT_KEY, bucket,
                BucketBuilder.SERVICE_ACCOUNT_BUCKET_PATTERN.formatted(bucket), path);
    }

    private Future<?> handleGet() {
        EtagHeader etag = ProxyUtil.etag(context.getRequest());
        taskExecutor.submit(() -> {
            ResourceDescriptor descriptor = describe();
            // a conditional header is validated by the read itself: a 304 is thrown before the body is parsed
            Pair<ResourceItemMetadata, String> stored = resourceService.getResourceWithMetadata(descriptor, etag);
            if (stored == null) {
                return null;
            }
            Key key = ConfigEntityCodec.treeToEntity(ConfigEntityCodec.readBlobBody(stored.getValue()), Key.class);
            // the secret and the id are write-only: they are not part of a read
            ObjectNode item = ProxyUtil.MAPPER.valueToTree(key);
            item.put("name", path);
            return Pair.of(stored.getKey().getEtag(), item);
        }).onSuccess(result -> {
            if (result == null) {
                context.respond(HttpStatus.NOT_FOUND);
            } else {
                context.putHeader(HttpHeaders.ETAG, result.getKey()).respond(HttpStatus.OK, result.getValue());
            }
        }).onFailure(this::handleError);
        return Future.succeededFuture();
    }

    private Future<?> handlePut() {
        EtagHeader etag = ProxyUtil.etag(context.getRequest());
        String author = context.getUserDisplayName();
        context.getRequest().body().compose(body -> {
            ResourceDescriptor descriptor = describe();
            Key key = parse(body);
            String error = KeyValidator.validateBodyId(MergedConfigStore.canonicalId(descriptor), key);
            if (error != null) {
                throw new HttpException(HttpStatus.BAD_REQUEST, error);
            }
            return taskExecutor.submit(() -> {
                secretFieldProcessor.encryptFields(key, descriptor);
                return resourceService.putResource(descriptor, ConfigEntityCodec.serializeForBlob(key), etag, author);
            });
        }).onSuccess(meta -> context.putHeader(HttpHeaders.ETAG, meta.getEtag())
                .respond(HttpStatus.OK, ProxyUtil.MAPPER.createObjectNode().put("name", path)))
                .onFailure(this::handleError);
        return Future.succeededFuture();
    }

    private Future<?> handleDelete() {
        EtagHeader etag = ProxyUtil.etag(context.getRequest());
        taskExecutor.submit(() -> {
            if (!resourceService.deleteResource(describe(), etag)) {
                throw new HttpException(HttpStatus.NOT_FOUND, "Resource not found: " + path);
            }
            return true;
        }).onSuccess(deleted -> context.respond(HttpStatus.NO_CONTENT)).onFailure(this::handleError);
        return Future.succeededFuture();
    }

    private static Key parse(Buffer body) {
        String text = body == null ? "" : body.toString(StandardCharsets.UTF_8);
        if (text.isBlank()) {
            throw new HttpException(HttpStatus.BAD_REQUEST, "Request body must not be empty");
        }
        JsonNode node;
        try {
            node = ConfigEntityCodec.readBlobBody(text);
        } catch (JsonProcessingException e) {
            String location = e.getLocation() == null
                    ? "unknown location"
                    : "line " + e.getLocation().getLineNr() + ", column " + e.getLocation().getColumnNr();
            throw new HttpException(HttpStatus.BAD_REQUEST, "Invalid JSON at " + location);
        }
        if (!node.isObject()) {
            throw new HttpException(HttpStatus.BAD_REQUEST, "Request body must be a JSON object");
        }
        return ConfigEntityCodec.treeToEntity(node, Key.class);
    }

    private void handleError(Throwable error) {
        if (error instanceof HttpException exception) {
            context.respond(exception);
        } else if (error instanceof IllegalArgumentException exception) {
            context.respond(HttpStatus.BAD_REQUEST, exception.getMessage());
        } else {
            log.warn("Can't process service account key: {}/{}", bucket, path, error);
            context.respond(HttpStatus.INTERNAL_SERVER_ERROR, error.getMessage());
        }
    }
}
