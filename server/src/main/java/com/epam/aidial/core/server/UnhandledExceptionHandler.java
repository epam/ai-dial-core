package com.epam.aidial.core.server;

import io.vertx.core.Handler;
import io.vertx.core.http.HttpClosedException;
import io.vertx.core.http.HttpServerRequest;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;

/**
 * Receives what Vert.x would log as "Unhandled exception": a failure of a connection that no request or response
 * handler took, in practice a peer that closed or reset the connection. That is the peer's doing and not an error of
 * Core, so it is logged at INFO with the request it belongs to; anything else keeps the ERROR it had.
 */
@Slf4j
public class UnhandledExceptionHandler implements Handler<Throwable> {

    @Override
    public void handle(Throwable error) {
        if (!isConnectionClosed(error)) {
            log.error("Unhandled exception", error);
            return;
        }
        ProxyContext context = ContextManager.getProxyContext();
        HttpServerRequest request = context == null ? null : context.getRequest();
        log.info("Connection closed: {}. Request: {} {}. Deployment: {}",
                error,
                request == null ? "N/A" : request.method(),
                request == null ? "N/A" : request.path(),
                context == null || context.getDeployment() == null ? "N/A" : context.getDeployment().getName());
    }

    private static boolean isConnectionClosed(Throwable error) {
        for (Throwable e = error; e != null; e = e.getCause() == e ? null : e.getCause()) {
            String message = e.getMessage();
            if (e instanceof HttpClosedException
                    || message != null && message.startsWith("Connection was closed")
                    || e instanceof IOException && message != null && message.contains("Connection reset")) {
                return true;
            }
        }
        return false;
    }
}
