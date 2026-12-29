package com.epam.aidial.core.server.service.dependency;

import com.epam.aidial.core.server.validation.CollectionIssue;

import java.util.List;

/**
 * The edges found in the body of one Deployment and the problems met; an issue is logged with its pointer, never a value.
 *
 * @param issues values that do not match their schema, and schemas that cannot be evaluated; a missing schema is shown by its edge instead
 */
record DiscoveryResult(List<DiscoveredEdge> edges, List<CollectionIssue> issues) {
}
