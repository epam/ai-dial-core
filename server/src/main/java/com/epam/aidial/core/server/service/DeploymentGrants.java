package com.epam.aidial.core.server.service;

import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.util.UrlUtil;
import lombok.experimental.UtilityClass;

import javax.annotation.Nullable;

/**
 * The right to call a deployment, which Core grants in a per-request key: the deployment's url in the key's
 * {@code grantedDeployment}, next to {@code READ} on that url in {@code perRequestSharedResources}. The url of a
 * resource deployment is its name, that of a config deployment the platform-bucket url the config store keeps it
 * under, {@code <type>/platform/<name>}.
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
            // lenient, as a decoded name may hold a '%' that starts no escape
            return UrlUtil.encodePath(UrlUtil.tryDecodePath(name));
        }
        return ResourceDescriptorFactory.fromDecoded(type, ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION, name).getUrl();
    }

    /**
     * Whether Core granted the holder of {@code key} the right to call the deployment {@code name}: a per-request key
     * whose {@code grantedDeployment} is that deployment's url. {@code READ} on the url alone, as a share or a resource
     * dependency writes it, is not that right.
     */
    public boolean isGranted(Config config, ApiKeyData key, @Nullable String name) {
        String granted = key.getGrantedDeployment();
        return key.getPerRequestKey() != null && granted != null && granted.equals(urlOf(config, name));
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
