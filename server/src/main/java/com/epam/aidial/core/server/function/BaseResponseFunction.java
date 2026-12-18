package com.epam.aidial.core.server.function;

import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.Future;

import java.util.Collections;
import java.util.List;

public abstract class BaseResponseFunction extends BaseFunction<JsonNode, Future<JsonNode>> {
    public BaseResponseFunction(Proxy proxy, ProxyContext context) {
        super(proxy, context);
    }

    /**
     * Returns the streamed events to send in place of {@code result}, which {@link #apply} returned for the event it
     * handled last: by default that event alone. A function that holds an event back returns none, and one that adds
     * events returns them in the order to send; the functions after this one get each of them.
     */
    public List<JsonNode> expand(JsonNode result) {
        return Collections.singletonList(result);
    }
}
