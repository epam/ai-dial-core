package com.epam.aidial.core.server.service;

import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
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
     * The url a grant on the config deployment {@code name} is held under, {@code <type>/platform/<name>}; null when
     * the config has no deployment of that name.
     */
    @Nullable
    public String urlOf(Config config, @Nullable String name) {
        ResourceTypes type = name == null ? null : configType(config, name);
        return type == null ? null
                : ResourceDescriptorFactory.fromDecoded(type, ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION, name).getUrl();
    }

    /**
     * Whether Core granted the holder of {@code key} the right to call the deployment named {@code name}: a per-request
     * key whose {@code grantedDeployment} is its url. {@code READ} on the url alone, from a share, is not that right.
     */
    public boolean isGranted(Config config, ApiKeyData key, @Nullable String name) {
        String granted = key.getGrantedDeployment();
        if (key.getPerRequestKey() == null || granted == null || name == null) {
            return false;
        }
        String platformUrl = urlOf(config, name);
        return granted.equals(platformUrl == null ? name : platformUrl);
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
