package com.epam.aidial.core.server.service;

import com.epam.aidial.core.server.validation.CollectionIssueKind;
import com.networknt.schema.JsonSchema;

import javax.annotation.Nullable;

/** The schema of a Deployment's properties, or the issue that says why it cannot be evaluated. */
public record ReferenceSchema(@Nullable JsonSchema schema, @Nullable CollectionIssueKind issue) {
}
