package com.epam.aidial.core.server.data;

import com.epam.aidial.core.config.Rule;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import lombok.Data;
import lombok.experimental.Accessors;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Data
@Accessors(chain = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public class Publication {
    /**
     * Publication url: publications/bucket/id.
     */
    String url;
    String name;
    /**
     * Target directory prefix to publish; for example: public/ or public/folder/.
     */
    String targetFolder;
    Status status;
    Long createdAt;
    @JsonSetter(nulls = Nulls.SKIP)
    List<Resource> resources = List.of();
    Set<ResourceTypes> resourceTypes;
    List<Rule> rules;
    String etag;
    String author;
    String displayAuthor;

    public enum Status {
        PENDING, APPROVED, REJECTED
    }

    @Data
    public static class Resource {
        ResourceAction action;
        /**
         * Source resource url to publish from: files/bucket/folder/file.txt.
         */
        String sourceUrl;
        /**
         * Target resource url to publish to: files/public/folder/file.
         */
        String targetUrl;
        /**
         * Review resource url to review: files/review-bucket/folder/file.txt
         */
        String reviewUrl;

        /**
         * Publishes credentials linked to a resource.
         *
         * <p>Resources can have credentials associated with them. When publishing, these
         * credentials may also be published, but only if they are defined at the
         * {@code Global} level.
         *
         * <p>If {@code publishCredentials} is set to {@code true} and global credentials
         * are available, then they will be published. If global credentials are not available,
         * then the credentials will not be published.
         */
        boolean publishCredentials;
    }

    public enum ResourceAction {
        ADD, DELETE, ADD_IF_ABSENT
    }

    public Set<ResourceTypes> getResourceTypes() {
        if (resourceTypes != null) {
            return resourceTypes;
        }
        if (resources == null) {
            return Set.of();
        }
        Set<ResourceTypes> resourceTypes = new HashSet<>();
        for (Resource resource : resources) {
            String resourceUrl = resource.getTargetUrl();
            String resourceType = resourceUrl.substring(0, resourceUrl.indexOf('/'));
            resourceTypes.add(ResourceTypes.of(resourceType));
        }

        return resourceTypes;
    }
}