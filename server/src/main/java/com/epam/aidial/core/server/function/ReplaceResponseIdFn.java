package com.epam.aidial.core.server.function;

import com.epam.aidial.core.config.Upstream;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.ResponseMetadata;
import com.epam.aidial.core.server.util.BucketBuilder;
import com.epam.aidial.core.server.util.ResponseIdUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.Future;
import lombok.Getter;

public class ReplaceResponseIdFn extends BaseResponseFunction {

    private String upstreamId;
    @Getter
    private String dialId;

    public ReplaceResponseIdFn(Proxy proxy, ProxyContext context, String dialId, String upstreamId) {
        super(proxy, context);
        this.dialId = dialId;
        this.upstreamId = upstreamId;
    }

    public ReplaceResponseIdFn(Proxy proxy, ProxyContext context) {
        super(proxy, context);
    }

    @Override
    public Future<JsonNode> apply(JsonNode tree) {
        if (!(tree instanceof ObjectNode object)
                || !(object.get("response") instanceof ObjectNode response)) {
            return Future.succeededFuture(tree);
        }

        JsonNode idNode = response.path("id");
        if (!idNode.isTextual()) {
            return Future.succeededFuture(tree);
        }

        String currentId = idNode.asText();

        if (upstreamId == null) {
            upstreamId = currentId;
            return saveIdMetadata(response, tree);
        }

        if (upstreamId.equals(currentId)) {
            response.put("id", dialId);
        }

        return Future.succeededFuture(tree);
    }

    private Future<JsonNode> saveIdMetadata(ObjectNode response, JsonNode tree) {
        if (!context.isStoreResponse()) {
            dialId = ResponseIdUtil.createResponseId(context.getDeployment().getName(), proxy.getGenerator().get());
            response.put("id", dialId);
            return Future.succeededFuture(tree);
        }
        Upstream upstream = context.getUpstreamRoute().get();
        ResponseMetadata metadata = ResponseMetadata.builder()
                .upstreamResponseId(upstreamId)
                .upstreamKey(upstream.getId())
                .deploymentName(context.getDeployment().getName())
                .initiatorBucket(BucketBuilder.buildInitiatorBucket(context))
                .router(context.getDecision() == null ? null : context.getDecision().getAnswerName())
                .build();
        // set before the saves, so that a stream that breaks while they run writes no row next to the job's terminal row
        context.setBackgroundJobRecorded(context.isBackgroundJob());
        return proxy.getTaskExecutor()
                .submit(() -> proxy.getResponseMetadataService().saveMetadata(context, metadata))
                .compose(id -> {
                    dialId = id;
                    response.put("id", dialId);

                    if (!context.isBackgroundJob()) {
                        return Future.succeededFuture();
                    }
                    return proxy.getBackgroundJobService().saveJob(dialId, context);
                })
                // no job and no poller: a stream that breaks after this writes its own row
                .onFailure(ignore -> context.setBackgroundJobRecorded(false))
                .map(tree);
    }
}
