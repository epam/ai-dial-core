package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.log.ResourceDependencyAuditLog;
import com.epam.aidial.core.server.security.AccessService;
import com.epam.aidial.core.server.service.ResourceConsentRequiredException;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import io.vertx.core.Future;
import lombok.AllArgsConstructor;

import java.util.List;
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

        Set<ResourceAccessType> needed = Set.of(isWriteAccess ? ResourceAccessType.WRITE : ResourceAccessType.READ);
        return proxy.getTaskExecutor()
                .submit(() -> {
                    AccessService service = proxy.getAccessService();
                    Set<ResourceAccessType> permissions = service.lookupPermissions(resource, context, needed);
                    return new Lookup(permissions, !permissions.containsAll(needed) && service.isConsentAskable(resource, needed, context));
                })
                .compose(lookup -> {
                    if (lookup.permissions().containsAll(needed)) {
                        return handle(resource, lookup.permissions().contains(ResourceAccessType.WRITE));
                    } else {
                        respondForbidden(resourceUrl, lookup.consentAskable());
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

    /** What the access check found, and whether a refusal would be fixed by the user's consent: both read off the event loop. */
    record Lookup(Set<ResourceAccessType> permissions, boolean consentAskable) {
    }

    /** The refusal: the coded one that asks the user's consent to the key's application, or the plain {@code 403}. */
    void respondForbidden(String resourceUrl, boolean consentAskable) {
        if (!consentAskable) {
            context.respond(HttpStatus.FORBIDDEN, "You don't have an access to: " + resourceUrl);
            return;
        }
        ApiKeyData key = context.getApiKeyData();
        ResourceConsentRequiredException refusal = new ResourceConsentRequiredException(List.of(key.resolveConsentApplicationId()));
        context.respond(refusal);
        ResourceDependencyAuditLog.consentRequiredDuringCall(context, key.getSourceDeployment(), refusal.getApplications(), resourceUrl);
        refusal.logRefusal(key.getSourceDeployment());
    }
}
