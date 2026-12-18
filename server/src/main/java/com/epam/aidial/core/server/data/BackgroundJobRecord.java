package com.epam.aidial.core.server.data;

import com.epam.aidial.core.config.Upstream;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.limiter.budget.CostObject;
import com.epam.aidial.core.server.log.AnalyticsLogContext;
import com.epam.aidial.core.server.tracing.GenAiTraceAttributes;
import com.epam.aidial.core.server.upstream.UpstreamRoute;
import com.epam.aidial.core.server.util.BucketBuilder;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.Builder;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Builder
@JsonIgnoreProperties(ignoreUnknown = true)
public record BackgroundJobRecord(
        String encryptedPollingKey,
        String encryptedPerRequestKey,
        String initiatorBucket,
        Boolean isRootSpan,
        String traceId,
        String spanId,
        String parentSpanId,
        String project,
        // absent from a record an older Core wrote
        String costObject,
        CostObject.Source costObjectSource,
        // the id of the API key that started the chain; absent from a record an older Core wrote
        String keyId,
        // the uid of that key, see Key.uid; absent from a record an older Core wrote
        String keyUid,
        String userHash,
        String conversationId,
        String sessionId,
        String jobTitle,
        boolean securedApiKey,
        String userId,
        List<String> userRoles,
        String userDisplayName,
        ObjectNode userClaims,
        Map<String, List<String>> requestHeaders,
        String deploymentName,
        String parentDeployment,
        List<String> executionPath,
        // the router's verdict and the router row's place when a router in decision mode chose the deployment
        RouterDecision.AnalyticsDecision decision,
        RouterDecision.Hop routerHop,
        // the router pick of the deployment, also behind its own interceptors; absent from a record an older Core wrote
        RouterDecision.Selection selection,
        String requestProtocol,
        String requestMethod,
        String requestUri,
        long requestTimestamp,
        String requestBody,
        String upstreamEndpoint,
        // absent from a record an older Core wrote
        String upstreamId,
        // absent from a record an older Core wrote
        String rootDeployment,
        // absent from a record an older Core wrote: an email rule of analytics.securedSubject then matches nobody
        String userEmail,
        // the pass was secured at submit (ProxyContext.isAnalyticsSecured); absent from a record an older Core wrote
        boolean analyticsSecured) {

    public static BackgroundJobRecord from(ProxyContext context, String encryptedPollingKey, String encryptedPerRequestKey) {
        return BackgroundJobRecord.builder()
                .encryptedPollingKey(encryptedPollingKey)
                .encryptedPerRequestKey(encryptedPerRequestKey)
                .initiatorBucket(BucketBuilder.buildInitiatorBucket(context))
                .isRootSpan(context.isOriginalRequest())
                .traceId(context.getTraceId())
                .spanId(context.getSpanId())
                .parentSpanId(context.getParentSpanId())
                .project(context.getProject())
                .costObject(context.getCostObject())
                .costObjectSource(context.getCostObjectSource())
                .keyId(context.getKeyId())
                .keyUid(context.getKeyUid())
                .userHash(context.getUserHash())
                .conversationId(context.getRequestHeader(Proxy.HEADER_CONVERSATION_ID))
                .sessionId(GenAiTraceAttributes.resolveConversationId(context))
                .jobTitle(context.getRequestHeader(Proxy.HEADER_JOB_TITLE))
                .securedApiKey(context.isSecuredApiKey())
                .analyticsSecured(context.isAnalyticsSecured())
                .userId(context.getUserId())
                .userRoles(context.getUserRoles())
                .userEmail(context.getUserEmail())
                .userDisplayName(context.getUserDisplayName())
                .userClaims(context.getUserClaims())
                .requestHeaders(AnalyticsLogContext.toHeadersMap(context.getRequest().headers()))
                .deploymentName(context.getDeployment() != null ? context.getDeployment().getName() : null)
                .parentDeployment(context.getDecision() != null
                        ? context.getDecision().getRouterName()
                        : AnalyticsLogContext.getParentDeployment(
                                context.getSourceDeployment(), context.getInterceptors(), context.getExecutionPath()))
                .executionPath(context.getExecutionPath())
                .decision(context.getDecision() == null ? null : context.getDecision().toAnalyticsDecision())
                .routerHop(context.getDecision() == null ? null : context.getDecision().getHop())
                .selection(ApiKeyData.resolveSelection(context))
                .requestProtocol(context.getRequest().version().alpnName().toUpperCase())
                .requestMethod(context.getRequest().method().name())
                .requestUri(context.getRequest().uri())
                .requestTimestamp(context.getRequestTimestamp())
                .requestBody(context.getRequestBody().toString(StandardCharsets.UTF_8))
                .upstreamEndpoint(Optional.ofNullable(context.getUpstreamRoute())
                        .map(UpstreamRoute::get)
                        .map(Upstream::getEndpoint)
                        .orElse(null))
                .upstreamId(AnalyticsLogContext.resolveUpstreamId(context))
                .rootDeployment(ApiKeyData.resolveRootDeployment(context))
                .build();
    }
}
