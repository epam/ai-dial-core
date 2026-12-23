package com.epam.aidial.core.server.data;

import org.junit.jupiter.api.Test;

import java.util.regex.Matcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class RouteTemplateTest {

    @Test
    void consentAndManagementRoutesCannotCrossMatch() {
        String management = "/v1/applications/my-app/external-services/dial";
        String consent = "/v1/applications/my-app/external-services/dial/consent";

        assertTrue(RouteTemplate.EXTERNAL_SERVICE_MANAGEMENT.matches(management));
        assertTrue(RouteTemplate.EXTERNAL_SERVICE_CONSENT.matches(consent));
        assertFalse(RouteTemplate.EXTERNAL_SERVICE_MANAGEMENT.matches(consent));
        assertFalse(RouteTemplate.EXTERNAL_SERVICE_CONSENT.matches(management));
    }

    @Test
    void consentRoutesStaySeparateForPathologicalNames() {
        // The service id disallows '/', and both patterns are $-anchored, so neither an app path containing
        // an "external-services" segment nor a service literally named "consent" can cross the boundary.
        String consentUnderNestedAppPath = "/v1/applications/public/my/external-services/app1/external-services/dial/consent";
        String serviceNamedConsent = "/v1/applications/my-app/external-services/consent";

        assertTrue(RouteTemplate.EXTERNAL_SERVICE_CONSENT.matches(consentUnderNestedAppPath));
        assertFalse(RouteTemplate.EXTERNAL_SERVICE_MANAGEMENT.matches(consentUnderNestedAppPath));
        assertTrue(RouteTemplate.EXTERNAL_SERVICE_MANAGEMENT.matches(serviceNamedConsent));
        assertFalse(RouteTemplate.EXTERNAL_SERVICE_CONSENT.matches(serviceNamedConsent));
    }

    @Test
    void universalFileRoutesSplitAtFirstDelimiter() {
        for (String group : new String[] {"skills", "projects"}) {
            Matcher file = RouteTemplate.UNIVERSAL_RESOURCE_FILE.getPattern().matcher("/v1/" + group + "/bucket/team/resource/files/refs/files/a.md");
            assertTrue(file.matches());
            assertEquals("team/resource", file.group("path"));
            assertEquals("refs/files/a.md", file.group("filePath"));
            assertTrue(RouteTemplate.UNIVERSAL_RESOURCE_FILE.matches("/v1/" + group + "/bucket/resource/files/"));
            assertTrue(RouteTemplate.UNIVERSAL_RESOURCE_FILE_METADATA.matches("/v1/metadata/" + group + "/bucket/resource/files"));
            assertTrue(RouteTemplate.UNIVERSAL_RESOURCE_FILE_METADATA.matches("/v1/metadata/" + group + "/bucket/resource/files/refs/"));
            assertFalse(RouteTemplate.UNIVERSAL_RESOURCE_FILE.matches("/v1/" + group + "/bucket/resource"));
            assertFalse(RouteTemplate.UNIVERSAL_RESOURCE_FILE.matches("/v1/" + group + "/bucket/folder/"));
            assertFalse(RouteTemplate.UNIVERSAL_RESOURCE_FILE_METADATA.matches("/v1/metadata/" + group + "/bucket/"));
        }
        assertFalse(RouteTemplate.UNIVERSAL_RESOURCE_FILE.matches("/v1/prompts/bucket/p/files/a.md"));
        assertFalse(RouteTemplate.UNIVERSAL_RESOURCE_FILE.matches("/v2/skills/bucket/s/files/a.md"));
    }

    @Test
    void complexResourceRoutesMatchSkillsAndProjectsOnly() {
        for (String group : new String[] {"skills", "projects"}) {
            Matcher resource = RouteTemplate.COMPLEX_RESOURCE.getPattern().matcher("/v2/" + group + "/bucket/dir/name");
            assertTrue(resource.matches());
            assertEquals(group, resource.group("group"));
            assertTrue(RouteTemplate.COMPLEX_RESOURCE_FILE.matches("/v2/" + group + "/bucket/name/files/a/b.txt"));
            assertTrue(RouteTemplate.RESOURCE_FOLDER.matches("/v2/" + group + "/bucket/dir/"));
            assertTrue(RouteTemplate.COMPLEX_RESOURCE_METADATA.matches("/v2/metadata/" + group + "/bucket/dir/"));
            assertTrue(RouteTemplate.COMPLEX_RESOURCE_FILE_METADATA.matches("/v2/metadata/" + group + "/bucket/name/files"));
        }

        assertFalse(RouteTemplate.COMPLEX_RESOURCE.matches("/v2/prompts/bucket/name"));
        assertFalse(RouteTemplate.COMPLEX_RESOURCE_METADATA.matches("/v2/metadata/prompts/bucket/name"));
    }

    @Test
    void userConsentListAndRecordRoutes() {
        assertTrue(RouteTemplate.USER_CONSENTS.matches("/v1/consent"));
        assertFalse(RouteTemplate.USER_CONSENT.matches("/v1/consent"));
        assertTrue(RouteTemplate.USER_CONSENT.matches("/v1/consent/applications/bucket/app"));
        assertFalse(RouteTemplate.USER_CONSENTS.matches("/v1/consent/applications/bucket/app"));
    }

    @Test
    void serviceAccountRecordRoutesAreConfigEntityRoutes() {
        String id = "sa-3f2c9e1a-0000-4000-8000-000000000001";

        assertTrue(RouteTemplate.CONFIG_RESOURCE.matches("/v1/service_accounts/platform/" + id));
        assertTrue(RouteTemplate.CONFIG_RESOURCE.matches("/v1/service_accounts/platform/"));
        assertTrue(RouteTemplate.CONFIG_RESOURCE_METADATA.matches("/v1/metadata/service_accounts/platform/"));
        assertTrue(RouteTemplate.CONFIG_RESOURCE.matches("/v1/keys/" + id + "/imf-ci"));
        assertTrue(RouteTemplate.CONFIG_RESOURCE_METADATA.matches("/v1/metadata/keys/" + id + "/"));
    }

    @Test
    void serviceAccountCreationRouteIsTheBareCollection() {
        assertTrue(RouteTemplate.SERVICE_ACCOUNT_COLLECTION.matches("/v1/service_accounts/platform"));
        assertFalse(RouteTemplate.SERVICE_ACCOUNT_COLLECTION.matches("/v1/service_accounts/platform/"));
        assertFalse(RouteTemplate.SERVICE_ACCOUNT_COLLECTION.matches("/v1/service_accounts/platform/sa-1"));
        assertFalse(RouteTemplate.CONFIG_RESOURCE.matches("/v1/service_accounts/platform"));
    }
}
