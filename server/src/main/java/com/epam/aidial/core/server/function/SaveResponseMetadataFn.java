package com.epam.aidial.core.server.function;

import com.epam.aidial.core.config.Router;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.ResponseMetadata;
import com.epam.aidial.core.server.util.BucketBuilder;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.Future;

/** Stores the caller's metadata once, outside the interceptor chain. */
public class SaveResponseMetadataFn extends BaseResponseFunction {
    private final ResponseMetadata metadata;
    private boolean saved;

    public SaveResponseMetadataFn(Proxy proxy, ProxyContext context, String deploymentName, boolean store) {
        super(proxy, context);
        metadata = store && !context.getApiKeyData().isInterceptor()
                ? ResponseMetadata.builder()
                    .deploymentName(deploymentName)
                    .initiatorBucket(BucketBuilder.buildInitiatorBucket(context))
                    .router(context.getDecision() != null ? context.getDecision().getAnswerName()
                            : context.getDeployment() instanceof Router ? deploymentName : null)
                    .build()
                : null;
    }

    public Future<Void> save(String responseId) {
        if (metadata == null || saved || responseId == null) {
            return Future.succeededFuture();
        }
        saved = true;
        return proxy.getTaskExecutor().submit(() -> {
            proxy.getResponseMetadataService().saveMetadata(responseId, metadata);
            return null;
        }).mapEmpty();
    }

    public boolean isEnabled() {
        return metadata != null;
    }

    @Override
    public Future<JsonNode> apply(JsonNode tree) {
        if (context.getProxyResponse() != null && context.getProxyResponse().statusCode() != 200) {
            return Future.succeededFuture(tree);
        }
        return save(tree.path("response").path("id").asText(null)).map(tree);
    }
}
