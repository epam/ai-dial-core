package com.epam.aidial.core.server.security;

import com.epam.aidial.core.server.data.RouteTemplate;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for the slice 1S.0 routing + allowlist scaffold. No HTTP / no Redis — pure
 * structural assertions on {@link RouteTemplate#CONFIG_RESOURCE} and
 * {@link EntityBucketBinding#isAllowed(String, String)}.
 */
class EntityBucketBindingTest {

    @Test
    void configResourceRegexMatchesAdminConfigTypes() {
        // U.0 (2026-05-20): the path group is mandatory — the trailing-slash variant matches with
        // empty path (handler returns 404 for the empty path), the no-slash variant does NOT match
        // and falls through to the default 404.
        assertTrue(RouteTemplate.CONFIG_RESOURCE.matches("/v1/models/platform/gpt-4"));
        assertTrue(RouteTemplate.CONFIG_RESOURCE.matches("/v1/models/platform/"));
        assertFalse(RouteTemplate.CONFIG_RESOURCE.matches("/v1/models/platform"));
        assertTrue(RouteTemplate.CONFIG_RESOURCE.matches("/v1/interceptors/platform/guardrail"));
        assertTrue(RouteTemplate.CONFIG_RESOURCE.matches("/v1/roles/platform/viewer"));
        assertTrue(RouteTemplate.CONFIG_RESOURCE.matches("/v1/keys/platform/proxyKey1"));
        assertTrue(RouteTemplate.CONFIG_RESOURCE.matches("/v1/routes/platform/route1"));
        assertTrue(RouteTemplate.CONFIG_RESOURCE.matches("/v1/schemas/platform/example"));
        assertTrue(RouteTemplate.CONFIG_RESOURCE.matches("/v1/settings/platform/global"));
        assertTrue(RouteTemplate.CONFIG_RESOURCE.matches("/v1/routers/platform/r1"));
        // one segment is the router lookup, not a config entity
        assertFalse(RouteTemplate.CONFIG_RESOURCE.matches("/v1/routers/r1"));
    }

    @Test
    void configResourceRegexMatchesPolicyRecordsWithOneFolderLevel() {
        assertTrue(RouteTemplate.CONFIG_RESOURCE.matches("/v1/policies/platform/anthropic-pro-500"));
        assertTrue(RouteTemplate.CONFIG_RESOURCE.matches("/v1/policies/platform/ORG/personal-standard"));
        assertTrue(RouteTemplate.CONFIG_RESOURCE.matches("/v1/policy_assignments/platform/project-a/grant-1"));
        assertTrue(RouteTemplate.CONFIG_RESOURCE_METADATA.matches("/v1/metadata/policy_assignments/platform/project-a/"));
        assertTrue(RouteTemplate.CONFIG_RESOURCE_METADATA.matches("/v1/metadata/policies/platform/"));
    }

    @Test
    void configResourceMetadataRegexMatches() {
        // U.0 sibling metadata route. Same alternation, mandatory path group.
        assertTrue(RouteTemplate.CONFIG_RESOURCE_METADATA.matches("/v1/metadata/models/platform/"));
        assertTrue(RouteTemplate.CONFIG_RESOURCE_METADATA.matches("/v1/metadata/models/platform/gpt-4"));
        assertTrue(RouteTemplate.CONFIG_RESOURCE_METADATA.matches("/v1/metadata/interceptors/platform/"));
        assertTrue(RouteTemplate.CONFIG_RESOURCE_METADATA.matches("/v1/metadata/settings/platform/"));
        assertTrue(RouteTemplate.CONFIG_RESOURCE_METADATA.matches("/v1/metadata/routers/platform/"));
        assertFalse(RouteTemplate.CONFIG_RESOURCE_METADATA.matches("/v1/metadata/widgets/public/foo"));
        assertFalse(RouteTemplate.CONFIG_RESOURCE_METADATA.matches("/v1/models/platform/gpt-4"));
    }

    @Test
    void aliasesHaveTheirOwnRoutesAndLiveInThePublicOrPlatformBucket() {
        assertTrue(RouteTemplate.ALIAS_RESOURCE.matches("/v1/aliases/public/assistant-v1"));
        assertTrue(RouteTemplate.ALIAS_RESOURCE.matches("/v1/aliases/platform/assistant-v1"));
        assertTrue(RouteTemplate.ALIAS_RESOURCE_METADATA.matches("/v1/metadata/aliases/public/"));
        assertTrue(RouteTemplate.ALIAS_RESOURCE_METADATA.matches("/v1/metadata/aliases/platform/"));
        assertFalse(RouteTemplate.RESOURCE.matches("/v1/aliases/public/assistant-v1"));
        assertFalse(RouteTemplate.RESOURCE_METADATA.matches("/v1/metadata/aliases/public/"));
        assertFalse(RouteTemplate.CONFIG_RESOURCE.matches("/v1/aliases/public/assistant-v1"));

        assertTrue(EntityBucketBinding.isAllowed("aliases", "public"));
        assertTrue(EntityBucketBinding.isAllowed("aliases", "platform"));
        assertFalse(EntityBucketBinding.isAllowed("aliases", "3CcedGxCx23EwiVbVmscVktScRyf46KypuBQ65miviST"));
    }

    @Test
    void platformAppToolsetResourceRegexMatchesOnlyPlatformBucket() {
        assertTrue(RouteTemplate.PLATFORM_APP_TOOLSET_RESOURCE.matches("/v1/applications/platform/my-app"));
        assertTrue(RouteTemplate.PLATFORM_APP_TOOLSET_RESOURCE.matches("/v1/toolsets/platform/my-toolset"));
        // public-bucket apps/toolsets keep routing via RouteTemplate.RESOURCE, not this template.
        assertFalse(RouteTemplate.PLATFORM_APP_TOOLSET_RESOURCE.matches("/v1/applications/public/my-app"));
        assertFalse(RouteTemplate.PLATFORM_APP_TOOLSET_RESOURCE.matches("/v1/toolsets/public/my-toolset"));
        assertFalse(RouteTemplate.PLATFORM_APP_TOOLSET_RESOURCE.matches("/v1/models/platform/gpt-4"));
    }

    @Test
    void platformAppToolsetResourceMetadataRegexMatchesOnlyPlatformBucket() {
        assertTrue(RouteTemplate.PLATFORM_APP_TOOLSET_RESOURCE_METADATA.matches("/v1/metadata/applications/platform/my-app"));
        assertTrue(RouteTemplate.PLATFORM_APP_TOOLSET_RESOURCE_METADATA.matches("/v1/metadata/toolsets/platform/my-toolset"));
        assertFalse(RouteTemplate.PLATFORM_APP_TOOLSET_RESOURCE_METADATA.matches("/v1/metadata/applications/public/my-app"));
    }

    @Test
    void configResourceRegexRejectsNonAdminConfigTypes() {
        // RESOURCE-bound types stay out of CONFIG_RESOURCE — they route via existing RouteTemplate.RESOURCE.
        assertFalse(RouteTemplate.CONFIG_RESOURCE.matches("/v1/conversations/Userbucket123/conv1"));
        assertFalse(RouteTemplate.CONFIG_RESOURCE.matches("/v1/applications/public/app"));
        // Files keep their dedicated FILES route.
        assertFalse(RouteTemplate.CONFIG_RESOURCE.matches("/v1/files/Userbucket123/file.txt"));
        // Unknown type — caller cannot enumerate the closed alternation.
        assertFalse(RouteTemplate.CONFIG_RESOURCE.matches("/v1/widgets/public/foo"));
    }

    @Test
    void allowsKnownPairs() {
        assertTrue(EntityBucketBinding.isAllowed("models", EntityBucketBinding.PLATFORM_BUCKET));
        assertTrue(EntityBucketBinding.isAllowed("schemas", EntityBucketBinding.PLATFORM_BUCKET));
        assertTrue(EntityBucketBinding.isAllowed("interceptors", EntityBucketBinding.PLATFORM_BUCKET));
        assertTrue(EntityBucketBinding.isAllowed("settings", EntityBucketBinding.PLATFORM_BUCKET));
        assertTrue(EntityBucketBinding.isAllowed("applications", "public"));
        assertTrue(EntityBucketBinding.isAllowed("toolsets", "public"));
        // applications/toolsets are also API-managed in the platform bucket now.
        assertTrue(EntityBucketBinding.isAllowed("applications", EntityBucketBinding.PLATFORM_BUCKET));
        assertTrue(EntityBucketBinding.isAllowed("toolsets", EntityBucketBinding.PLATFORM_BUCKET));
        // files / prompts / conversations also accept user buckets via the wildcard.
        assertTrue(EntityBucketBinding.isAllowed("files", "Userbucket123"));
        assertTrue(EntityBucketBinding.isAllowed("prompts", "Userbucket123"));
    }

    @Test
    void limitRecordsLiveInThePlatformBucketOnly() {
        assertTrue(EntityBucketBinding.isAllowed("policies", EntityBucketBinding.PLATFORM_BUCKET));
        assertTrue(EntityBucketBinding.isAllowed("policy_assignments", EntityBucketBinding.PLATFORM_BUCKET));
        assertFalse(EntityBucketBinding.isAllowed("policies", "public"));
        assertFalse(EntityBucketBinding.isAllowed("policy_assignments", "Userbucket123"));
    }

    @Test
    void routersLiveInThePlatformBucketOnly() {
        assertTrue(EntityBucketBinding.isAllowed("routers", EntityBucketBinding.PLATFORM_BUCKET));
        assertFalse(EntityBucketBinding.isAllowed("routers", "public"));
        assertFalse(EntityBucketBinding.isAllowed("routers", "Userbucket123"));
    }

    @Test
    void rejectsMismatchedPairs() {
        assertFalse(EntityBucketBinding.isAllowed("interceptors", "public"));
        assertFalse(EntityBucketBinding.isAllowed("keys", "public"));
        assertFalse(EntityBucketBinding.isAllowed("models", "public"));
        assertFalse(EntityBucketBinding.isAllowed("schemas", "public"));
        // Wildcard does not extend to the platform bucket — only public + user buckets.
        assertFalse(EntityBucketBinding.isAllowed("files", EntityBucketBinding.PLATFORM_BUCKET));
        // Unknown entity type.
        assertFalse(EntityBucketBinding.isAllowed("widgets", "public"));
    }

    @Test
    void testServiceAccountBucket() {
        String id = "sa-3f2c9e1a-0000-4000-8000-000000000001";

        assertTrue(EntityBucketBinding.isAllowed("keys", id));
        assertTrue(EntityBucketBinding.isAllowed("keys", "platform"));
        assertFalse(EntityBucketBinding.isAllowed("keys", "public"));
        assertFalse(EntityBucketBinding.isAllowed("keys", "sa-1234"));
        assertFalse(EntityBucketBinding.isAllowed("keys", id.toUpperCase()));
        // only keys bind a service account bucket
        assertFalse(EntityBucketBinding.isAllowed("models", id));
        assertFalse(EntityBucketBinding.isAllowed("policies", id));
        assertFalse(EntityBucketBinding.isAllowed("service_accounts", id));
        assertFalse(EntityBucketBinding.isAllowed("service_accounts", "public"));
        assertTrue(EntityBucketBinding.isAllowed("service_accounts", "platform"));
    }
}
