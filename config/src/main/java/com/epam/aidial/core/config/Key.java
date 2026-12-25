package com.epam.aidial.core.config;

import com.epam.aidial.core.config.annotation.EncryptedField;
import com.epam.aidial.core.config.databind.IpAddressRangeDeserializer;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import lombok.Data;
import lombok.ToString;

import java.util.ArrayList;
import java.util.List;

@Data
public class Key {

    /**
     * The prefix of every key id: config keys bind only the {@code platform} bucket.
     */
    public static final String ID_PREFIX = "keys/platform/";

    /**
     * The prefix of the key ids of one bucket: {@code keys/platform/} or {@code keys/<sa-id>/}.
     */
    public static String idPrefix(String bucket) {
        return "keys/" + bucket + "/";
    }

    @ToString.Exclude
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    @EncryptedField
    private String key;
    /**
     * The canonical id {@code keys/platform/<name>}: a blob key's path, back-filled on load, or a file key's own.
     * Read but never written, so key reads and the per-request keys that copy the root key never carry it.
     */
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    private String id;
    /**
     * Names an API-managed key for its whole life: derived from its id and its blob's creation time when Core loads or
     * writes the blob, so an update keeps it and a delete and a new create change it. Null for a file key. Never
     * serialized: a Core without the field refuses a key body or a per-request key's {@code originalKey} that has it.
     */
    @JsonIgnore
    private String uid;
    private String project;
    /** Optional contact information, not an authenticated identity. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String owner;
    private String role;
    private boolean secured;
    private List<String> roles;
    @JsonDeserialize(using = IpAddressRangeDeserializer.class)
    private IpAddressRanges allowedIpAddressRanges;
    /**
     * The budget that pays the key's calls; required while spending limits are on. Left out when null, so that a
     * per-request key copying an unbound key stays readable by a Core without the field.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private KeyBudget budget;

    @JsonIgnore
    public List<String> getMergedRoles() {
        List<String> result = new ArrayList<>();
        if (roles != null) {
            result.addAll(roles);
        }
        if (role != null) {
            result.add(role);
        }
        return result;
    }
}
