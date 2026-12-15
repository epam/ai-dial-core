package com.epam.aidial.core.server.validation;

/**
 * A problem met while collecting markers; references may have been missed. It carries no message and no value, because both can hold a
 * credential.
 *
 * @param pointer RFC 6901 pointer relative to the properties that were collected; empty for the root
 */
public record CollectionIssue(CollectionIssueKind kind, String pointer) {
}
