package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.security.AccessService;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import io.vertx.core.Future;
import lombok.AllArgsConstructor;

import java.util.Set;

@AllArgsConstructor
public abstract class AccessControlBaseController {

    final Proxy proxy;
    final ProxyContext context;
    final boolean isWriteAccess;

    public Future<?> handle(String resourceUrl) {
        ResourceDescriptor resource;

        try {
            resource = ResourceDescriptorFactory.fromAnyUrl(resourceUrl, proxy.getEncryptionService());
        } catch (Exception e) {
            String errorMessage = e.getMessage() != null ? e.getMessage() : ("Invalid resource url provided: " + resourceUrl);
            return context.respond(HttpStatus.BAD_REQUEST, errorMessage);
        }

        return proxy.getTaskExecutor()
                .submit(() -> {
                    AccessService service = proxy.getAccessService();
                    return service.lookupPermissions(resource, context, Set.of(isWriteAccess ? ResourceAccessType.WRITE : ResourceAccessType.READ));
                })
                .compose(permissions -> {
                    boolean hasAccess = permissions.contains(isWriteAccess
                            ? ResourceAccessType.WRITE : ResourceAccessType.READ);
                    if (hasAccess) {
                        return handle(resource, permissions.contains(ResourceAccessType.WRITE));
                    } else {
                        context.respond(HttpStatus.FORBIDDEN, "You don't have an access to: " + resourceUrl);
                        return Future.succeededFuture();
                    }
                });
    }

    /**
     * @param hasWriteAccess the access check asks for the access it needs, and a key's star is not asked once that is
     *                       held, so the flag may miss the star's {@code WRITE}: fine, the star gives at most {@code READ}
     *                       on applications and toolsets, and file handlers do not use the flag
     * @return a successful future to read the request body after its completion.
     */
    protected abstract Future<?> handle(ResourceDescriptor resource, boolean hasWriteAccess);

}
