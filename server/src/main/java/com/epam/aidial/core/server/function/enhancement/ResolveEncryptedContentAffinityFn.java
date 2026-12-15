package com.epam.aidial.core.server.function.enhancement;

import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.function.BaseRequestFunction;
import com.epam.aidial.core.server.function.request.RequestObject;
import com.epam.aidial.core.server.function.request.ResponsesApiRequest;
import com.epam.aidial.core.server.upstream.UpstreamRouteProvider;
import com.epam.aidial.core.server.util.EncryptedContentAffinityUtil;
import com.epam.aidial.core.server.util.EncryptedContentAffinityUtil.WebSearchResolution;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;

import java.util.List;

/**
 * Resolves the upstream config id encoded into an incoming Responses API request's echoed encrypted content
 * items, or into the web search blocks of a Messages or chat completions request (see
 * {@link EncryptedContentAffinityUtil}), unwraps those items back to their provider-native shape, removes what the
 * resolved upstream cannot read, and stores the resolved id via {@link RequestObject#setEncryptedUpstreamId(String)}
 * so the controller can force routing back to the originating upstream. Returns {@code true} when a web search block
 * was restored or removed.
 */
@Slf4j
public class ResolveEncryptedContentAffinityFn extends BaseRequestFunction<RequestObject> {

    public ResolveEncryptedContentAffinityFn(Proxy proxy, ProxyContext context) {
        super(proxy, context);
    }

    @Override
    public Boolean apply(RequestObject request) {
        if (!(context.getDeployment() instanceof Model model)) {
            return false;
        }
        if (request instanceof ResponsesApiRequest responsesRequest) {
            String upstreamId = responsesRequest.resolveAndUnwrapEncryptedContentAffinity(model);
            if (upstreamId != null) {
                request.setEncryptedUpstreamId(upstreamId);
            }
            return false;
        }
        List<JsonNode> roots = request.webSearchRoots();
        if (roots.isEmpty()) {
            return false;
        }
        String header = context.getRequest().headers().get(Proxy.HEADER_UPSTREAM_ID);
        UpstreamRouteProvider routeProvider = proxy.getUpstreamRouteProvider();
        WebSearchResolution resolution = EncryptedContentAffinityUtil.resolveWebSearch(roots, model,
                header == null || header.isBlank() ? null : header,
                upstreamId -> routeProvider.isUpstreamAvailable(model, upstreamId),
                EncryptedContentAffinityUtil.upstreamHasher(proxy.getEncryptionService()));
        if (resolution.upstreamId() != null) {
            request.setEncryptedUpstreamId(resolution.upstreamId());
        }
        return resolution.changed();
    }
}
