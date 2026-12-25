package com.epam.aidial.core.server.util;

import com.epam.aidial.core.config.ServiceAccount;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.AuthBucket;
import com.epam.aidial.core.server.security.EncryptionService;
import lombok.experimental.UtilityClass;

import java.util.Objects;
import javax.annotation.Nullable;

@UtilityClass
public class BucketBuilder {

    public static final String APPDATA_PATTERN = "appdata/%s";
    public static final String USER_BUCKET_PATTERN = "Users/%s/";
    public static final String API_KEY_BUCKET_PATTERN = "Keys/%s/";
    public static final String SERVICE_ACCOUNT_BUCKET_PREFIX = "ServiceAccounts/";
    public static final String SERVICE_ACCOUNT_BUCKET_PATTERN = SERVICE_ACCOUNT_BUCKET_PREFIX + "%s/";

    /**
     * The physical bucket of a bucket segment of the config API: {@code platform/}, or {@code ServiceAccounts/<sa-id>/}
     * for the segment of a service account.
     */
    public static String configBucketLocation(String bucket) {
        return ServiceAccount.isId(bucket) ? SERVICE_ACCOUNT_BUCKET_PATTERN.formatted(bucket) : bucket + "/";
    }

    public String buildUserBucket(ProxyContext context) {
        if (context.getApiKeyData().getPerRequestKey() == null) {
            return buildInitiatorBucket(context);
        } else {
            return API_KEY_BUCKET_PATTERN.formatted(context.getSourceDeployment());
        }
    }

    @Nullable
    public String buildAppDataBucket(ProxyContext context) {
        if (context.getApiKeyData().getPerRequestKey() == null) {
            return null;
        } else {
            return buildInitiatorBucket(context);
        }
    }

    public static String buildInitiatorBucket(ProxyContext context) {
        String userId = context.getUserId();
        String apiKeyId = context.getProject();
        if (userId != null) {
            return USER_BUCKET_PATTERN.formatted(userId);
        }

        if (apiKeyId != null) {
            return API_KEY_BUCKET_PATTERN.formatted(apiKeyId);
        }

        throw new IllegalArgumentException("Can't find user bucket. Either user sub or api-key project must be provided");
    }

    public AuthBucket buildBucket(ProxyContext context) {
        EncryptionService encryption = context.getProxy().getEncryptionService();
        String perRequestKey = context.getApiKeyData().getPerRequestKey();

        String userBucketLocation = buildInitiatorBucket(context);
        String userBucket = encryption.encrypt(userBucketLocation);

        String appBucket = null;
        String appBucketLocation = null;

        if (perRequestKey != null) {
            Objects.requireNonNull(context.getSourceDeployment());
            appBucketLocation = API_KEY_BUCKET_PATTERN.formatted(context.getSourceDeployment());
            appBucket = encryption.encrypt(appBucketLocation);
        }

        AuthBucket bucket = new AuthBucket();
        bucket.setUserBucket(userBucket);
        bucket.setUserBucketLocation(userBucketLocation);
        bucket.setAppBucket(appBucket);
        bucket.setAppBucketLocation(appBucketLocation);
        return bucket;
    }
}
