package com.epam.aidial.core.server.function;

import com.epam.aidial.core.config.Features;
import com.epam.aidial.core.config.KnownInterface;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.cache.CacheBreakpointContext;
import com.epam.aidial.core.server.data.cache.CachePolicy;
import com.epam.aidial.core.server.function.request.RequestObject;
import com.epam.aidial.core.server.service.UpstreamCacheService;

public class BuildUpstreamCacheFn extends BaseRequestFunction<RequestObject> {

    private final UpstreamCacheService upstreamCacheService;
    private final KnownInterface interfaceType;

    public BuildUpstreamCacheFn(Proxy proxy, ProxyContext context, KnownInterface interfaceType) {
        super(proxy, context);
        this.upstreamCacheService = proxy.getUpstreamCacheService();
        this.interfaceType = interfaceType;
    }

    @Override
    public Boolean apply(RequestObject request) {
        if (context.getDeployment() instanceof Model model && isCacheSupported(model)) {
            CachePolicy policy = CachePolicy.fromString(context.getRequestHeader(Proxy.HEADER_CACHE_POLICY));
            CacheBreakpointContext cacheBreakpointContext =
                    upstreamCacheService.buildCacheBreakpointContext(request, policy, model, interfaceType, context.getInitiatorId());
            context.setCacheBreakpointContext(cacheBreakpointContext);
        }
        return false;
    }

    private boolean isCacheSupported(Model model) {
        Features features = model.resolveFeatures(interfaceType);
        if (features == null) {
            return false;
        }
        return Boolean.TRUE.equals(features.getCacheSupported()) || Boolean.TRUE.equals(features.getAutoCachingSupported());
    }
}
