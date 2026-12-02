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
    private String project;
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
