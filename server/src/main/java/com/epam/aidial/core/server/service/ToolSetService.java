package com.epam.aidial.core.server.service;

import com.epam.aidial.core.config.CredentialsLevel;
import com.epam.aidial.core.config.ResourceAuthSettings;
import com.epam.aidial.core.config.ToolSet;
import com.epam.aidial.core.credentials.data.credentials.BucketInfo;
import com.epam.aidial.core.credentials.data.credentials.CredentialsDescriptor;
import com.epam.aidial.core.credentials.data.credentials.CredentialsLocator;
import com.epam.aidial.core.credentials.data.credentials.ResourceCredentials;
import com.epam.aidial.core.credentials.service.ResourceAuthSettingsEncryptionService;
import com.epam.aidial.core.credentials.service.ResourceAuthSettingsService;
import com.epam.aidial.core.credentials.service.ResourceCredentialsService;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.util.CatalogPropertiesLinkRewriter;
import com.epam.aidial.core.server.util.CredentialsDescriptorFactory;
import com.epam.aidial.core.server.util.CredentialsLocatorFactory;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.server.validation.CatalogSchemaValidationException;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.exception.ResourceNotFoundException;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import com.epam.aidial.core.storage.util.EtagHeader;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.tuple.Pair;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import javax.annotation.Nullable;

@Slf4j
@AllArgsConstructor
public class ToolSetService {

    private final ResourceService resourceService;
    private final ResourceAuthSettingsService resourceAuthSettingsService;
    private final ResourceAuthSettingsEncryptionService resourceAuthSettingsEncryptionService;
    private final ResourceCredentialsService resourceCredentialsService;
    private final CatalogSchemaService catalogSchemaService;

    public Pair<ResourceItemMetadata, ToolSet> getToolSet(ResourceDescriptor resource) {
        return getToolSet(resource, EtagHeader.ANY);
    }

    public Pair<ResourceItemMetadata, ToolSet> getToolSet(ResourceDescriptor resource, EtagHeader etagHeader) {
        Pair<ResourceItemMetadata, ToolSet> result = getToolSet(resource, false, etagHeader);
        ToolSet toolSet = result.getValue();
        ResourceItemMetadata meta = result.getKey();

        if (toolSet.getAuthor() == null) {
            toolSet.setAuthor(meta.getAuthor());
        }
        toolSet.setCreatedAt(meta.getCreatedAt());
        toolSet.setUpdatedAt(meta.getUpdatedAt());

        return Pair.of(meta, toolSet);
    }

    private Pair<ResourceItemMetadata, ToolSet> getToolSet(ResourceDescriptor resource, boolean decryptAuthSettings, EtagHeader etagHeader) {
        verifyToolSet(resource);
        Pair<ResourceItemMetadata, String> result = resourceService.getResourceWithMetadata(resource, etagHeader);

        if (result == null) {
            throw new ResourceNotFoundException("ToolSet is not found: " + resource.getUrl());
        }

        ResourceItemMetadata meta = result.getKey();
        ToolSet toolSet = ProxyUtil.convertToObject(result.getValue(), ToolSet.class);

        if (toolSet == null) {
            throw new ResourceNotFoundException("ToolSet is not found: " + resource.getUrl());
        }

        if (decryptAuthSettings) {
            resourceAuthSettingsEncryptionService.decrypt(resource.getUrl(),
                    new BucketInfo(resource.getBucketName(), resource.getBucketLocation()),
                    toolSet.getAuthSettings());
        }

        return Pair.of(meta, toolSet);
    }

    /**
     * Like {@link #getToolSet(ResourceDescriptor, EtagHeader)} but with {@code authSettings}
     * decrypted — the read-after-write counterpart to {@link ApplicationService
     * .getApplicationWithDecryptedSecrets}, used after a PUT so the value applied into the merged
     * {@link com.epam.aidial.core.config.Config} carries plaintext secrets.
     */
    public Pair<ResourceItemMetadata, ToolSet> getToolSetWithDecryptedAuthSettings(ResourceDescriptor resource) {
        Pair<ResourceItemMetadata, ToolSet> result = getToolSet(resource, true, EtagHeader.ANY);
        ToolSet toolSet = result.getValue();
        ResourceItemMetadata meta = result.getKey();

        if (toolSet.getAuthor() == null) {
            toolSet.setAuthor(meta.getAuthor());
        }
        toolSet.setCreatedAt(meta.getCreatedAt());
        toolSet.setUpdatedAt(meta.getUpdatedAt());

        return Pair.of(meta, toolSet);
    }

    /**
     * Strips secret material for a response, exposing {@code clientSecretHint} when {@code canManage}. Stored
     * secrets are ciphertext, so the hint costs a decrypt; a value that fails to decrypt (legacy plaintext,
     * rotated key) yields no hint instead of failing the read or hinting at ciphertext.
     */
    public void redactAuthSettings(ResourceDescriptor resource, ToolSet toolSet, boolean canManage) {
        ResourceAuthSettings authSettings = toolSet.getAuthSettings();
        if (authSettings == null) {
            return;
        }
        // Deliberately not limited to OAUTH: a blob of any type may carry a hand-seeded clientSecret.
        if (canManage && authSettings.getClientSecret() != null && decryptForHint(resource, authSettings)) {
            authSettings.redactSecretsKeepingHint();
        } else {
            authSettings.redactSecrets();
        }
    }

    /**
     * Decrypts in place for a caller that redacts the settings itself afterwards — the config API, which strips
     * secrets from a JSON projection rather than from this object. A value that fails to decrypt is dropped, so
     * it yields no hint rather than one describing ciphertext.
     */
    public void decryptAuthSettingsForResponse(ResourceDescriptor resource, ToolSet toolSet) {
        ResourceAuthSettings authSettings = toolSet == null ? null : toolSet.getAuthSettings();
        if (authSettings == null || authSettings.getClientSecret() == null) {
            return;
        }
        if (!decryptForHint(resource, authSettings)) {
            authSettings.setClientSecret(null);
        }
    }

    private boolean decryptForHint(ResourceDescriptor resource, ResourceAuthSettings authSettings) {
        try {
            resourceAuthSettingsEncryptionService.decrypt(resource.getUrl(),
                    new BucketInfo(resource.getBucketName(), resource.getBucketLocation()), authSettings);
            return true;
        } catch (RuntimeException e) {
            log.warn("Can't decrypt auth settings of toolset {}, omitting client secret hint: {}",
                    resource.getUrl(), e.getMessage());
            return false;
        }
    }

    public ToolSet extractFrom(String content, ResourceItemMetadata meta) {
        ToolSet toolSet = ProxyUtil.convertToObject(content, ToolSet.class);

        if (toolSet == null) {
            throw new IllegalArgumentException("ToolSet content is missed");
        }
        if (toolSet.getAuthor() == null) {
            toolSet.setAuthor(meta.getAuthor());
        }
        toolSet.setCreatedAt(meta.getCreatedAt());
        toolSet.setUpdatedAt(meta.getUpdatedAt());
        return toolSet;
    }

    public Pair<ResourceItemMetadata, ToolSet> putToolSet(ResourceDescriptor resource, EtagHeader etag, String author, ToolSet toolSet,
                                                          boolean preserveForwardAuthToken, AdminManagedFieldsWriteMode adminManagedFieldsWriteMode) {
        return writeToolSet(resource, etag, author, toolSet, preserveForwardAuthToken, false, adminManagedFieldsWriteMode);
    }

    /**
     * A write allowed by roles in an org unit: {@code forward_auth_token} keeps its stored value rather than being cleared.
     */
    public Pair<ResourceItemMetadata, ToolSet> putToolSetByUnitRole(ResourceDescriptor resource, EtagHeader etag, String author,
                                                                    ToolSet toolSet) {
        return writeToolSet(resource, etag, author, toolSet, true, true, AdminManagedFieldsWriteMode.INHERIT_ONLY);
    }

    private Pair<ResourceItemMetadata, ToolSet> writeToolSet(ResourceDescriptor resource, EtagHeader etag, String author, ToolSet toolSet,
                                                             boolean preserveForwardAuthToken, boolean inheritForwardAuthToken,
                                                             AdminManagedFieldsWriteMode adminManagedFieldsWriteMode) {
        validateCatalogProperties(toolSet);
        if (!preserveForwardAuthToken) {
            toolSet.setForwardAuthToken(false);
        }
        toolSet.setName(resource.getUrl());
        if (toolSet.getReference() == null) {
            toolSet.setReference(ProxyUtil.generateReference());
        }
        BucketInfo bucketInfo = new BucketInfo(resource.getBucketName(), resource.getBucketLocation());
        ResourceItemMetadata meta = resourceService.computeResource(resource, etag, author, json -> {
            ToolSet existing = ProxyUtil.convertToObject(json, ToolSet.class);
            if (toolSet.getAuthor() == null) {
                toolSet.setAuthor(existing == null ? author : existing.getAuthor());
            }
            if (inheritForwardAuthToken) {
                toolSet.setForwardAuthToken(existing != null && existing.isForwardAuthToken());
            }
            if (!adminManagedFieldsWriteMode.honorAnalyticsSecured()) {
                inheritAnalyticsSecured(toolSet, existing);
            }
            boolean existingSecretUnreadable = existing != null
                    && !resourceAuthSettingsEncryptionService.tryDecryptOrDropSecrets(resource.getUrl(), bucketInfo,
                            existing.getAuthSettings());
            resourceAuthSettingsService.processResourceAuthSettings(toolSet, existing, existingSecretUnreadable);
            resourceAuthSettingsEncryptionService.encrypt(resource.getUrl(), bucketInfo, toolSet.getAuthSettings());
            return ProxyUtil.convertToString(toolSet);
        });

        return Pair.of(meta, toolSet);
    }

    public void copyToolSet(ProxyContext context,
                            ResourceDescriptor source,
                            ResourceDescriptor destination,
                            @Nullable String author,
                            boolean overwrite,
                            Map<CredentialsLevel, Boolean> credentialsToCopy) {
        copyToolSet(context, source, destination, author, overwrite, credentialsToCopy, toolSet -> {});
    }

    /**
     * @param credentialsToCopy a map defining which credential levels should be copied
     *                          and whether they are required:
     *                          <ul>
     *                            <li>{@code true} — credentials at this level are required; if not found, an error is thrown.</li>
     *                            <li>{@code false} — credentials at this level are optional; they are copied only if present.</li>
     *                          </ul>
     */
    public void copyToolSet(ProxyContext context,
                            ResourceDescriptor source,
                            ResourceDescriptor destination,
                            @Nullable String author,
                            boolean overwrite,
                            Map<CredentialsLevel, Boolean> credentialsToCopy,
                            Consumer<ToolSet> consumer) {
        copyToolSet(context, source, destination, author, overwrite, credentialsToCopy, AdminManagedFieldsWriteMode.INHERIT_ONLY, consumer);
    }

    /**
     * @param adminManagedFieldsWriteMode whether the copy keeps the source's {@code analyticsSecured}: only on a move by a
     *                                    DIAL admin ({@link AdminManagedFieldsWriteMode#ADMIN_MOVE})
     */
    public void copyToolSet(ProxyContext context,
                            ResourceDescriptor source,
                            ResourceDescriptor destination,
                            @Nullable String author,
                            boolean overwrite,
                            Map<CredentialsLevel, Boolean> credentialsToCopy,
                            AdminManagedFieldsWriteMode adminManagedFieldsWriteMode,
                            Consumer<ToolSet> consumer) {

        verifyToolSet(source);
        verifyToolSet(destination);
        verifyCredentials(context, source, credentialsToCopy);

        Pair<ResourceItemMetadata, ToolSet> result = getToolSet(source, true, EtagHeader.ANY);
        ToolSet toolSet = result.getValue();
        if (author == null) {
            author = result.getKey().getAuthor();
        } else {
            toolSet.setAuthor(author);
        }

        EtagHeader etag = overwrite ? EtagHeader.ANY : EtagHeader.NEW_ONLY;
        toolSet.setName(destination.getUrl());
        toolSet.setReference(ProxyUtil.generateReference());

        resourceAuthSettingsEncryptionService.encrypt(destination.getUrl(),
                new BucketInfo(destination.getBucketName(), destination.getBucketLocation()),
                toolSet.getAuthSettings());

        consumer.accept(toolSet);
        validateCatalogProperties(toolSet);

        boolean isPublicOrReview = destination.isPublic() || PublicationService.isReviewBucket(destination);
        List<ResourceDescriptor> sourceCatalogFiles = List.of();
        List<ResourceDescriptor> destCatalogFiles = List.of();
        if (isPublicOrReview) {
            sourceCatalogFiles = catalogSchemaService.getFiles(toolSet);
            destCatalogFiles = toDestCatalogFiles(destination, sourceCatalogFiles);
            Map<String, String> fileReplacementLinks = new HashMap<>();
            for (int i = 0; i < sourceCatalogFiles.size(); i++) {
                fileReplacementLinks.put(sourceCatalogFiles.get(i).getDecodedUrl(), destCatalogFiles.get(i).getUrl());
            }
            toolSet.setCatalogProperties(CatalogPropertiesLinkRewriter.rewrite(toolSet.getCatalogProperties(), fileReplacementLinks));
        }

        // the source's analyticsSecured travels only with a DIAL admin's move, as on any write but an admin's
        resourceService.computeResource(destination, etag, author, json -> {
            if (!adminManagedFieldsWriteMode.honorAnalyticsSecured()) {
                inheritAnalyticsSecured(toolSet, parseExistingForCopy(destination, json));
            }
            return ProxyUtil.convertToString(toolSet);
        });

        for (int i = 0; i < sourceCatalogFiles.size(); i++) {
            ResourceDescriptor sourceFile = sourceCatalogFiles.get(i);
            ResourceDescriptor destFile = destCatalogFiles.get(i);
            if (sourceFile.isFolder()) {
                resourceService.copyFolder(sourceFile, destFile, false);
            } else if (!resourceService.copyResource(sourceFile, destFile, null, false)) {
                throw new IllegalArgumentException("Can't copy source file: " + sourceFile.getUrl()
                        + " to destination file: " + destFile.getUrl());
            }
        }

        for (Map.Entry<CredentialsLevel, Boolean> entry : credentialsToCopy.entrySet()) {
            // Copy the toolset first. If toolset copying fails, credentials won't be copied.
            // If the dataset is copied but credentials are not, it's not a critical issue.
            CredentialsLevel credentialsLevel = entry.getKey();
            boolean isRequired = entry.getValue();
            boolean copied = copyCredentials(context, source, destination, credentialsLevel, overwrite);
            if (!copied && isRequired) {
                throw new ResourceNotFoundException("Toolset was copied, but credentials are not. ResourceId: %s"
                        .formatted(source.getUrl()));
            }
        }
    }

    /**
     * {@code analyticsSecured} is admin-managed: a write that does not set it keeps the stored value, and a new toolset has none.
     */
    private static void inheritAnalyticsSecured(ToolSet toolSet, @Nullable ToolSet existing) {
        toolSet.setAnalyticsSecured(existing != null && existing.isAnalyticsSecured());
    }

    /**
     * The destination a copy overwrites, read only for its {@code analyticsSecured}: a stored body that no longer parses
     * as a toolset counts as none, so the copy overwrites it as it did before the flag was inherited.
     */
    @Nullable
    private static ToolSet parseExistingForCopy(ResourceDescriptor destination, @Nullable String json) {
        try {
            return ProxyUtil.convertToObject(json, ToolSet.class);
        } catch (IllegalArgumentException e) {
            log.warn("Overwriting toolset {} whose stored body does not parse: {}", destination.getUrl(), e.getMessage());
            return null;
        }
    }

    private boolean copyCredentials(ProxyContext context, ResourceDescriptor source, ResourceDescriptor destination,
                                    CredentialsLevel credentialsLevel, boolean overwrite) {
        CredentialsDescriptor sourceCredentialDescriptor =
                CredentialsDescriptorFactory.fromResourceDescriptor(source, credentialsLevel, context);
        CredentialsDescriptor destinationCredentialDescriptor =
                CredentialsDescriptorFactory.fromResourceDescriptor(destination, credentialsLevel, context);
        return resourceCredentialsService.copyResourceCredentials(
                sourceCredentialDescriptor, destinationCredentialDescriptor, credentialsLevel, overwrite);
    }

    public boolean deleteToolset(ProxyContext context, ResourceDescriptor resource, EtagHeader etag) {

        // TODO: support removal all USER and APP credentials for public toolsets
        // TODO: support removal all USER and APP credentials for shared toolsets (?)
        CredentialsLocator credentialsLocator = CredentialsLocatorFactory.fromAnyUrl(resource.getUrl(), context, ResourceTypes.TOOL_SET);
        resourceCredentialsService.deleteResourceCredentials(credentialsLocator);

        return resourceService.deleteResource(resource, etag);
    }

    private void validateCatalogProperties(ToolSet toolSet) {
        try {
            catalogSchemaService.validate(toolSet);
        } catch (CatalogSchemaValidationException e) {
            throw new HttpException(HttpStatus.BAD_REQUEST, "Catalog properties validation failed: " + e.getMessage(), e);
        }
    }

    private static String getTargetFolderForCatalogFiles(ResourceDescriptor target) {
        String toolSetName = target.getName();
        String parentPath = target.getParentPath();
        return (parentPath == null ? "" : parentPath + ResourceDescriptor.PATH_SEPARATOR)
                + "." + toolSetName + ResourceDescriptor.PATH_SEPARATOR;
    }

    private static List<ResourceDescriptor> toDestCatalogFiles(ResourceDescriptor dest, List<ResourceDescriptor> sourceFiles) {
        if (sourceFiles.isEmpty()) {
            return List.of();
        }
        String targetFolder = getTargetFolderForCatalogFiles(dest);
        List<ResourceDescriptor> result = new ArrayList<>();
        for (ResourceDescriptor file : sourceFiles) {
            String path = targetFolder + file.getName();
            if (file.isFolder()) {
                path += ResourceDescriptor.PATH_SEPARATOR;
            }
            result.add(ResourceDescriptorFactory.fromDecoded(ResourceTypes.FILE, dest.getBucketName(), dest.getBucketLocation(), path));
        }
        return result;
    }

    private static void verifyToolSet(ResourceDescriptor resource) {
        if (resource.isFolder() || resource.getType() != ResourceTypes.TOOL_SET) {
            throw new IllegalArgumentException("Invalid application url: " + resource.getUrl());
        }
    }

    private void verifyCredentials(ProxyContext context, ResourceDescriptor resource,
                                   Map<CredentialsLevel, Boolean> copyingStrategy) {
        for (Map.Entry<CredentialsLevel, Boolean> entry : copyingStrategy.entrySet()) {
            CredentialsLevel credentialsLevel = entry.getKey();
            boolean isRequired = entry.getValue();

            if (isRequired) {
                CredentialsDescriptor credentialsDescriptor =
                        CredentialsDescriptorFactory.fromResourceDescriptor(resource, credentialsLevel, context);
                ResourceCredentials resourceCredentials = resourceCredentialsService.getResourceCredentials(credentialsDescriptor);
                if (resourceCredentials == null || resourceCredentials.getCredentialsLevel() != credentialsLevel) {
                    throw new ResourceNotFoundException("Global toolset credentials are not found. ResourceId: %s"
                            .formatted(resource.getUrl()));
                }
            }
        }
    }

}
