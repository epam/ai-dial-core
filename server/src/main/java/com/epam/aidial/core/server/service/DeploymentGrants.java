package com.epam.aidial.core.server.service;

import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.AliasPresentation;
import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.config.ResourceDependency;
import com.epam.aidial.core.config.RoleBasedEntity;
import com.epam.aidial.core.config.Router;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.permission.PerRequestSharedData;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.util.UrlUtil;
import lombok.experimental.UtilityClass;

import java.util.List;
import javax.annotation.Nullable;

/**
 * The right to call a deployment, held as {@code READ} on its url in a per-request key's
 * {@code perRequestSharedResources}: the url of a resource deployment is its name, that of a config deployment the
 * platform-bucket url the config store keeps it under, {@code <type>/platform/<name>}.
 */
@UtilityClass
public final class DeploymentGrants {

    /**
     * The url a grant on the deployment {@code name} is held under: {@code <type>/platform/<name>} when the config has a
     * deployment of that name, and otherwise the resource url, encoded: a resource deployment is named by its encoded
     * url, and a request may name it by its decoded url (the deployments-POST path does), so both give the same url.
     * Null for a null name.
     */
    @Nullable
    public String urlOf(Config config, @Nullable String name) {
        if (name == null) {
            return null;
        }
        ResourceTypes type = configType(config, name);
        if (type == null) {
            return UrlUtil.encodePath(UrlUtil.decodePath(name, false));
        }
        return ResourceDescriptorFactory.fromDecoded(type, ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION, name).getUrl();
    }

    /**
     * Whether {@code key}'s {@code perRequestSharedResources} hold {@code READ} on exactly {@code url}: a folder entry
     * above it does not count, so that no grant opens every deployment of a type.
     */
    public boolean isGranted(ApiKeyData key, String url) {
        PerRequestSharedData data = key.getPerRequestSharedResources().get(url);
        return data != null && data.permissions().contains(ResourceAccessType.READ);
    }

    /**
     * The url of the deployment {@code name} when {@code links} hold a delegated link to it that passes the link rules
     * ({@link ResourceDependencyValidator#isValidLink}), for {@link ProxyContext#setLinkGrant}; null otherwise.
     */
    @Nullable
    public String linkGrant(Config config, @Nullable List<ResourceDependency> links, @Nullable String name) {
        if (links == null || links.isEmpty() || name == null) {
            return null;
        }
        String url;
        try {
            url = urlOf(config, name);
        } catch (Exception e) {
            // a name with a broken percent sequence names no deployment; its lookup answers as before
            return null;
        }
        String decoded = UrlUtil.tryDecodePath(url);
        for (ResourceDependency link : links) {
            // compared decoded: a link may encode a character Core leaves as it is, or in lowercase hex; only the
            // matching link is checked against the rules
            String target = link == null || link.getTarget() == null ? null : link.getTarget().getUrl();
            if (target != null && decoded.equals(UrlUtil.tryDecodePath(target)) && ResourceDependencyValidator.isValidLink(link)) {
                return url;
            }
        }
        return null;
    }

    /**
     * The links of the deployment {@code name} when it can hold them for its own requests: an application, or a router
     * in proxy mode, of the config. Null otherwise.
     */
    @Nullable
    public List<ResourceDependency> holderLinks(Config config, String name) {
        Application application = config.getApplications().get(name);
        if (application != null) {
            return application.getResourceDependencies();
        }
        Router router = config.getRouters().get(name);
        return router != null && router.getMode() != Router.Mode.DECISION ? router.getResourceDependencies() : null;
    }

    /** Whether a link grants this pass {@code deployment}; never an alias of type toolset, which may be retargeted. */
    public boolean isGrantedByLink(ProxyContext context, RoleBasedEntity deployment) {
        String granted = context.getLinkGrant();
        return granted != null && !(deployment instanceof Alias alias && alias.getEffectivePresentation() == AliasPresentation.TOOLSET)
                && granted.equals(urlOf(context.getConfig(), deployment.getName()));
    }

    @Nullable
    private ResourceTypes configType(Config config, String name) {
        if (config.getModels().containsKey(name)) {
            return ResourceTypes.MODEL;
        }
        if (config.getApplications().containsKey(name)) {
            return ResourceTypes.APPLICATION;
        }
        if (config.getToolsets().containsKey(name)) {
            return ResourceTypes.TOOL_SET;
        }
        if (config.getRouters().containsKey(name)) {
            return ResourceTypes.ROUTER;
        }
        if (config.getInterceptors().containsKey(name)) {
            return ResourceTypes.INTERCEPTOR;
        }
        if (config.getAliases().containsKey(name)) {
            return ResourceTypes.ALIAS;
        }
        return null;
    }
}
