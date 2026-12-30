package com.epam.aidial.core.config;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The stored record of a service Virtual User: a non-personal principal with a space of its own,
 * {@code ServiceAccounts/<id>/}. Written through {@code /v1/service_accounts} only.
 */
@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ServiceAccount {

    public static final String ID_PREFIX = "sa-";
    /**
     * The id Core generates, and the bucket segment of the account in resource URLs: the UUID is lowercase.
     */
    public static final String ID_REGEX = "sa-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    public static final Pattern ID_PATTERN = Pattern.compile(ID_REGEX);

    /**
     * Set by Core; when a body carries it, it must equal the id of the path.
     */
    private String id;
    /**
     * Display metadata: not unique, never matched by a rule or named by a bucket.
     */
    private String displayName;
    /**
     * Display metadata only, never an enforcement input.
     */
    private String owner;
    /**
     * The stored claims of the account (interim).
     */
    private List<String> roles;
    /**
     * The close flag: a closed account keeps its record, its id and its bucket.
     */
    private boolean disabled;
    private String description;

    public static boolean isId(String value) {
        return value != null && ID_PATTERN.matcher(value).matches();
    }

    public static String newId() {
        return ID_PREFIX + UUID.randomUUID();
    }
}
