package com.epam.aidial.core.server.service.dependency;

import com.epam.aidial.core.server.data.ResourceLink;
import com.epam.aidial.core.server.security.EncryptionService;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;

import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;

/**
 * Reads and validates the body of a dependency list request. Every problem is a 400 whose message names the
 * field or the index of the resource and never the submitted value, because a value can be a credential.
 */
public final class DependencyRequestParser {

    /** The most items that {@code resources} may hold: each root costs a walk of its own. The size of one walk is not limited. */
    public static final int MAX_ROOTS = 100;

    /**
     * The most bytes of a body: {@link #MAX_ROOTS} items of 4 KiB each, which a valid request never reaches (a URL path is at most 900 bytes,
     * three times that percent-encoded). A larger body is refused with {@code 413} before it is parsed.
     */
    public static final int MAX_BODY_BYTES = MAX_ROOTS * 4096;

    /** The roots in the order submitted; the access policy decides whether the caller may use each. */
    public record DependencyRequest(List<ResourceDescriptor> roots) {
    }

    private DependencyRequestParser() {
    }

    /**
     * @param encryptionService decrypts the bucket of a URL in a user bucket; a root in any bucket is parsed, and the access policy decides
     *                          whether the caller may use it
     */
    public static DependencyRequest parse(String body, EncryptionService encryptionService) {
        DependencyRequestBody raw;
        try {
            raw = ProxyUtil.MAPPER.readerFor(DependencyRequestBody.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readValue(body);
        } catch (JsonProcessingException e) {
            throw newBadRequestException("The request body is not valid for this endpoint");
        }
        if (raw == null || raw.resources() == null || raw.resources().isEmpty()) {
            throw newBadRequestException("resources must hold at least one item");
        }
        if (raw.resources().size() > MAX_ROOTS) {
            throw newBadRequestException("resources must hold at most " + MAX_ROOTS + " items");
        }

        List<ResourceDescriptor> roots = new ArrayList<>();
        for (int i = 0; i < raw.resources().size(); i++) {
            roots.add(toRoot(i, raw.resources().get(i), encryptionService));
        }
        return new DependencyRequest(List.copyOf(roots));
    }

    private static ResourceDescriptor toRoot(int index, @Nullable ResourceLink root, EncryptionService encryptionService) {
        String message = "resources[" + index + "] must be an Application, a Model, an Interceptor, a Router, an Alias or a ToolSet";
        if (root == null || root.url() == null) {
            throw newBadRequestException(message);
        }
        ResourceDescriptor descriptor;
        try {
            descriptor = ResourceDescriptorFactory.fromAnyUrl(root.url(), encryptionService);
        } catch (RuntimeException e) {
            throw newBadRequestException(message);
        }
        ResourceTypes type = DependencyTypePolicy.resolveType(descriptor);
        if (!DependencyTypePolicy.isRoot(type) || descriptor.isFolder()) {
            throw newBadRequestException(message);
        }
        return descriptor;
    }

    private static HttpException newBadRequestException(String message) {
        return new HttpException(HttpStatus.BAD_REQUEST, message);
    }
}
