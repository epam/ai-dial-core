package com.epam.aidial.core.server.security;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.config.ResourceDependency;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.alias.AliasPass;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.AutoSharedData;
import com.epam.aidial.core.server.data.InitiatorAccess;
import com.epam.aidial.core.server.data.permission.PerRequestSharedData;
import com.epam.aidial.core.server.service.ApplicationSchemaService;
import com.epam.aidial.core.server.service.DeploymentService;
import com.epam.aidial.core.server.service.OrgUnitApprovals;
import com.epam.aidial.core.server.service.OrgUnitGrants;
import com.epam.aidial.core.server.service.RuleService;
import com.epam.aidial.core.server.service.ShareService;
import com.epam.aidial.core.server.service.UserResourceConsentService;
import com.epam.aidial.core.server.util.BucketBuilder;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.storage.data.MetadataBase;
import com.epam.aidial.core.storage.data.ResourceFolderMetadata;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

@ExtendWith(MockitoExtension.class)
public class AccessServiceTest {

    @Mock
    private EncryptionService encryptionService;

    @Mock
    private RuleService ruleService;

    @Mock
    private OrgUnitApprovals orgUnitApprovals;

    @Mock
    private OrgUnitGrants orgUnitGrants;

    @Mock
    private ShareService shareService;

    @Mock
    private ProxyContext context;

    @Test
    public void testGetAppResourceAccess_RootFolder() {
        ProxyContext context = mock(ProxyContext.class);
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("key");
        when(context.getApiKeyData()).thenReturn(apiKeyData);
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        when(context.getUserId()).thenReturn("user");
        when(context.getSourceDeployment()).thenReturn("source");
        ResourceDescriptor descriptor = new ResourceDescriptor(ResourceTypes.FILE, null, List.of(), "bucket", "Users/user/", true);

        Map<ResourceDescriptor, Set<ResourceAccessType>> result = AccessService.getAppResourceAccess(Set.of(descriptor), context);

        assertTrue(result.isEmpty());
    }

    @Test
    public void testGetAppResourceAccess_Folder() {
        ProxyContext context = mock(ProxyContext.class);
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("key");
        when(context.getApiKeyData()).thenReturn(apiKeyData);
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        when(context.getUserId()).thenReturn("user");
        when(context.getSourceDeployment()).thenReturn("source");
        ResourceDescriptor descriptor = new ResourceDescriptor(ResourceTypes.FILE, null, List.of("folder"), "bucket", "Users/user/", true);

        Map<ResourceDescriptor, Set<ResourceAccessType>> result = AccessService.getAppResourceAccess(Set.of(descriptor), context);

        assertTrue(result.isEmpty());
    }

    @Test
    public void testGetAppResourceAccess_File() {
        ProxyContext context = mock(ProxyContext.class);
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("key");
        when(context.getApiKeyData()).thenReturn(apiKeyData);
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        when(context.getUserId()).thenReturn("user");
        when(context.getSourceDeployment()).thenReturn("source");
        ResourceDescriptor descriptor = new ResourceDescriptor(ResourceTypes.FILE, "file.json", List.of(), "bucket", "Users/user/", false);

        Map<ResourceDescriptor, Set<ResourceAccessType>> result = AccessService.getAppResourceAccess(Set.of(descriptor), context);

        assertTrue(result.isEmpty());
    }

    @Test
    public void testGetAppResourceAccess_AppDataFile() {
        ProxyContext context = mock(ProxyContext.class);
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("key");
        when(context.getApiKeyData()).thenReturn(apiKeyData);
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        when(context.getUserId()).thenReturn("user");
        when(context.getSourceDeployment()).thenReturn("app");
        ResourceDescriptor descriptor = new ResourceDescriptor(ResourceTypes.FILE, "file.json", List.of("appdata", "app"), "bucket", "Users/user/", false);

        Map<ResourceDescriptor, Set<ResourceAccessType>> result = AccessService.getAppResourceAccess(Set.of(descriptor), context);

        assertTrue(result.containsKey(descriptor));
        assertEquals(ResourceAccessType.ALL, result.get(descriptor));
    }

    @Test
    public void testGetAppResourceAccess_AppDataFolder() {
        ProxyContext context = mock(ProxyContext.class);
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("key");
        when(context.getApiKeyData()).thenReturn(apiKeyData);
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        when(context.getUserId()).thenReturn("user");
        when(context.getSourceDeployment()).thenReturn("app");
        ResourceDescriptor descriptor = new ResourceDescriptor(ResourceTypes.FILE, "app", List.of("appdata"), "bucket", "Users/user/", true);

        Map<ResourceDescriptor, Set<ResourceAccessType>> result = AccessService.getAppResourceAccess(Set.of(descriptor), context);

        assertTrue(result.containsKey(descriptor));
        assertEquals(ResourceAccessType.ALL, result.get(descriptor));
    }

    @Test
    public void testGetAppResourceAccess_DeploymentNameHasSpecialChars() {
        ProxyContext context = mock(ProxyContext.class);
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("key");
        when(context.getApiKeyData()).thenReturn(apiKeyData);
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        when(context.getUserId()).thenReturn("user");
        when(context.getSourceDeployment()).thenReturn("test app");
        ResourceDescriptor descriptor = new ResourceDescriptor(ResourceTypes.FILE, "file.json", List.of("appdata", "test app"), "bucket", "Users/user/", false);

        Map<ResourceDescriptor, Set<ResourceAccessType>> result = AccessService.getAppResourceAccess(Set.of(descriptor), context);

        assertTrue(result.containsKey(descriptor));
        assertEquals(ResourceAccessType.ALL, result.get(descriptor));
    }

    @Test
    public void testGetAppResourceAccess_NoUserOrProject() {
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("key");
        lenient().when(context.getApiKeyData()).thenReturn(apiKeyData);
        when(context.getUserId()).thenReturn(null);
        when(context.getProject()).thenReturn(null);
        when(context.getSourceDeployment()).thenReturn("app");
        ResourceDescriptor appData = new ResourceDescriptor(ResourceTypes.FILE, "file.json", List.of("appdata", "app"), "bucket", "Users/user/", false);
        ResourceDescriptor file = new ResourceDescriptor(ResourceTypes.FILE, "file.json", List.of(), "bucket", "Users/user/", false);
        Set<ResourceDescriptor> resources = Set.of(appData, file);

        assertEquals(Map.of(), AccessService.getAppResourceAccess(resources, context));
        assertEquals(Map.of(), AccessService.getAppResourceAccess(resources, context, "app"));
        verify(context, never()).getApiKeyData();
    }

    @Test
    public void testGetAppResourceAccess_AppDataForUserWithExplicitDeployment() {
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("key");
        when(context.getApiKeyData()).thenReturn(apiKeyData);
        when(context.getUserId()).thenReturn("user");
        ResourceDescriptor appData = new ResourceDescriptor(ResourceTypes.FILE, "file.json", List.of("appdata", "app"), "bucket", "Users/user/", false);
        ResourceDescriptor otherOwner = new ResourceDescriptor(ResourceTypes.FILE, "file.json", List.of("appdata", "app"), "other-bucket", "Users/other/", false);
        ResourceDescriptor file = new ResourceDescriptor(ResourceTypes.FILE, "file.json", List.of(), "bucket", "Users/user/", false);

        assertEquals(Map.of(appData, ResourceAccessType.ALL),
                AccessService.getAppResourceAccess(Set.of(appData, otherOwner, file), context, "app"));
        verify(context, never()).getSourceDeployment();
    }

    @Test
    public void testGetAppResourceAccess_AppDataForProject() {
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("key");
        when(context.getApiKeyData()).thenReturn(apiKeyData);
        when(context.getUserId()).thenReturn(null);
        when(context.getProject()).thenReturn("project");
        when(context.getSourceDeployment()).thenReturn("app");
        ResourceDescriptor appData = new ResourceDescriptor(ResourceTypes.FILE, "file.json", List.of("appdata", "app"), "bucket", "Keys/project/", false);
        ResourceDescriptor appDataFolder = new ResourceDescriptor(ResourceTypes.FILE, "app", List.of("appdata"), "bucket", "Keys/project/", true);
        ResourceDescriptor otherOwner = new ResourceDescriptor(ResourceTypes.FILE, "file.json", List.of("appdata", "app"), "other-bucket", "Users/user/", false);
        ResourceDescriptor file = new ResourceDescriptor(ResourceTypes.FILE, "file.json", List.of(), "bucket", "Keys/project/", false);
        Set<ResourceDescriptor> resources = Set.of(appData, appDataFolder, otherOwner, file);
        Map<ResourceDescriptor, Set<ResourceAccessType>> expected = Map.of(appData, ResourceAccessType.ALL, appDataFolder, ResourceAccessType.ALL);

        assertEquals(expected, AccessService.getAppResourceAccess(resources, context));
        assertEquals(expected, AccessService.getAppResourceAccess(resources, context, "app"));
    }

    @Test
    public void testGetAppResourceAccess_NoSourceDeployment() {
        when(context.getSourceDeployment()).thenReturn(null);
        ResourceDescriptor descriptor = new ResourceDescriptor(ResourceTypes.FILE, "file.json", List.of("appdata", "app"), "bucket", "Users/user/", false);

        assertEquals(Map.of(), AccessService.getAppResourceAccess(Set.of(descriptor), context));
        verify(context, never()).getUserId();
        verify(context, never()).getProject();
        verify(context, never()).getApiKeyData();
    }

    @Test
    public void testGetAppResourceAccess_WithoutPerRequestKey() {
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        when(context.getUserId()).thenReturn("user");
        when(context.getSourceDeployment()).thenReturn("app");
        ResourceDescriptor descriptor = new ResourceDescriptor(ResourceTypes.FILE, "file.json", List.of("appdata", "app"), "bucket", "Users/user/", false);

        assertEquals(Map.of(), AccessService.getAppResourceAccess(Set.of(descriptor), context));
        assertEquals(Map.of(), AccessService.getAppResourceAccess(Set.of(descriptor), context, "app"));
    }

    @Test
    public void testCanCreateCodeApps_WhenCreateCodeAppRolesUndefined() {
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        AccessService service = new AccessService(encryptionService, shareService, ruleService, orgUnitApprovals, orgUnitGrants,
                applicationSchemaService,
                new JsonObject("""
                {
                 "admin": {
                    "rules": [{"source": "roles", "function": "EQUAL", "targets": ["admin"]}]
                 }
                }
                """));
        assertTrue(service.canCreateCodeApps(context));
    }

    @Test
    public void testCanCreateCodeApps_WhenCreateCodeAppRolesEmpty() {
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        when(context.getUserRoles()).thenReturn(List.of("role1"));
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        AccessService service = new AccessService(encryptionService, shareService, ruleService, orgUnitApprovals, orgUnitGrants,
                applicationSchemaService,
                new JsonObject("""
                {
                 "admin": {
                    "rules": [{"source": "roles", "function": "EQUAL", "targets": ["admin"]}]
                 },
                 "createCodeAppRoles": []
                }
                """));
        assertFalse(service.canCreateCodeApps(context));
    }

    @Test
    public void testCanCreateCodeApps_WhenCreateCodeAppRolesNotEmpty_Forbidden() {
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        when(context.getUserRoles()).thenReturn(List.of("role1"));
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        AccessService service = new AccessService(encryptionService, shareService, ruleService, orgUnitApprovals, orgUnitGrants,
                applicationSchemaService,
                new JsonObject("""
                {
                 "admin": {
                    "rules": [{"source": "roles", "function": "EQUAL", "targets": ["admin"]}]
                 },
                 "createCodeAppRoles": ["admin"]
                }
                """));
        assertFalse(service.canCreateCodeApps(context));
    }

    @Test
    public void testCanCreateCodeApps_WhenCreateCodeAppRolesNotEmpty_Allowed() {
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        when(context.getUserRoles()).thenReturn(List.of("role1", "admin"));
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        AccessService service = new AccessService(encryptionService, shareService, ruleService, orgUnitApprovals, orgUnitGrants,
                applicationSchemaService,
                new JsonObject("""
                {
                 "admin": {
                    "rules": [{"source": "roles", "function": "EQUAL", "targets": ["admin"]}]
                 },
                 "createCodeAppRoles": ["admin"]
                }
                """));
        assertTrue(service.canCreateCodeApps(context));
    }

    @Test
    public void testCanCreateCodeApps_WhenPerRequestKey() {
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("key");
        when(context.getApiKeyData()).thenReturn(apiKeyData);
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        AccessService service = new AccessService(encryptionService, shareService, ruleService, orgUnitApprovals, orgUnitGrants,
                applicationSchemaService,
                new JsonObject("""
                {
                 "admin": {
                    "rules": [{"source": "roles", "function": "EQUAL", "targets": ["admin"]}]
                 },
                 "createCodeAppRoles": ["admin"]
                }
                """));
        assertTrue(service.canCreateCodeApps(context));
    }

    @Test
    public void testGetOwnResourcesAccessForChainedSchemaRichApplication_ApplicationHasTypeSchemaId() {
        Application application = mock(Application.class);
        when(application.hasApplicationTypeSchemaId()).thenReturn(true);
        when(context.getDeployment()).thenReturn(application);

        String initiatorBucket = "Users/user-sub-id/";
        ResourceDescriptor resource = new ResourceDescriptor(ResourceTypes.FILE, "file.json", List.of(), "bucket", initiatorBucket, false);

        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);

        try (MockedStatic<BucketBuilder> bucketBuilderMock = mockStatic(BucketBuilder.class)) {

            List<ResourceDescriptor> applicationFiles = List.of(resource);
            when(applicationSchemaService.getFiles(application)).thenReturn(applicationFiles);

            bucketBuilderMock.when(() -> BucketBuilder.buildInitiatorBucket(context))
                    .thenReturn(initiatorBucket);

            AccessService accessService = new AccessService(encryptionService, shareService, ruleService, orgUnitApprovals, orgUnitGrants,
                    applicationSchemaService,
                    new JsonObject("""
                            {
                             "admin": {
                                "rules": [{"source": "roles", "function": "EQUAL", "targets": ["admin"]}]
                             },
                             "createCodeAppRoles": ["admin"]
                            }
                            """));

            Map<ResourceDescriptor, Set<ResourceAccessType>> result =
                    accessService.getOwnResourcesAccessForChainedSchemaRichApplication(Set.of(resource), context);

            assertTrue(result.containsKey(resource));
            assertEquals(ResourceAccessType.READ_ONLY, result.get(resource));
        }
    }

    @Test
    public void testGetOwnResourcesAccessForChainedSchemaRichApplication_ApplicationHasNoTypeSchemaId() {
        Application application = mock(Application.class);
        when(application.hasApplicationTypeSchemaId()).thenReturn(false);
        when(context.getDeployment()).thenReturn(application);
        ResourceDescriptor resource = new ResourceDescriptor(ResourceTypes.FILE, "file.json", List.of(), "bucket", "Users/user/", false);
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        AccessService accessService = new AccessService(encryptionService, shareService, ruleService, orgUnitApprovals, orgUnitGrants,
                applicationSchemaService,
                new JsonObject("""
                {
                 "admin": {
                    "rules": [{"source": "roles", "function": "EQUAL", "targets": ["admin"]}]
                 },
                 "createCodeAppRoles": ["admin"]
                }
                """));
        Map<ResourceDescriptor, Set<ResourceAccessType>> result = accessService.getOwnResourcesAccessForChainedSchemaRichApplication(Set.of(resource), context);

        assertTrue(result.isEmpty());
    }

    @Test
    public void testGetOwnResourcesAccessForChainedSchemaRichApplication_NotAnApplication() {
        Deployment application = mock(Deployment.class);
        when(context.getDeployment()).thenReturn(application);
        ResourceDescriptor resource = new ResourceDescriptor(ResourceTypes.FILE, "file.json", List.of(), "bucket", "Users/user/", false);
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        AccessService accessService = new AccessService(encryptionService, shareService, ruleService, orgUnitApprovals, orgUnitGrants,
                applicationSchemaService,
                new JsonObject("""
                {
                 "admin": {
                    "rules": [{"source": "roles", "function": "EQUAL", "targets": ["admin"]}]
                 },
                 "createCodeAppRoles": ["admin"]
                }
                """));
        Map<ResourceDescriptor, Set<ResourceAccessType>> result = accessService.getOwnResourcesAccessForChainedSchemaRichApplication(Set.of(resource), context);

        assertTrue(result.isEmpty());
    }

    @Test
    public void testGetOwnResourcesAccessForChainedSchemaRichApplication_DeclaredDeployment() {
        Application application = mock(Application.class);
        when(application.hasApplicationTypeSchemaId()).thenReturn(true);
        when(context.getDeployment()).thenReturn(application);

        String initiatorBucket = "Users/user-sub-id/";
        ResourceDescriptor subAgent =
                new ResourceDescriptor(ResourceTypes.APPLICATION, "sub-agent__0.0.1", List.of(), "bucket", initiatorBucket, false);

        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        when(applicationSchemaService.getDeployments(application)).thenReturn(List.of(subAgent));

        try (MockedStatic<BucketBuilder> bucketBuilderMock = mockStatic(BucketBuilder.class)) {
            bucketBuilderMock.when(() -> BucketBuilder.buildInitiatorBucket(context)).thenReturn(initiatorBucket);

            Map<ResourceDescriptor, Set<ResourceAccessType>> result = accessService(applicationSchemaService)
                    .getOwnResourcesAccessForChainedSchemaRichApplication(Set.of(subAgent), context);

            assertEquals(ResourceAccessType.READ_ONLY, result.get(subAgent));
        }
    }

    @Test
    public void testGetOwnResourcesAccessForChainedSchemaRichApplication_DeclaredToolSet() {
        Application application = mock(Application.class);
        when(application.hasApplicationTypeSchemaId()).thenReturn(true);
        when(context.getDeployment()).thenReturn(application);

        String initiatorBucket = "Users/user-sub-id/";
        ResourceDescriptor toolSet =
                new ResourceDescriptor(ResourceTypes.TOOL_SET, "my-tool-set", List.of(), "bucket", initiatorBucket, false);

        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        when(applicationSchemaService.getDeployments(application)).thenReturn(List.of(toolSet));

        try (MockedStatic<BucketBuilder> bucketBuilderMock = mockStatic(BucketBuilder.class)) {
            bucketBuilderMock.when(() -> BucketBuilder.buildInitiatorBucket(context)).thenReturn(initiatorBucket);

            Map<ResourceDescriptor, Set<ResourceAccessType>> result = accessService(applicationSchemaService)
                    .getOwnResourcesAccessForChainedSchemaRichApplication(Set.of(toolSet), context);

            assertEquals(ResourceAccessType.READ_ONLY, result.get(toolSet));
        }
    }

    @Test
    public void testGetOwnResourcesAccessForChainedSchemaRichApplication_DeploymentNotDeclared() {
        Application application = mock(Application.class);
        when(application.hasApplicationTypeSchemaId()).thenReturn(true);
        when(context.getDeployment()).thenReturn(application);

        String initiatorBucket = "Users/user-sub-id/";
        ResourceDescriptor subAgent =
                new ResourceDescriptor(ResourceTypes.APPLICATION, "sub-agent__0.0.1", List.of(), "bucket", initiatorBucket, false);

        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        when(applicationSchemaService.getDeployments(application)).thenReturn(List.of());

        try (MockedStatic<BucketBuilder> bucketBuilderMock = mockStatic(BucketBuilder.class)) {
            bucketBuilderMock.when(() -> BucketBuilder.buildInitiatorBucket(context)).thenReturn(initiatorBucket);

            Map<ResourceDescriptor, Set<ResourceAccessType>> result = accessService(applicationSchemaService)
                    .getOwnResourcesAccessForChainedSchemaRichApplication(Set.of(subAgent), context);

            assertTrue(result.isEmpty());
        }
    }

    @Test
    public void testGetOwnResourcesAccessForChainedSchemaRichApplication_DeploymentFromAnotherBucket() {
        Application application = mock(Application.class);
        when(application.hasApplicationTypeSchemaId()).thenReturn(true);
        when(context.getDeployment()).thenReturn(application);

        ResourceDescriptor subAgent =
                new ResourceDescriptor(ResourceTypes.APPLICATION, "sub-agent__0.0.1", List.of(), "bucket", "Users/another-user/", false);

        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);

        try (MockedStatic<BucketBuilder> bucketBuilderMock = mockStatic(BucketBuilder.class)) {
            bucketBuilderMock.when(() -> BucketBuilder.buildInitiatorBucket(context)).thenReturn("Users/user-sub-id/");

            Map<ResourceDescriptor, Set<ResourceAccessType>> result = accessService(applicationSchemaService)
                    .getOwnResourcesAccessForChainedSchemaRichApplication(Set.of(subAgent), context);

            assertTrue(result.isEmpty());
        }
    }

    @Test
    public void testGetOwnResourcesAccessForChainedSchemaRichApplication_DeclaredPromptAndSkill() {
        Application application = mock(Application.class);
        when(application.hasApplicationTypeSchemaId()).thenReturn(true);
        when(context.getDeployment()).thenReturn(application);

        String initiatorBucket = "Users/user-sub-id/";
        ResourceDescriptor prompt = new ResourceDescriptor(ResourceTypes.PROMPT, "prompt", List.of(), "bucket", initiatorBucket, false);
        ResourceDescriptor skill = new ResourceDescriptor(ResourceTypes.SKILL, "skill", List.of(), "bucket", initiatorBucket, false);

        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        when(applicationSchemaService.getPrompts(application)).thenReturn(List.of(prompt));
        when(applicationSchemaService.getSkills(application)).thenReturn(List.of(skill));

        try (MockedStatic<BucketBuilder> bucketBuilderMock = mockStatic(BucketBuilder.class)) {
            bucketBuilderMock.when(() -> BucketBuilder.buildInitiatorBucket(context)).thenReturn(initiatorBucket);

            Map<ResourceDescriptor, Set<ResourceAccessType>> result = accessService(applicationSchemaService)
                    .getOwnResourcesAccessForChainedSchemaRichApplication(Set.of(prompt, skill), context);

            assertEquals(ResourceAccessType.READ_ONLY, result.get(prompt));
            assertEquals(ResourceAccessType.READ_ONLY, result.get(skill));
        }
    }

    @Test
    public void testGetOwnResourcesAccessForChainedSchemaRichApplication_PromptNotDeclared() {
        Application application = mock(Application.class);
        when(application.hasApplicationTypeSchemaId()).thenReturn(true);
        when(context.getDeployment()).thenReturn(application);

        String initiatorBucket = "Users/user-sub-id/";
        ResourceDescriptor prompt = new ResourceDescriptor(ResourceTypes.PROMPT, "prompt", List.of(), "bucket", initiatorBucket, false);

        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        when(applicationSchemaService.getPrompts(application)).thenReturn(List.of());

        try (MockedStatic<BucketBuilder> bucketBuilderMock = mockStatic(BucketBuilder.class)) {
            bucketBuilderMock.when(() -> BucketBuilder.buildInitiatorBucket(context)).thenReturn(initiatorBucket);

            Map<ResourceDescriptor, Set<ResourceAccessType>> result = accessService(applicationSchemaService)
                    .getOwnResourcesAccessForChainedSchemaRichApplication(Set.of(prompt), context);

            assertTrue(result.isEmpty());
        }
    }

    @Test
    public void testGetOwnResourcesAccessForChainedSchemaRichApplication_FilesAndDeploymentsTogether() {
        Application application = mock(Application.class);
        when(application.hasApplicationTypeSchemaId()).thenReturn(true);
        when(context.getDeployment()).thenReturn(application);

        String initiatorBucket = "Users/user-sub-id/";
        ResourceDescriptor file = new ResourceDescriptor(ResourceTypes.FILE, "file.json", List.of(), "bucket", initiatorBucket, false);
        ResourceDescriptor subAgent =
                new ResourceDescriptor(ResourceTypes.APPLICATION, "sub-agent__0.0.1", List.of(), "bucket", initiatorBucket, false);

        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        when(applicationSchemaService.getFiles(application)).thenReturn(List.of(file));
        when(applicationSchemaService.getDeployments(application)).thenReturn(List.of(subAgent));

        try (MockedStatic<BucketBuilder> bucketBuilderMock = mockStatic(BucketBuilder.class)) {
            bucketBuilderMock.when(() -> BucketBuilder.buildInitiatorBucket(context)).thenReturn(initiatorBucket);

            Map<ResourceDescriptor, Set<ResourceAccessType>> result = accessService(applicationSchemaService)
                    .getOwnResourcesAccessForChainedSchemaRichApplication(Set.of(file, subAgent), context);

            assertEquals(ResourceAccessType.READ_ONLY, result.get(file));
            assertEquals(ResourceAccessType.READ_ONLY, result.get(subAgent));
        }
    }

    private void chainedHop() {
        ApiKeyData chained = new ApiKeyData();
        chained.setPerRequestKey("prk");
        chained.setSourceDeployment("app1");
        lenient().when(context.getApiKeyData()).thenReturn(chained);
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        lenient().when(context.getSourceDeployment()).thenReturn("app1");
        lenient().when(context.getUserId()).thenReturn("user-sub");
    }

    private AccessService accessService(ApplicationSchemaService applicationSchemaService) {
        return new AccessService(encryptionService, shareService, ruleService, orgUnitApprovals, orgUnitGrants, applicationSchemaService,
                new JsonObject("""
                        {
                         "admin": {
                            "rules": [{"source": "roles", "function": "EQUAL", "targets": ["admin"]}]
                         },
                         "createCodeAppRoles": ["admin"]
                        }
                        """));
    }

    @Test
    public void testAdminReadingReviewCopyDoesNotAskOrgUnitApprovers() {
        ResourceDescriptor review = new ResourceDescriptor(ResourceTypes.FILE, "a.txt", List.of(), "bucket",
                "Users/alice/publications/7/", false);
        lenient().when(context.getUserRoles()).thenReturn(List.of("admin"));
        lenient().when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        lenient().when(context.getUserId()).thenReturn("admin");

        assertTrue(accessService(mock(ApplicationSchemaService.class)).hasReadAccess(review, context));
        verifyNoInteractions(orgUnitApprovals);
    }

    @Test
    public void testGetAdminAccess_WhenPublicResource() {
        ResourceDescriptor resource = new ResourceDescriptor(ResourceTypes.FILE, "file.json", List.of(), "bucket", "public/", false);
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        when(context.getUserRoles()).thenReturn(List.of("admin"));
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        AccessService accessService = new AccessService(encryptionService, shareService, ruleService, orgUnitApprovals, orgUnitGrants,
                applicationSchemaService,
                new JsonObject("""
                {
                 "admin": {
                    "rules": [{"source": "roles", "function": "EQUAL", "targets": ["admin"]}]
                 },
                 "createCodeAppRoles": ["admin"]
                }
                """));
        Map<ResourceDescriptor, Set<ResourceAccessType>> result = accessService.getAdminAccess(Set.of(resource), context);

        assertFalse(result.isEmpty());
        assertEquals(Map.of(resource, ResourceAccessType.ALL), result);
    }

    @Test
    public void testGetAdminAccess_WhenReviewResource() {
        String reviewLocation = "/Users/sub/publications/123/";
        ResourceDescriptor resource = new ResourceDescriptor(ResourceTypes.FILE, "file.json", List.of(), "bucket", reviewLocation, false);
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        when(context.getUserRoles()).thenReturn(List.of("admin"));
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        AccessService accessService = new AccessService(encryptionService, shareService, ruleService, orgUnitApprovals, orgUnitGrants,
                applicationSchemaService,
                new JsonObject("""
                {
                 "admin": {
                    "rules": [{"source": "roles", "function": "EQUAL", "targets": ["admin"]}]
                 },
                 "createCodeAppRoles": ["admin"]
                }
                """));
        Map<ResourceDescriptor, Set<ResourceAccessType>> result = accessService.getAdminAccess(Set.of(resource), context);

        assertFalse(result.isEmpty());
        assertEquals(Map.of(resource, ResourceAccessType.ALL), result);
    }

    @Test
    public void testGetAdminAccess_WhenPrivateResource() {
        ResourceDescriptor resource = new ResourceDescriptor(ResourceTypes.FILE, "file.json", List.of(), "bucket", "/Users/sub", false);
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        ExtractedClaims extractedClaims = new ExtractedClaims("sub", List.of("admin"), "hash",
                ProxyUtil.MAPPER.createObjectNode(), null, "userName", null);
        when(context.getExtractedClaims()).thenReturn(extractedClaims);
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        AccessService accessService = new AccessService(encryptionService, shareService, ruleService, orgUnitApprovals, orgUnitGrants,
                applicationSchemaService,
                new JsonObject("""
                {
                 "admin": {
                    "rules": [{"source": "roles", "function": "EQUAL", "targets": ["admin"]}]
                 },
                 "createCodeAppRoles": ["admin"]
                }
                """));
        Map<ResourceDescriptor, Set<ResourceAccessType>> result = accessService.getAdminAccess(Set.of(resource), context);

        assertTrue(result.isEmpty());
    }

    private AccessService adminRulesAccessService() {
        return new AccessService(encryptionService, shareService, ruleService, orgUnitApprovals, orgUnitGrants,
                mock(ApplicationSchemaService.class),
                new JsonObject("""
                {
                 "admin": {
                    "rules": [{"source": "roles", "function": "EQUAL", "targets": ["admin"]}]
                 },
                 "createCodeAppRoles": ["admin"]
                }
                """));
    }

    @Test
    public void testServiceAccountAdminAccess_ReadAndWriteOnServiceAccountBuckets() {
        ResourceDescriptor file = new ResourceDescriptor(ResourceTypes.FILE, "a.txt", List.of(), "sa-3f2c9e1a-0000-4000-8000-000000000001",
                "ServiceAccounts/sa-3f2c9e1a-0000-4000-8000-000000000001/", false);
        ResourceDescriptor user = new ResourceDescriptor(ResourceTypes.FILE, "a.txt", List.of(), "bucket", "Users/sub/", false);
        ResourceDescriptor application = new ResourceDescriptor(ResourceTypes.FILE, "a.txt", List.of(), "bucket", "Keys/app/", false);
        ResourceDescriptor pub = new ResourceDescriptor(ResourceTypes.FILE, "a.txt", List.of(), "public", "public/", false);
        when(context.getUserRoles()).thenReturn(List.of("admin"));
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);

        Map<ResourceDescriptor, Set<ResourceAccessType>> result =
                adminRulesAccessService().getServiceAccountAdminAccess(Set.of(file, user, application, pub), context);

        assertEquals(Map.of(file, Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE)), result);
        assertFalse(result.get(file).contains(ResourceAccessType.SHARE));
    }

    @Test
    public void testServiceAccountAdminAccess_NothingForNonAdmin() {
        ResourceDescriptor file = new ResourceDescriptor(ResourceTypes.FILE, "a.txt", List.of(), "sa-3f2c9e1a-0000-4000-8000-000000000001",
                "ServiceAccounts/sa-3f2c9e1a-0000-4000-8000-000000000001/", false);
        when(context.getUserRoles()).thenReturn(List.of("user"));
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);

        assertTrue(adminRulesAccessService().getServiceAccountAdminAccess(Set.of(file), context).isEmpty());
    }

    @Test
    public void testServiceAccountAdminAccess_AdminRulesNotMatchedWithoutServiceAccountBucket() {
        ResourceDescriptor user = new ResourceDescriptor(ResourceTypes.FILE, "a.txt", List.of(), "bucket", "Users/sub/", false);

        assertTrue(adminRulesAccessService().getServiceAccountAdminAccess(Set.of(user), context).isEmpty());
        verifyNoInteractions(context);
    }

    @Test
    public void testServiceAccountAdminAccess_NothingForPerRequestKey() {
        ResourceDescriptor file = new ResourceDescriptor(ResourceTypes.FILE, "a.txt", List.of(), "sa-3f2c9e1a-0000-4000-8000-000000000001",
                "ServiceAccounts/sa-3f2c9e1a-0000-4000-8000-000000000001/", false);
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("per-request");
        lenient().when(context.getUserRoles()).thenReturn(List.of("admin"));
        when(context.getApiKeyData()).thenReturn(apiKeyData);
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);

        assertTrue(adminRulesAccessService().getServiceAccountAdminAccess(Set.of(file), context).isEmpty());
    }

    @Test
    public void testServiceAccountAdminAccess_IsPartOfTheLookup() {
        ResourceDescriptor file = new ResourceDescriptor(ResourceTypes.FILE, "a.txt", List.of(), "sa-3f2c9e1a-0000-4000-8000-000000000001",
                "ServiceAccounts/sa-3f2c9e1a-0000-4000-8000-000000000001/", false);
        when(context.getUserRoles()).thenReturn(List.of("admin"));
        lenient().when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        lenient().when(context.getUserId()).thenReturn("admin");

        AccessService accessService = adminRulesAccessService();

        assertTrue(accessService.hasReadAccess(file, context));
        assertTrue(accessService.hasWriteAccess(file, context));
        assertEquals(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE),
                accessService.lookupPermissions(file, context, ResourceAccessType.ALL));
    }

    @Test
    public void testGetAdminAccess_WhenSourceFolderOfCodeApp() {
        ResourceDescriptor resource = new ResourceDescriptor(ResourceTypes.FILE, "app.py", List.of(), "bucket", "public/deployments/123/", false);
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        when(context.getUserRoles()).thenReturn(List.of("admin"));
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        AccessService accessService = new AccessService(encryptionService, shareService, ruleService, orgUnitApprovals, orgUnitGrants,
                applicationSchemaService,
                new JsonObject("""
                {
                 "admin": {
                    "rules": [{"source": "roles", "function": "EQUAL", "targets": ["admin"]}]
                 },
                 "createCodeAppRoles": ["admin"]
                }
                """));
        Map<ResourceDescriptor, Set<ResourceAccessType>> result = accessService.getAdminAccess(Set.of(resource), context);

        assertFalse(result.isEmpty());
        assertEquals(Map.of(resource, ResourceAccessType.ALL), result);
    }

    @Test
    public void testHasExplicitAdminAccess_EmptyRulesDenies() {
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        AccessService accessService = new AccessService(encryptionService, shareService, ruleService, orgUnitApprovals, orgUnitGrants,
                applicationSchemaService,
                new JsonObject("""
                {
                 "admin": {"rules": []}
                }
                """));

        assertFalse(accessService.hasExplicitAdminAccess(context));
    }

    @Test
    public void testHasExplicitAdminAccess_ConfiguredAndMatching() {
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        when(context.getUserRoles()).thenReturn(List.of("admin"));
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        AccessService accessService = new AccessService(encryptionService, shareService, ruleService, orgUnitApprovals, orgUnitGrants,
                applicationSchemaService,
                new JsonObject("""
                {
                 "admin": {"rules": [{"source": "roles", "function": "EQUAL", "targets": ["admin"]}]}
                }
                """));

        assertTrue(accessService.hasExplicitAdminAccess(context));
    }

    @Test
    public void testHasExplicitAdminAccess_ConfiguredAndNonMatching() {
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        when(context.getUserRoles()).thenReturn(List.of("user"));
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        AccessService accessService = new AccessService(encryptionService, shareService, ruleService, orgUnitApprovals, orgUnitGrants,
                applicationSchemaService,
                new JsonObject("""
                {
                 "admin": {"rules": [{"source": "roles", "function": "EQUAL", "targets": ["admin"]}]}
                }
                """));

        assertFalse(accessService.hasExplicitAdminAccess(context));
    }

    @Test
    public void testHasExplicitAdminAccess_MissingAdminBlockDoesNotThrow() {
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        AccessService missingAdmin = new AccessService(encryptionService, shareService, ruleService, orgUnitApprovals, orgUnitGrants,
                applicationSchemaService, new JsonObject("{}"));
        AccessService missingRules = new AccessService(encryptionService, shareService, ruleService, orgUnitApprovals, orgUnitGrants,
                applicationSchemaService, new JsonObject("{\"admin\": {}}"));

        assertFalse(missingAdmin.hasExplicitAdminAccess(context));
        assertFalse(missingRules.hasExplicitAdminAccess(context));
    }

    @Test
    public void testGetGlobalReaderAccess_PrivateResource() {
        ResourceDescriptor resource = new ResourceDescriptor(ResourceTypes.FILE, "file.json", List.of(), "bucket", "Users/user/", false);
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        when(context.getUserRoles()).thenReturn(List.of("global-reader"));
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        AccessService accessService = new AccessService(encryptionService, shareService, ruleService, orgUnitApprovals, orgUnitGrants,
                applicationSchemaService,
                new JsonObject("""
                {
                 "admin": {
                    "rules": [{"source": "roles", "function": "EQUAL", "targets": ["admin"]}]
                 },
                 "globalReader": {
                    "rules": [{"source": "roles", "function": "EQUAL", "targets": ["global-reader"]}]
                 }
                }
                """));

        Map<ResourceDescriptor, Set<ResourceAccessType>> result = accessService.getGlobalReaderAccess(Set.of(resource), context);

        assertFalse(result.isEmpty());
        assertEquals(Map.of(resource, ResourceAccessType.READ_ONLY), result);
    }

    @Test
    public void testGetGlobalReaderAccess_NoRole() {
        ResourceDescriptor resource = new ResourceDescriptor(ResourceTypes.FILE, "file.json", List.of(), "bucket", "Users/user/", false);
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        when(context.getUserRoles()).thenReturn(List.of("regular-user"));
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        AccessService accessService = new AccessService(encryptionService, shareService, ruleService, orgUnitApprovals, orgUnitGrants,
                applicationSchemaService,
                new JsonObject("""
                {
                 "admin": {
                    "rules": [{"source": "roles", "function": "EQUAL", "targets": ["admin"]}]
                 },
                 "globalReader": {
                    "rules": [{"source": "roles", "function": "EQUAL", "targets": ["global-reader"]}]
                 }
                }
                """));

        Map<ResourceDescriptor, Set<ResourceAccessType>> result = accessService.getGlobalReaderAccess(Set.of(resource), context);

        assertTrue(result.isEmpty());
    }

    @Test
    public void testGetGlobalReaderAccess_ApplicationContextExcludedFromAdminAndGlobalReader() {
        ResourceDescriptor resource = new ResourceDescriptor(ResourceTypes.FILE, "file.json", List.of(), "bucket", "Users/user/", false);
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("per-request-key");
        when(context.getApiKeyData()).thenReturn(apiKeyData);
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        when(context.getUserRoles()).thenReturn(List.of("admin", "global-reader"));
        AccessService accessService = new AccessService(encryptionService, shareService, ruleService, orgUnitApprovals, orgUnitGrants,
                applicationSchemaService,
                new JsonObject("""
                {
                 "admin": {
                    "rules": [{"source": "roles", "function": "EQUAL", "targets": ["admin"]}]
                 },
                 "globalReader": {
                    "rules": [{"source": "roles", "function": "EQUAL", "targets": ["global-reader"]}]
                 }
                }
                """));

        Map<ResourceDescriptor, Set<ResourceAccessType>> result = accessService.getGlobalReaderAccess(Set.of(resource), context);

        assertTrue(result.isEmpty());
        assertFalse(accessService.hasAdminAccess(context));
        assertFalse(accessService.hasGlobalReaderAccess(context));

        apiKeyData.setPerRequestKey(null);
        assertTrue(accessService.hasAdminAccess(context), "the same roles without a per-request key");
        assertTrue(accessService.hasGlobalReaderAccess(context));
    }

    @Test
    public void testGetGlobalReaderAccess_MissingConfigReturnsEmpty() {
        ResourceDescriptor resource = new ResourceDescriptor(ResourceTypes.FILE, "file.json", List.of(), "bucket", "Users/user/", false);
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        AccessService accessService = new AccessService(encryptionService, shareService, ruleService, orgUnitApprovals, orgUnitGrants,
                applicationSchemaService,
                new JsonObject("""
                {
                 "admin": {
                    "rules": [{"source": "roles", "function": "EQUAL", "targets": ["admin"]}]
                 }
                }
                """));

        Map<ResourceDescriptor, Set<ResourceAccessType>> result = accessService.getGlobalReaderAccess(Set.of(resource), context);

        assertTrue(result.isEmpty());
    }

    @Test
    public void testApplicationOfAdminReadsUnitContentOnlyWithAdminRulesConfigured() {
        ResourceDescriptor unitFile = new ResourceDescriptor(ResourceTypes.FILE, "a.txt", List.of("Acme"), "public", "public/", false);
        applicationOfAdminInUnits(unitFile);

        assertFalse(emptyAdminRules().hasReadAccess(unitFile, context), "an empty admin rule set makes no one's application read every unit");
        assertTrue(accessService(mock(ApplicationSchemaService.class)).hasReadAccess(unitFile, context));
    }

    @Test
    public void testApplicationOfAdminListsUnitFolderRulesOnlyWithAdminRulesConfigured() {
        ResourceDescriptor unitFolder = new ResourceDescriptor(ResourceTypes.FILE, null, List.of("Acme"), "public", "public/", true);
        applicationOfAdminInUnits(unitFolder);

        assertFalse(emptyAdminRules().hasReadAccessBesidesRolesBelow(unitFolder, context));
        assertTrue(accessService(mock(ApplicationSchemaService.class)).hasReadAccessBesidesRolesBelow(unitFolder, context));
    }

    @Test
    public void testApplicationOfAdminPassesOnUnitFolderOnlyWithAdminRulesConfigured() {
        ResourceDescriptor unitFolder = new ResourceDescriptor(ResourceTypes.FILE, null, List.of("Acme"), "public", "public/", true);
        applicationOfAdminInUnits(unitFolder);

        assertFalse(emptyAdminRules().hasReadAccessToEverythingUnder(unitFolder, context));
        assertTrue(accessService(mock(ApplicationSchemaService.class)).hasReadAccessToEverythingUnder(unitFolder, context));
    }

    @Test
    public void testApplicationOfAdminListsUnitItemsOnlyWithAdminRulesConfigured() {
        ResourceDescriptor unitFolder = new ResourceDescriptor(ResourceTypes.FILE, null, List.of("Acme"), "public", "public/", true);
        ResourceDescriptor unitFile = new ResourceDescriptor(ResourceTypes.FILE, "a.txt", List.of("Acme"), "public", "public/", false);
        applicationOfAdminInUnits(unitFolder, unitFile);

        assertEquals(List.of(), listed(emptyAdminRules(), unitFolder, unitFile), "an empty admin rule set lists no unit item to an application");
        assertEquals(List.of(unitFile.getUrl()), listed(accessService(mock(ApplicationSchemaService.class)), unitFolder, unitFile));
    }

    private List<String> listed(AccessService accessService, ResourceDescriptor folder, ResourceDescriptor item) {
        ResourceFolderMetadata metadata = new ResourceFolderMetadata(folder);
        metadata.setItems(List.of(new ResourceItemMetadata(item)));
        accessService.filterForbidden(context, folder, metadata);
        return metadata.getItems().stream().map(MetadataBase::getUrl).toList();
    }

    /** A chained hop of an admin's application; units own every resource given and nothing else. */
    private void applicationOfAdminInUnits(ResourceDescriptor... inUnits) {
        chainedHop();
        lenient().when(context.getUserRoles()).thenReturn(List.of("admin"));
        lenient().when(orgUnitGrants.isEnabled()).thenReturn(true);
        Set<ResourceDescriptor> owned = Set.of(inUnits);
        lenient().when(orgUnitGrants.outsideUnits(any())).thenAnswer(invocation -> {
            Set<ResourceDescriptor> outside = new HashSet<>(invocation.<Set<ResourceDescriptor>>getArgument(0));
            outside.removeAll(owned);
            return outside;
        });
        lenient().when(orgUnitGrants.insideUnits(any())).thenAnswer(invocation -> {
            Set<ResourceDescriptor> inside = new HashSet<>(invocation.<Set<ResourceDescriptor>>getArgument(0));
            inside.retainAll(owned);
            return inside;
        });
    }

    private AccessService emptyAdminRules() {
        return new AccessService(encryptionService, shareService, ruleService, orgUnitApprovals, orgUnitGrants,
                mock(ApplicationSchemaService.class), new JsonObject("{\"admin\": {\"rules\": []}}"));
    }

    @Test
    public void testLookupPermissions_NoSharedAccessWithoutUserOrProject() {
        chainedHop();
        when(context.getUserId()).thenReturn(null);
        when(context.getProject()).thenReturn(null);
        context.getApiKeyData().setPendingStar(true);
        ResourceDescriptor resource = new ResourceDescriptor(ResourceTypes.FILE, "report.json", List.of(), "bucket", "Users/alice/", false);

        assertEquals(Map.of(resource, Set.of()),
                accessService(mock(ApplicationSchemaService.class)).lookupPermissions(Set.of(resource), context));
        verifyNoInteractions(encryptionService, shareService);
    }

    @Test
    public void testLookupPermissions_GrantsWhatIsSharedWithTheUser() {
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        when(context.isOriginalRequest()).thenReturn(true);
        when(context.getUserId()).thenReturn("user-sub");
        ResourceDescriptor resource = new ResourceDescriptor(ResourceTypes.FILE, "report.json", List.of(), "bucket", "Users/alice/", false);
        Set<ResourceDescriptor> resources = Set.of(resource);
        Set<ResourceAccessType> permissions = Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE);
        when(encryptionService.encrypt("Users/user-sub/")).thenReturn("encrypted-user-bucket");
        when(shareService.getPermissions("encrypted-user-bucket", "Users/user-sub/", resources))
                .thenReturn(Map.of(resource, permissions));

        assertEquals(Map.of(resource, permissions),
                accessService(mock(ApplicationSchemaService.class)).lookupPermissions(resources, context));
        verify(encryptionService).encrypt("Users/user-sub/");
        verify(shareService).getPermissions("encrypted-user-bucket", "Users/user-sub/", resources);
    }

    @Test
    public void testLookupPermissions_GrantsWhatIsSharedWithTheProject() {
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        when(context.isOriginalRequest()).thenReturn(true);
        when(context.getUserId()).thenReturn(null);
        when(context.getProject()).thenReturn("project");
        ResourceDescriptor resource = new ResourceDescriptor(ResourceTypes.FILE, "report.json", List.of(), "bucket", "Users/alice/", false);
        Set<ResourceDescriptor> resources = Set.of(resource);
        when(encryptionService.encrypt("Keys/project/")).thenReturn("encrypted-project-bucket");
        when(shareService.getPermissions("encrypted-project-bucket", "Keys/project/", resources))
                .thenReturn(Map.of(resource, ResourceAccessType.READ_ONLY));

        assertEquals(Map.of(resource, ResourceAccessType.READ_ONLY),
                accessService(mock(ApplicationSchemaService.class)).lookupPermissions(resources, context));
        verify(encryptionService).encrypt("Keys/project/");
        verify(shareService).getPermissions("encrypted-project-bucket", "Keys/project/", resources);
    }

    // ---- lookupInitiatorPermissions ----

    @Test
    public void testLookupInitiatorPermissions_ResolvesOwnBucketAtAnyChainDepth() {
        // on a chained hop the human's own bucket grants ALL
        ResourceDescriptor resource = new ResourceDescriptor(ResourceTypes.FILE, "file.json", List.of(), "bucket", "Users/user-sub/", false);
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        chainedHop();
        AccessService accessService = accessService(applicationSchemaService);

        assertEquals(ResourceAccessType.ALL, accessService.lookupInitiatorPermissions(Set.of(resource), context).get(resource));
        // control: the general chain asks for the key holder's sandbox and finds nothing here
        assertTrue(accessService.lookupPermissions(Set.of(resource), context).get(resource).isEmpty());
    }

    @Test
    public void testLookupInitiatorPermissions_ExcludesTheCallingAppsOwnSandbox() {
        // on a chained hop the calling app's own sandbox (Keys/app1/) is not the human's bucket
        ResourceDescriptor resource = new ResourceDescriptor(ResourceTypes.FILE, "file.json", List.of(), "bucket", "Keys/app1/", false);
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        chainedHop();
        AccessService accessService = accessService(applicationSchemaService);

        assertTrue(accessService.lookupInitiatorPermissions(Set.of(resource), context).get(resource).isEmpty());
        // control: in the general chain the key holder owns its sandbox
        assertEquals(ResourceAccessType.ALL, accessService.lookupPermissions(Set.of(resource), context).get(resource));
    }

    @Test
    public void testLookupInitiatorPermissions_ExcludesTheCallingKeysOwnGrants() {
        // grants held by the calling key (per-request, attached file, attached folder) must not satisfy the reach check
        ResourceDescriptor perRequest = new ResourceDescriptor(ResourceTypes.FILE, "secret.json", List.of(), "bucket", "Users/other-user/", false);
        ResourceDescriptor attachedFile = new ResourceDescriptor(ResourceTypes.FILE, "attached.json", List.of(), "bucket", "Users/other-user/", false);
        ResourceDescriptor inAttachedFolder = new ResourceDescriptor(ResourceTypes.FILE, "inside.json", List.of("shared-folder"), "bucket", "Users/other-user/", false);
        Set<ResourceDescriptor> resources = Set.of(perRequest, attachedFile, inAttachedFolder);
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("prk");
        apiKeyData.setSourceDeployment("app1");
        apiKeyData.getPerRequestSharedResources().put(perRequest.getUrl(),
                new PerRequestSharedData(new HashSet<>(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE))));
        apiKeyData.getAttachedFiles().put(attachedFile.getUrl(), new AutoSharedData(ResourceAccessType.READ_ONLY));
        apiKeyData.getAttachedFolders().put("files/bucket/shared-folder/", new AutoSharedData(ResourceAccessType.READ_ONLY));
        lenient().when(context.getApiKeyData()).thenReturn(apiKeyData);
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        when(context.getUserId()).thenReturn("user-sub");
        AccessService accessService = accessService(applicationSchemaService);

        Map<ResourceDescriptor, Set<ResourceAccessType>> generalChain = accessService.lookupPermissions(resources, context);
        Map<ResourceDescriptor, Set<ResourceAccessType>> initiator =
                accessService.lookupInitiatorPermissions(resources, context);

        for (ResourceDescriptor resource : resources) {
            assertFalse(generalChain.get(resource).isEmpty(), () -> "the general chain must see the key's grant on " + resource.getUrl());
            assertTrue(initiator.get(resource).isEmpty(), () -> "no key-held grant may count for " + resource.getUrl());
        }
    }

    @Test
    public void testLookupInitiatorPermissions_GrantsWhatIsSharedWithTheUser() {
        // on a chained hop a resource shared with the human resolves with the shared rights (asked for the human's bucket)
        ResourceDescriptor resource = new ResourceDescriptor(ResourceTypes.FILE, "report.json", List.of(), "bucket", "Users/alice/", false);
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        chainedHop();
        when(shareService.getPermissions(any(), eq("Users/user-sub/"), any()))
                .thenReturn(Map.of(resource, Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE)));
        AccessService accessService = accessService(applicationSchemaService);

        assertEquals(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE),
                accessService.lookupInitiatorPermissions(Set.of(resource), context).get(resource));
    }

    @Test
    public void testLookupInitiatorPermissions_GrantsOnlyReadOnPublicResources() {
        // public resources allowed by the rules resolve READ only; others nothing — a WRITE dependency on public never grants
        ResourceDescriptor allowed = new ResourceDescriptor(ResourceTypes.FILE, "doc.json", List.of("open"), "public", "public/", false);
        ResourceDescriptor restricted = new ResourceDescriptor(ResourceTypes.FILE, "doc.json", List.of("finance"), "public", "public/", false);
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        chainedHop();
        when(ruleService.getAllowedPublicResources(eq(context), any())).thenReturn(Set.of(allowed));
        AccessService accessService = accessService(applicationSchemaService);

        Map<ResourceDescriptor, Set<ResourceAccessType>> result =
                accessService.lookupInitiatorPermissions(Set.of(allowed, restricted), context);

        assertEquals(ResourceAccessType.READ_ONLY, result.get(allowed));
        assertTrue(result.get(restricted).isEmpty());
    }

    @Test
    public void testLookupPermissions_PerRequestGrantsUnionAcrossCoveringEntries() {
        // rights from every covering entry count, not only the first one the map yields
        ResourceDescriptor inNestedFolder = new ResourceDescriptor(ResourceTypes.FILE, "r.json", List.of("docs", "out"), "bucket", "Users/other-user/", false);
        ResourceDescriptor exactAndFolder = new ResourceDescriptor(ResourceTypes.FILE, "x.json", List.of("docs"), "bucket", "Users/other-user/", false);
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("prk");
        apiKeyData.setSourceDeployment("app1");
        apiKeyData.getPerRequestSharedResources().put("files/bucket/docs/", new PerRequestSharedData(new HashSet<>(Set.of(ResourceAccessType.READ))));
        apiKeyData.getPerRequestSharedResources().put("files/bucket/docs/out/", new PerRequestSharedData(new HashSet<>(Set.of(ResourceAccessType.WRITE))));
        apiKeyData.getPerRequestSharedResources().put(exactAndFolder.getUrl(), new PerRequestSharedData(new HashSet<>(Set.of(ResourceAccessType.WRITE))));
        lenient().when(context.getApiKeyData()).thenReturn(apiKeyData);
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        lenient().when(context.getSourceDeployment()).thenReturn("app1");
        when(context.getUserId()).thenReturn("user-sub");
        AccessService accessService = accessService(applicationSchemaService);

        Map<ResourceDescriptor, Set<ResourceAccessType>> result = accessService.lookupPermissions(Set.of(inNestedFolder, exactAndFolder), context);

        assertEquals(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE), result.get(inNestedFolder));
        assertEquals(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE), result.get(exactAndFolder));
    }

    @Test
    public void testLookupPermissions_AliasTargetPassReadsTheResourceTarget() {
        // the grant is on the path-encoded url, which must match the descriptor's url
        ResourceDescriptor target = new ResourceDescriptor(ResourceTypes.APPLICATION, "my app", List.of(), "bucket", "Users/other-user/", false);
        ResourceDescriptor sibling = new ResourceDescriptor(ResourceTypes.APPLICATION, "other", List.of(), "bucket", "Users/other-user/", false);
        targetPass("res-alias", "applications/bucket/my%20app");
        AccessService accessService = accessService(mock(ApplicationSchemaService.class));

        Map<ResourceDescriptor, Set<ResourceAccessType>> result = accessService.lookupPermissions(Set.of(target, sibling), context);

        assertEquals(ResourceAccessType.READ_ONLY, result.get(target));
        assertTrue(result.get(sibling).isEmpty(), "the grant covers the target only");
    }

    /**
     * Makes {@link #context} the target pass of an alias call: its key is the one the alias pass {@code aliasName}
     * mints for a target at {@code targetUrl}.
     */
    private void targetPass(String aliasName, String targetUrl) {
        Deployment pass = mock(Deployment.class, withSettings().extraInterfaces(AliasPass.class));
        when(pass.getName()).thenReturn(aliasName);
        when(((AliasPass) pass).getTargetDependencies()).thenReturn(List.of(new ResourceDependency()
                .setTarget(new ResourceDependency.Target().setUrl(targetUrl)).setAccess(ResourceAccessType.READ_ONLY)));
        Alias alias = new Alias();
        alias.setName(aliasName);
        when(((AliasPass) pass).getAlias()).thenReturn(alias);
        ApiKeyData caller = new ApiKeyData();
        caller.setPerRequestKey("prk");
        caller.setExecutionPath(List.of("caller"));
        caller.setHttpHeaders(Map.of("X-CONVERSATION-ID", "conversation"));
        ProxyContext aliasContext = mock(ProxyContext.class);
        when(aliasContext.getApiKeyData()).thenReturn(caller);
        when(aliasContext.getDeployment()).thenReturn(pass);
        ApiKeyData targetKey = new ApiKeyData();
        ApiKeyData.initFromContext(targetKey, aliasContext);
        targetKey.setPerRequestKey("target-prk");

        lenient().when(context.getApiKeyData()).thenReturn(targetKey);
        lenient().when(context.getSourceDeployment()).thenReturn(aliasName);
        when(context.getUserId()).thenReturn("user-sub");
    }

    @Test
    public void testLookupPermissions_UnaffectedByTheNewRuleList() {
        // the general chain still grants own-bucket access via buildUserBucket
        ResourceDescriptor resource = new ResourceDescriptor(ResourceTypes.FILE, "file.json", List.of(), "bucket", "Users/user-sub/", false);
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        when(context.getUserId()).thenReturn("user-sub");
        AccessService accessService = accessService(applicationSchemaService);

        Map<ResourceDescriptor, Set<ResourceAccessType>> result =
                accessService.lookupPermissions(Set.of(resource), context);

        assertEquals(ResourceAccessType.ALL, result.get(resource));
    }

    @Test
    public void testLookupInitiatorPermissions_AdminRightsCountAsReadOnly() {
        // an admin gets ALL on a public resource in the general chain, only READ here, also where the rules hide it
        ResourceDescriptor resource = new ResourceDescriptor(ResourceTypes.FILE, "doc.json", List.of("policies"), "public", "public/", false);
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        lenient().when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        lenient().when(context.getUserId()).thenReturn("admin-sub");
        lenient().when(context.getUserRoles()).thenReturn(List.of("admin"));
        AccessService accessService = accessService(applicationSchemaService);

        assertEquals(ResourceAccessType.ALL, accessService.lookupPermissions(Set.of(resource), context).get(resource));
        assertEquals(ResourceAccessType.READ_ONLY,
                accessService.lookupInitiatorPermissions(Set.of(resource), context).get(resource));
    }

    @Test
    public void testLookupInitiatorPermissions_AdminRightsCountAtAnyHop() {
        // the admin rights come from the initiator's claims in the key, which the isOriginalRequest gate would refuse
        ResourceDescriptor resource = new ResourceDescriptor(ResourceTypes.FILE, "doc.json", List.of("policies"), "public", "public/", false);
        chainedHop();
        lenient().when(context.getUserRoles()).thenReturn(List.of("admin"));
        AccessService accessService = accessService(mock(ApplicationSchemaService.class));

        assertEquals(ResourceAccessType.READ_ONLY, accessService.lookupInitiatorPermissions(Set.of(resource), context).get(resource));
        assertTrue(accessService.lookupPermissions(Set.of(resource), context).get(resource).isEmpty(),
                "the general chain of a per-request key holds no admin rights");
    }

    @Test
    public void testLookupInitiatorPermissions_EmptyAdminRulesGrantNothing() {
        // an empty rule list matches everyone in hasAdminAccess; for the reach it makes no one an admin
        ResourceDescriptor resource = new ResourceDescriptor(ResourceTypes.FILE, "doc.json", List.of("policies"), "public", "public/", false);
        chainedHop();
        AccessService accessService = new AccessService(encryptionService, shareService, ruleService, orgUnitApprovals, orgUnitGrants,
                mock(ApplicationSchemaService.class), new JsonObject("{\"admin\": {\"rules\": []}}"));

        assertTrue(accessService.lookupInitiatorPermissions(Set.of(resource), context).get(resource).isEmpty());
    }

    @Test
    public void testLookupInitiatorPermissions_AdminReadsFolderSpanningUnits() {
        // admin READ covers a folder that spans units the admin holds no role in
        ResourceDescriptor folder = new ResourceDescriptor(ResourceTypes.FILE, null, List.of(), "public", "public/", true);
        chainedHop();
        lenient().when(context.getUserRoles()).thenReturn(List.of("admin"));
        lenient().when(orgUnitGrants.accessInEveryUnitUnder(context, folder)).thenReturn(Set.of());
        AccessService accessService = accessService(mock(ApplicationSchemaService.class));

        assertEquals(ResourceAccessType.READ_ONLY, accessService.lookupInitiatorPermissions(Set.of(folder), context).get(folder));

        when(context.getUserRoles()).thenReturn(List.of("user"));
        when(ruleService.getAllowedPublicResources(eq(context), any())).thenReturn(Set.of(folder));
        assertTrue(accessService.lookupInitiatorPermissions(Set.of(folder), context).get(folder).isEmpty(),
                "a non-admin still needs read in every unit the folder spans");
    }

    @Test
    public void testLookupInitiatorPermissions_FolderSpanningUnitsKeepsTheRightsOfEveryUnit() {
        // write in the unit owning the folder, read only in a unit below it: a write grant on the folder would reach that
        // unit too, so only read is kept; an admin's own rights add read, never write
        ResourceDescriptor folder = new ResourceDescriptor(ResourceTypes.FILE, null, List.of("Acme"), "public", "public/", true);
        chainedHop();
        when(orgUnitGrants.isEnabled()).thenReturn(true);
        when(orgUnitGrants.initiatorAccess(eq(context), any())).thenReturn(Map.of(folder, ResourceAccessType.ALL));
        when(orgUnitGrants.accessInEveryUnitUnder(context, folder)).thenReturn(ResourceAccessType.READ_ONLY);
        AccessService accessService = accessService(mock(ApplicationSchemaService.class));

        assertEquals(ResourceAccessType.READ_ONLY, accessService.lookupInitiatorPermissions(Set.of(folder), context).get(folder));

        when(orgUnitGrants.accessInEveryUnitUnder(context, folder)).thenReturn(Set.of());
        lenient().when(context.getUserRoles()).thenReturn(List.of("admin"));
        assertEquals(ResourceAccessType.READ_ONLY, accessService.lookupInitiatorPermissions(Set.of(folder), context).get(folder));
    }

    @Test
    public void testLookupInitiatorPermissions_UnitRolesCountWithWrites() {
        // an application's own unit access is read only; the initiator's reach keeps the role's writes
        ResourceDescriptor resource = new ResourceDescriptor(ResourceTypes.FILE, "b.txt", List.of("Acme"), "public", "public/", false);
        chainedHop();
        when(orgUnitGrants.isEnabled()).thenReturn(true);
        when(orgUnitGrants.initiatorAccess(eq(context), any())).thenReturn(Map.of(resource, ResourceAccessType.ALL));
        AccessService accessService = accessService(mock(ApplicationSchemaService.class));

        assertEquals(ResourceAccessType.ALL, accessService.lookupInitiatorPermissions(Set.of(resource), context).get(resource));
    }

    @Test
    public void testLookupInitiatorPermissions_ReadsOwnReviewCopies() {
        // the initiator's own publication under review counts, as in the general chain
        ResourceDescriptor resource = new ResourceDescriptor(ResourceTypes.FILE, "draft.json", List.of(), "bucket", "Users/user-sub/publications/pub1/", false);
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        chainedHop();
        AccessService accessService = accessService(applicationSchemaService);

        assertEquals(ResourceAccessType.READ_ONLY, accessService.lookupPermissions(Set.of(resource), context).get(resource));
        assertEquals(ResourceAccessType.READ_ONLY, accessService.lookupInitiatorPermissions(Set.of(resource), context).get(resource));
    }

    @Test
    public void testLookupInitiatorPermissions_ReadsReviewCopiesTheUnitRolesReview() {
        ResourceDescriptor resource = new ResourceDescriptor(ResourceTypes.FILE, "draft.json", List.of(), "bucket", "Users/alice/publications/pub1/", false);
        chainedHop();
        when(orgUnitApprovals.initiatorMayReadReviewCopy(context, resource)).thenReturn(true);
        AccessService accessService = accessService(mock(ApplicationSchemaService.class));

        assertEquals(ResourceAccessType.READ_ONLY, accessService.lookupInitiatorPermissions(Set.of(resource), context).get(resource));
    }

    @Test
    public void testLookupInitiatorPermissions_ExcludesTheCallingAppsSelfAccess() {
        // on a chained hop the calling app may read its own definition; that must not count as the human's reach
        ResourceDescriptor resource = new ResourceDescriptor(ResourceTypes.APPLICATION, "app1", List.of(), "bucket", "Users/other-user/", false);
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        chainedHop();
        lenient().when(context.getDecodedSourceDeployment()).thenReturn(resource.getDecodedUrl());
        AccessService accessService = accessService(applicationSchemaService);

        assertEquals(ResourceAccessType.READ_ONLY, accessService.lookupPermissions(Set.of(resource), context).get(resource));
        assertTrue(accessService.lookupInitiatorPermissions(Set.of(resource), context).get(resource).isEmpty());
    }

    @Test
    public void testLookupInitiatorPermissions_GlobalReaderStandingDoesNotCount() {
        // deliberate narrowing: a global reader may READ another user's bucket in the general chain, not here
        ResourceDescriptor resource = new ResourceDescriptor(ResourceTypes.FILE, "report.json", List.of(), "bucket", "Users/alice/", false);
        ApplicationSchemaService applicationSchemaService = mock(ApplicationSchemaService.class);
        lenient().when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        lenient().when(context.isOriginalRequest()).thenAnswer(invocation -> context.getApiKeyData().getPerRequestKey() == null);
        lenient().when(context.getUserId()).thenReturn("reader-sub");
        lenient().when(context.getUserRoles()).thenReturn(List.of("global-reader"));
        AccessService accessService = new AccessService(encryptionService, shareService, ruleService, orgUnitApprovals, orgUnitGrants,
                applicationSchemaService,
                new JsonObject("""
                {
                 "admin": {
                    "rules": [{"source": "roles", "function": "EQUAL", "targets": ["admin"]}]
                 },
                 "globalReader": {
                    "rules": [{"source": "roles", "function": "EQUAL", "targets": ["global-reader"]}]
                 }
                }
                """));

        assertEquals(ResourceAccessType.READ_ONLY, accessService.lookupPermissions(Set.of(resource), context).get(resource));
        assertTrue(accessService.lookupInitiatorPermissions(Set.of(resource), context).get(resource).isEmpty());
    }

    @Test
    public void testLookupPermissions_ReadsTheKeyOnMasterBeforeRefusing() {
        // the request is authenticated with a copy of the key from a replica, which is behind an attachment; the grant
        // only in the master's copy cannot happen (a key's grants are fixed when it is built) and checks that both maps count
        ResourceDescriptor granted = new ResourceDescriptor(ResourceTypes.FILE, "granted.json", List.of(), "bucket", "Users/other-user/", false);
        ResourceDescriptor attached = new ResourceDescriptor(ResourceTypes.FILE, "attached.json", List.of(), "bucket", "Users/other-user/", false);
        ResourceDescriptor other = new ResourceDescriptor(ResourceTypes.FILE, "other.json", List.of(), "bucket", "Users/other-user/", false);
        chainedHop();
        ApiKeyData onMaster = new ApiKeyData();
        onMaster.getPerRequestSharedResources().put(granted.getUrl(), new PerRequestSharedData(new HashSet<>(Set.of(ResourceAccessType.READ))));
        onMaster.getAttachedFiles().put(attached.getUrl(), new AutoSharedData(ResourceAccessType.READ_ONLY));
        when(context.loadMasterApiKeyData()).thenReturn(onMaster);
        AccessService accessService = accessService(mock(ApplicationSchemaService.class));

        assertTrue(accessService.hasReadAccess(granted, context));
        assertFalse(accessService.hasWriteAccess(granted, context));
        assertTrue(accessService.hasReadAccess(attached, context));
        assertFalse(accessService.hasReadAccess(other, context));
        assertEquals(ResourceAccessType.READ_ONLY, accessService.lookupPermissions(granted, context, Set.of(ResourceAccessType.READ)));
        assertEquals(ResourceAccessType.READ_ONLY, accessService.lookupPermissions(Set.of(attached), context).get(attached));
        // the initiator's reach never counts the calling key's grants, the master's copy included
        assertTrue(accessService.lookupInitiatorPermissions(Set.of(granted), context).get(granted).isEmpty());
    }

    @Test
    public void testHasReadAccessToEverythingUnder_ReadsTheKeyOnMasterBeforeRefusingInsideUnit() {
        // a public folder attached to the key a moment ago, in a unit the caller has no role in
        ResourceDescriptor folder = new ResourceDescriptor(ResourceTypes.FILE, null, List.of("docs"), "public", "public/", true);
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("prk");
        lenient().when(context.getApiKeyData()).thenReturn(apiKeyData);
        AccessService accessService = accessService(mock(ApplicationSchemaService.class));

        assertFalse(accessService.hasReadAccessToEverythingUnder(folder, context));

        ApiKeyData onMaster = new ApiKeyData();
        onMaster.getAttachedFolders().put(folder.getUrl(), new AutoSharedData(ResourceAccessType.READ_ONLY));
        when(context.loadMasterApiKeyData()).thenReturn(onMaster);

        assertTrue(accessService.hasReadAccessToEverythingUnder(folder, context));
    }

    @Test
    public void testHasReadAccessToEverythingUnder_ReadsTheKeyOnMasterBeforeRefusingUnderNoUnit() {
        // a public folder attached to the key a moment ago, under no unit as with org units off, where the rules don't
        // let the caller in
        ResourceDescriptor folder = new ResourceDescriptor(ResourceTypes.FILE, null, List.of("docs"), "public", "public/", true);
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("prk");
        lenient().when(context.getApiKeyData()).thenReturn(apiKeyData);
        when(orgUnitGrants.outsideUnits(Set.of(folder))).thenReturn(Set.of(folder));
        AccessService accessService = accessService(mock(ApplicationSchemaService.class));

        assertFalse(accessService.hasReadAccessToEverythingUnder(folder, context));

        ApiKeyData onMaster = new ApiKeyData();
        onMaster.getAttachedFolders().put(folder.getUrl(), new AutoSharedData(ResourceAccessType.READ_ONLY));
        when(context.loadMasterApiKeyData()).thenReturn(onMaster);

        assertTrue(accessService.hasReadAccessToEverythingUnder(folder, context));
    }

    @Test
    public void testLookupPermissions_StaysOffMasterWhenTheNeededAccessIsGranted() {
        ResourceDescriptor attached = new ResourceDescriptor(ResourceTypes.FILE, "attached.json", List.of(), "bucket", "Users/other-user/", false);
        ResourceDescriptor granted = new ResourceDescriptor(ResourceTypes.FILE, "granted.json", List.of(), "bucket", "Users/other-user/", false);
        chainedHop();
        context.getApiKeyData().getAttachedFiles().put(attached.getUrl(), new AutoSharedData(ResourceAccessType.READ_ONLY));
        context.getApiKeyData().getPerRequestSharedResources().put(granted.getUrl(),
                new PerRequestSharedData(new HashSet<>(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE))));
        AccessService accessService = accessService(mock(ApplicationSchemaService.class));

        // read only is short of all the permissions the lookups ask the rules for, but it is what the caller needs
        assertTrue(accessService.hasReadAccess(attached, context));
        assertEquals(ResourceAccessType.READ_ONLY, accessService.lookupPermissions(attached, context, Set.of(ResourceAccessType.READ)));
        assertEquals(ResourceAccessType.READ_ONLY, accessService.lookupPermissions(Set.of(attached), context).get(attached));
        // the grant gives more than the read the caller asks for
        assertTrue(accessService.hasReadAccess(granted, context));
        verify(context, never()).loadMasterApiKeyData();

        // the needed access is missing
        assertFalse(accessService.hasWriteAccess(attached, context));
        verify(context).loadMasterApiKeyData();
    }

    // ---- the star of an application without a list, decided on the request ----

    private static final ResourceDescriptor USER_FILE =
            new ResourceDescriptor(ResourceTypes.FILE, "a.txt", List.of(), "bucket", "Users/user-sub/", false);
    private static final InitiatorAccess STAR_RW =
            new InitiatorAccess(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE), InitiatorAccess.CoveredBy.USER);

    @Mock
    private Proxy proxy;
    @Mock
    private UserResourceConsentService userResourceConsentService;

    /** A chained hop whose key holds a pending star; the star rights and the audit flag are kept on the context as the real one does. */
    private void pendingStarHop() {
        chainedHop();
        context.getApiKeyData().setPendingStar(true);
        keepStarStateOnTheContext();
        lenient().when(proxy.getUserResourceConsentService()).thenReturn(userResourceConsentService);
    }

    private void keepStarStateOnTheContext() {
        AtomicReference<Set<ResourceAccessType>> cache = new AtomicReference<>();
        AtomicBoolean logged = new AtomicBoolean();
        lenient().when(context.resolveStarRights(any())).thenAnswer(invocation -> {
            if (cache.get() == null) {
                cache.set(invocation.<Supplier<Set<ResourceAccessType>>>getArgument(0).get());
            }
            return cache.get();
        });
        lenient().when(context.claimStarUseLog()).thenAnswer(invocation -> logged.compareAndSet(false, true));
        lenient().when(context.getProxy()).thenReturn(proxy);
        starRightsCache = cache;
    }

    private AtomicReference<Set<ResourceAccessType>> starRightsCache;

    private List<String> auditLinesOf(Runnable action) {
        Logger auditLogger = (Logger) LoggerFactory.getLogger("DIAL_RESOURCE_DEPS_AUDIT");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        auditLogger.addAppender(appender);
        try {
            action.run();
        } finally {
            auditLogger.detachAppender(appender);
        }
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage)
                .filter(line -> line.startsWith("event=resource_dependency_star_use")).toList();
    }

    private AccessService starAccessService() {
        return accessService(mock(ApplicationSchemaService.class));
    }

    @Test
    public void testPendingStar_GivesTheConsentedRightsOnTheUsersFile() {
        pendingStarHop();
        when(userResourceConsentService.findPendingStar(context, "app1", null)).thenReturn(STAR_RW);

        assertEquals(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE),
                starAccessService().lookupPermissions(Set.of(USER_FILE), context).get(USER_FILE));
    }

    @Test
    public void testPendingStar_ReadsNoConsentForResourceOutsideTheFilter() {
        ResourceDescriptor other = new ResourceDescriptor(ResourceTypes.FILE, "a.txt", List.of(), "bucket", "Users/other-user/", false);
        pendingStarHop();

        assertTrue(starAccessService().lookupPermissions(Set.of(other), context).get(other).isEmpty());

        verify(userResourceConsentService, never()).findPendingStar(any(), any(), any());
    }

    @Test
    public void testPendingStar_NothingWhenTheStarIsNotDecided() {
        pendingStarHop();
        when(userResourceConsentService.findPendingStar(context, "app1", null)).thenReturn(null);

        assertTrue(starAccessService().lookupPermissions(Set.of(USER_FILE), context).get(USER_FILE).isEmpty());
        assertTrue(auditLinesOf(() -> starAccessService().lookupPermissions(USER_FILE, context, Set.of(ResourceAccessType.READ))).isEmpty());
    }

    @Test
    public void testPendingStar_ReadsOncePerRequestAndLogsOnce() {
        pendingStarHop();
        when(userResourceConsentService.findPendingStar(context, "app1", null)).thenReturn(STAR_RW);
        AccessService accessService = starAccessService();
        Set<ResourceAccessType> needed = Set.of(ResourceAccessType.READ);

        List<String> lines = auditLinesOf(() -> {
            accessService.lookupPermissions(USER_FILE, context, needed);
            accessService.lookupPermissions(USER_FILE, context, needed);
        });

        verify(userResourceConsentService, times(1)).findPendingStar(context, "app1", null);
        assertEquals(1, lines.size());
        assertTrue(lines.get(0).contains("targets=*"), lines.get(0));
        assertTrue(lines.get(0).contains("READ") && lines.get(0).contains("WRITE"), lines.get(0));
    }

    @Test
    public void testPendingStar_AuditLineForEmptyNeededWhenOnlyTheStarGaveTheRights() {
        pendingStarHop();
        when(userResourceConsentService.findPendingStar(context, "app1", null)).thenReturn(STAR_RW);

        List<String> lines = auditLinesOf(() ->
                assertEquals(STAR_RW.access(), starAccessService().lookupPermissions(Set.of(USER_FILE), context).get(USER_FILE)));

        assertEquals(1, lines.size());
        assertTrue(lines.get(0).contains("targets=*"), lines.get(0));
        assertTrue(lines.get(0).contains("READ") && lines.get(0).contains("WRITE"), lines.get(0));
    }

    @Test
    public void testPendingStar_NoAuditLineForEmptyNeededWhenOtherRulesGaveEverything() {
        pendingStarHop();
        context.getApiKeyData().getPerRequestSharedResources().put(USER_FILE.getUrl(),
                new PerRequestSharedData(new HashSet<>(STAR_RW.access())));
        lenient().when(userResourceConsentService.findPendingStar(context, "app1", null)).thenReturn(STAR_RW);

        List<String> lines = auditLinesOf(() ->
                starAccessService().lookupPermissions(Set.of(USER_FILE), context));

        assertTrue(lines.isEmpty(), lines.toString());
    }

    @Test
    public void testPendingStar_NoAuditLineWhenOtherRulesGaveTheNeededRight() {
        pendingStarHop();
        context.getApiKeyData().getPerRequestSharedResources().put(USER_FILE.getUrl(),
                new PerRequestSharedData(new HashSet<>(Set.of(ResourceAccessType.READ))));
        lenient().when(userResourceConsentService.findPendingStar(context, "app1", null)).thenReturn(STAR_RW);

        // the star is asked for write, which the key's grant lacks, and gives it
        List<String> lines = auditLinesOf(() ->
                assertEquals(STAR_RW.access(), starAccessService().lookupPermissions(USER_FILE, context, Set.of(ResourceAccessType.WRITE))));

        assertEquals(1, lines.size());
    }

    @Test
    public void testPendingStar_NoAuditLineForCoveredStar() {
        chainedHop();
        context.getApiKeyData().setInitiatorAccess(STAR_RW);
        keepStarStateOnTheContext();
        starRightsCache.set(STAR_RW.access());

        List<String> lines = auditLinesOf(() ->
                assertEquals(STAR_RW.access(), starAccessService().lookupPermissions(USER_FILE, context, Set.of(ResourceAccessType.READ))));

        assertTrue(lines.isEmpty(), lines.toString());
    }

    @Test
    public void testPendingStar_AskedWhenNeededIsNotHeld() {
        pendingStarHop();
        context.getApiKeyData().getPerRequestSharedResources().put(USER_FILE.getUrl(),
                new PerRequestSharedData(new HashSet<>(Set.of(ResourceAccessType.READ))));
        when(userResourceConsentService.findPendingStar(context, "app1", null)).thenReturn(STAR_RW);

        assertEquals(STAR_RW.access(), starAccessService().lookupPermissions(USER_FILE, context, Set.of(ResourceAccessType.WRITE)));

        verify(userResourceConsentService).findPendingStar(context, "app1", null);
    }

    @Test
    public void testPendingStar_AskedForAnEmptyNeededWhenCollectedIsPartial() {
        pendingStarHop();
        context.getApiKeyData().getPerRequestSharedResources().put(USER_FILE.getUrl(),
                new PerRequestSharedData(new HashSet<>(Set.of(ResourceAccessType.READ))));
        when(userResourceConsentService.findPendingStar(context, "app1", null)).thenReturn(STAR_RW);

        assertEquals(STAR_RW.access(), starAccessService().lookupPermissions(USER_FILE, context, Set.of()));

        verify(userResourceConsentService).findPendingStar(context, "app1", null);
    }

    @Test
    public void testPendingStar_NotAskedWhereItCannotCompleteNeeded() {
        ResourceDescriptor app = new ResourceDescriptor(ResourceTypes.APPLICATION, "app", List.of(), "bucket", "Users/user-sub/", false);
        pendingStarHop();

        assertTrue(starAccessService().lookupPermissions(app, context, Set.of(ResourceAccessType.WRITE)).isEmpty());

        verify(userResourceConsentService, never()).findPendingStar(any(), any(), any());
    }

    @Test
    public void testPendingStar_GivesAtMostReadOnApplicationsAndToolsets() {
        ResourceDescriptor app = new ResourceDescriptor(ResourceTypes.APPLICATION, "app", List.of(), "bucket", "Users/user-sub/", false);
        ResourceDescriptor toolset = new ResourceDescriptor(ResourceTypes.TOOL_SET, "tools", List.of(), "bucket", "Users/user-sub/", false);
        pendingStarHop();
        when(userResourceConsentService.findPendingStar(context, "app1", null)).thenReturn(STAR_RW);

        Map<ResourceDescriptor, Set<ResourceAccessType>> permissions = starAccessService().getStarAccess(Set.of(app, toolset), context);

        assertEquals(ResourceAccessType.READ_ONLY, permissions.get(app));
        assertEquals(ResourceAccessType.READ_ONLY, permissions.get(toolset));
    }

    @Test
    public void testStar_CoveredStarGivesItsRights() {
        chainedHop();
        context.getApiKeyData().setInitiatorAccess(STAR_RW);
        keepStarStateOnTheContext();
        starRightsCache.set(Set.of(ResourceAccessType.READ));

        assertEquals(ResourceAccessType.READ_ONLY, starAccessService().getStarAccess(Set.of(USER_FILE), context).get(USER_FILE));
    }

    @Test
    public void testPendingStar_ComplexPathIsJudgedWithItsOwnersRights() {
        ResourceDescriptor skill = new ResourceDescriptor(ResourceTypes.SKILL, "s", List.of(), "bucket", "Users/user-sub/", false);
        ResourceDescriptor path = new ResourceDescriptor(ResourceTypes.SKILL, "a.md", List.of("s", "files"), "bucket", "Users/user-sub/", false);
        pendingStarHop();
        context.getApiKeyData().getPerRequestSharedResources().put(skill.getUrl(),
                new PerRequestSharedData(new HashSet<>(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE))));

        starAccessService().lookupPermissions(path, context, Set.of(ResourceAccessType.WRITE));

        verify(userResourceConsentService, never()).findPendingStar(any(), any(), any());
    }

    @Test
    public void testPendingStar_HasStarDoesNotLog() {
        pendingStarHop();
        when(userResourceConsentService.findPendingStar(context, "app1", null)).thenReturn(STAR_RW);

        assertTrue(starAccessService().hasStar(context));

        assertTrue(auditLinesOf(() -> starAccessService().hasStar(context)).isEmpty());
    }

    @Test
    public void testPendingStar_NotAskedWhenTheNeededAccessIsHeld() {
        pendingStarHop();
        context.getApiKeyData().getPerRequestSharedResources().put(USER_FILE.getUrl(),
                new PerRequestSharedData(new HashSet<>(Set.of(ResourceAccessType.READ))));

        assertEquals(ResourceAccessType.READ_ONLY, starAccessService().lookupPermissions(USER_FILE, context, Set.of(ResourceAccessType.READ)));

        verify(userResourceConsentService, never()).findPendingStar(any(), any(), any());
    }

    @Test
    public void testPendingStar_NotAskedWhenTheStarCouldAddNothing() {
        pendingStarHop();
        context.getApiKeyData().getPerRequestSharedResources().put(USER_FILE.getUrl(),
                new PerRequestSharedData(new HashSet<>(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE))));

        assertEquals(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE),
                starAccessService().lookupPermissions(Set.of(USER_FILE), context).get(USER_FILE));

        verify(userResourceConsentService, never()).findPendingStar(any(), any(), any());
    }

    @Test
    public void testStarFilter_NoCandidatesForInitiatorWithoutBucket() {
        chainedHop();
        context.getApiKeyData().setInitiatorAccess(new InitiatorAccess(Set.of(ResourceAccessType.READ), InitiatorAccess.CoveredBy.ADMIN));
        lenient().when(context.getUserId()).thenReturn(null);
        keepStarStateOnTheContext();

        assertTrue(starAccessService().getStarAccess(Set.of(USER_FILE), context).isEmpty());
    }

    @Test
    public void testStarFilter_ReviewCopy() {
        ResourceDescriptor review = new ResourceDescriptor(ResourceTypes.FILE, "a.txt", List.of(), "bucket", "Users/other-user/publications/", false);
        assertStarAsked(review, false, false, true);
    }

    @Test
    public void testStarFilter_PublicResourceWithOrgUnitsOn() {
        ResourceDescriptor publicFile = new ResourceDescriptor(ResourceTypes.FILE, "a.txt", List.of(), "public", "public/", false);
        assertStarAsked(publicFile, true, false, true);
    }

    @Test
    public void testStarFilter_PublicResourceWithOrgUnitsOffForNonAdmin() {
        ResourceDescriptor publicFile = new ResourceDescriptor(ResourceTypes.FILE, "a.txt", List.of(), "public", "public/", false);
        assertStarAsked(publicFile, false, false, false);
    }

    @Test
    public void testStarFilter_PublicResourceForInitiatorAdminWithOrgUnitsOff() {
        ResourceDescriptor publicFile = new ResourceDescriptor(ResourceTypes.FILE, "a.txt", List.of(), "public", "public/", false);
        assertStarAsked(publicFile, false, true, true);
    }

    @Test
    public void testStarFilter_PublicApplicationSourceForInitiatorAdmin() {
        ResourceDescriptor source = new ResourceDescriptor(ResourceTypes.FILE, "a.txt", List.of(), "bucket", "public/deployments/app/", false);
        assertStarAsked(source, false, true, true);
    }

    @Test
    public void testStarFilter_PublicApplicationSourceForNonAdmin() {
        ResourceDescriptor source = new ResourceDescriptor(ResourceTypes.FILE, "a.txt", List.of(), "bucket", "public/deployments/app/", false);
        assertStarAsked(source, false, false, false);
    }

    private void assertStarAsked(ResourceDescriptor resource, boolean unitsEnabled, boolean isAdmin, boolean expected) {
        pendingStarHop();
        lenient().when(orgUnitGrants.isEnabled()).thenReturn(unitsEnabled);
        lenient().when(context.getUserRoles()).thenReturn(isAdmin ? List.of("admin") : List.of());
        lenient().when(userResourceConsentService.findPendingStar(any(), any(), any())).thenReturn(STAR_RW);

        starAccessService().lookupPermissions(Set.of(resource), context);

        verify(userResourceConsentService, expected ? times(1) : never()).findPendingStar(any(), any(), any());
    }

    @Test
    public void testStarFilter_ConfirmedStarGivesUnitRoleRightsOnPublicResourceWithOrgUnitsOn() {
        ResourceDescriptor publicFile = new ResourceDescriptor(ResourceTypes.FILE, "a.txt", List.of(), "public", "public/", false);
        chainedHop();
        context.getApiKeyData().setInitiatorAccess(STAR_RW);
        keepStarStateOnTheContext();
        when(orgUnitGrants.isEnabled()).thenReturn(true);
        when(orgUnitGrants.initiatorAccess(any(), any())).thenReturn(Map.of(publicFile, ResourceAccessType.ALL));
        starRightsCache.set(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE));

        assertEquals(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE),
                starAccessService().lookupPermissions(Set.of(publicFile), context).get(publicFile));
    }

    // ---- a star of the user covered in a key an older Core issued ----

    private void keyOfAnOlderCore(String record, long applicationCreatedAt) {
        chainedHop();
        context.getApiKeyData().setInitiatorAccess(STAR_RW);
        keepStarStateOnTheContext();
        lenient().when(context.getExtractedClaims()).thenReturn(mock(ExtractedClaims.class));
        ResourceService resourceService = mock(ResourceService.class);
        DeploymentService deploymentService = mock(DeploymentService.class);
        Application application = new Application();
        application.setName("app1");
        application.setCreatedAt(applicationCreatedAt);
        when(deploymentService.findApplication(context, "app1")).thenReturn(application);
        when(resourceService.getResource(any(ResourceDescriptor.class))).thenReturn(record);
        when(proxy.getDeploymentService()).thenReturn(deploymentService);
        when(proxy.getUserResourceConsentService()).thenReturn(new UserResourceConsentService(resourceService, deploymentService));
    }

    private static final String RECORD_RW = "{\"createdAt\": %d, \"entries\": [{\"url\": \"*\", \"access\": [\"READ\", \"WRITE\"]}]}";

    @Test
    public void testUserCoveredStarOfOlderCore_NothingForRecordOfAnotherCreation() {
        keyOfAnOlderCore(RECORD_RW.formatted(5), 7);

        assertTrue(starAccessService().getStarAccess(Set.of(USER_FILE), context).isEmpty());
    }

    @Test
    public void testUserCoveredStarOfOlderCore_RightsOfTheCurrentRecord() {
        keyOfAnOlderCore(RECORD_RW.formatted(7), 7);

        assertEquals(STAR_RW.access(), starAccessService().getStarAccess(Set.of(USER_FILE), context).get(USER_FILE));
    }

    // ---- isConsentAskable: would a consent of the user fix the refusal ----

    private static final Set<ResourceAccessType> NEED_READ = Set.of(ResourceAccessType.READ);
    private static final Set<ResourceAccessType> NEED_WRITE = Set.of(ResourceAccessType.WRITE);

    /** A hop of a user's call whose pending star nothing covers; the star's consent would give what the application's declaration allows. */
    private void askingHop() {
        pendingStarHop();
        lenient().when(context.getExtractedClaims()).thenReturn(mock(ExtractedClaims.class));
        lenient().when(proxy.getUserResourceConsentService()).thenReturn(userResourceConsentService);
        lenient().when(userResourceConsentService.findStarLimit(eq(context), eq("app1"), any())).thenReturn(STAR_RW.access());
        lenient().when(userResourceConsentService.findPendingStar(context, "app1", null)).thenReturn(null);
    }

    @Test
    public void testConsentAskable_Pending() {
        askingHop();

        assertTrue(starAccessService().isConsentAskable(USER_FILE, NEED_READ, context));
        assertTrue(starAccessService().isConsentAskable(USER_FILE, NEED_WRITE, context));
    }

    @Test
    public void testConsentAskable_NotForAnOriginalRequest() {
        askingHop();
        context.getApiKeyData().setPerRequestKey(null);

        assertFalse(starAccessService().isConsentAskable(USER_FILE, NEED_READ, context));
        verifyNoInteractions(userResourceConsentService);
    }

    @Test
    public void testConsentAskable_NotForAnApiKeyInitiator() {
        askingHop();
        when(context.getExtractedClaims()).thenReturn(null);

        assertFalse(starAccessService().isConsentAskable(USER_FILE, NEED_READ, context));
        verifyNoInteractions(userResourceConsentService);
    }

    @Test
    public void testConsentAskable_NotForProjectOnlyToken() {
        askingHop();
        when(context.getUserId()).thenReturn(null);
        lenient().when(context.getProject()).thenReturn("project1");

        assertFalse(starAccessService().isConsentAskable(USER_FILE, NEED_READ, context));
        verifyNoInteractions(userResourceConsentService);
    }

    @Test
    public void testConsentAskable_NotForKeyWithoutStar() {
        askingHop();
        context.getApiKeyData().setPendingStar(false);

        assertFalse(starAccessService().isConsentAskable(USER_FILE, NEED_READ, context));
        verifyNoInteractions(userResourceConsentService);
    }

    @Test
    public void testConsentAskable_NotForKeyWhoseStarTheAdministratorCovers() {
        askingHop();
        context.getApiKeyData().setPendingStar(false);
        context.getApiKeyData().setInitiatorAccess(new InitiatorAccess(Set.of(ResourceAccessType.READ), InitiatorAccess.CoveredBy.ADMIN));

        assertFalse(starAccessService().isConsentAskable(USER_FILE, NEED_WRITE, context));
        verifyNoInteractions(userResourceConsentService);
    }

    @Test
    public void testConsentAskable_NotForKeyWhoseStarTheUserCoveredAtIssue() {
        askingHop();
        context.getApiKeyData().setPendingStar(false);
        context.getApiKeyData().setInitiatorAccess(new InitiatorAccess(Set.of(ResourceAccessType.READ), InitiatorAccess.CoveredBy.USER));

        assertFalse(starAccessService().isConsentAskable(USER_FILE, NEED_WRITE, context));
        verifyNoInteractions(userResourceConsentService);
    }

    @Test
    public void testConsentAskable_NotForResourceTheStarCannotAddTo() {
        askingHop();
        ResourceDescriptor other = new ResourceDescriptor(ResourceTypes.FILE, "a.txt", List.of(), "bucket", "Users/other-user/", false);

        assertFalse(starAccessService().isConsentAskable(other, NEED_READ, context));
        verifyNoInteractions(userResourceConsentService);
    }

    @Test
    public void testConsentAskable_NotWhenConsentWouldNotGiveIt() {
        askingHop();
        when(userResourceConsentService.findStarLimit(eq(context), eq("app1"), any())).thenReturn(null);

        assertFalse(starAccessService().isConsentAskable(USER_FILE, NEED_READ, context));
    }

    @Test
    public void testConsentAskable_NotWhenTheDeclaredStarGivesNothing() {
        askingHop();
        when(userResourceConsentService.findStarLimit(eq(context), eq("app1"), any())).thenReturn(Set.of());

        assertFalse(starAccessService().isConsentAskable(USER_FILE, NEED_READ, context));
    }

    @Test
    public void testConsentAskable_NotForRightsTheTypeCapsBeforeAnythingIsRead() {
        askingHop();
        ResourceDescriptor app = new ResourceDescriptor(ResourceTypes.APPLICATION, "app", List.of(), "bucket", "Users/user-sub/", false);

        assertFalse(starAccessService().isConsentAskable(app, NEED_WRITE, context));
        verifyNoInteractions(userResourceConsentService);
        verify(proxy, never()).getDeploymentService();
    }

    @Test
    public void testConsentAskable_OnlyForTheRightsTheDeclaredStarCanGive() {
        askingHop();
        when(userResourceConsentService.findStarLimit(eq(context), eq("app1"), any())).thenReturn(Set.of(ResourceAccessType.READ));

        assertTrue(starAccessService().isConsentAskable(USER_FILE, NEED_READ, context));
        assertFalse(starAccessService().isConsentAskable(USER_FILE, NEED_WRITE, context));
    }

    @Test
    public void testConsentAskable_AsksTheConsentServiceAboutTheTypeAndTheAlias() {
        askingHop();
        context.getApiKeyData().setAliasName("aliases/public/a1");

        starAccessService().isConsentAskable(USER_FILE, NEED_READ, context);

        verify(userResourceConsentService).findStarLimit(context, "app1", "aliases/public/a1");
    }

    @Test
    public void testConsentAskable_NotWhenTheStarAlreadyGivesTheRights() {
        askingHop();
        when(userResourceConsentService.findPendingStar(context, "app1", null)).thenReturn(STAR_RW);

        assertFalse(starAccessService().isConsentAskable(USER_FILE, NEED_WRITE, context));
    }

    @Test
    public void testConsentAskable_WhenTheStarCoversLessThanNeeded() {
        askingHop();
        when(userResourceConsentService.findPendingStar(context, "app1", null))
                .thenReturn(new InitiatorAccess(Set.of(ResourceAccessType.READ), InitiatorAccess.CoveredBy.USER));

        assertTrue(starAccessService().isConsentAskable(USER_FILE, NEED_WRITE, context));
        assertFalse(starAccessService().isConsentAskable(USER_FILE, NEED_READ, context));
    }

    @Test
    public void testConsentAskable_NotForResourceTheInitiatorCannotReach() {
        askingHop();
        // the star candidates admit a review copy, and every earlier check passes: the initiator's own reach decides
        ResourceDescriptor ownReviewCopy =
                new ResourceDescriptor(ResourceTypes.FILE, "a.txt", List.of(), "bucket", "Users/user-sub/publications/1/", false);
        ResourceDescriptor othersReviewCopy =
                new ResourceDescriptor(ResourceTypes.FILE, "a.txt", List.of(), "bucket", "Users/other-user/publications/1/", false);

        assertTrue(starAccessService().isConsentAskable(ownReviewCopy, NEED_READ, context));
        assertFalse(starAccessService().isConsentAskable(othersReviewCopy, NEED_READ, context));
        verify(userResourceConsentService, times(2)).findStarLimit(eq(context), eq("app1"), any());
    }

    // ---- lookupPermissionsAndAskable ----

    private static final ResourceDescriptor OTHERS_FILE =
            new ResourceDescriptor(ResourceTypes.FILE, "a.txt", List.of(), "bucket", "Users/other-user/", false);

    @Test
    public void testLookupPermissionsAndAskable_NothingIsReadWhenTheNeededRightsAreHeld() {
        askingHop();
        when(userResourceConsentService.findPendingStar(context, "app1", null)).thenReturn(STAR_RW);

        AccessService.PermissionLookup lookup = starAccessService().lookupPermissionsAndAskable(Set.of(USER_FILE), USER_FILE, NEED_READ, context);

        assertFalse(lookup.consentAskable());
        assertTrue(lookup.permissions().containsAll(NEED_READ));
        verify(userResourceConsentService, never()).findStarLimit(any(), any(), any());
    }

    @Test
    public void testLookupPermissionsAndAskable_PermissionsAreTheUnionOverTheResourcesToCheck() {
        askingHop();
        ResourceDescriptor publicFile = new ResourceDescriptor(ResourceTypes.FILE, "doc.json", List.of(), "public", "public/", false);
        when(ruleService.getAllowedPublicResources(eq(context), any())).thenReturn(Set.of(publicFile));

        AccessService.PermissionLookup lookup =
                starAccessService().lookupPermissionsAndAskable(Set.of(publicFile, USER_FILE), USER_FILE, NEED_READ, context);

        // the file the user may consent for holds nothing, but the other resource gives the right
        assertEquals(ResourceAccessType.READ_ONLY, lookup.permissions());
        assertFalse(lookup.consentAskable());
        verify(userResourceConsentService, never()).findStarLimit(any(), any(), any());
    }

    @Test
    public void testLookupPermissionsAndAskable_AskabilityIsJudgedOnTheAskableResourceOnly() {
        askingHop();
        Set<ResourceDescriptor> toCheck = Set.of(USER_FILE, OTHERS_FILE);

        assertTrue(starAccessService().lookupPermissionsAndAskable(toCheck, USER_FILE, NEED_READ, context).consentAskable());
        assertFalse(starAccessService().lookupPermissionsAndAskable(toCheck, OTHERS_FILE, NEED_READ, context).consentAskable());
    }

    @Test
    public void testLookupPermissionsAndAskable_FailureOfTheAskableCheckLeavesTheRefusalPlain() {
        askingHop();
        when(userResourceConsentService.findStarLimit(eq(context), eq("app1"), any())).thenThrow(new IllegalStateException("redis is down"));

        AccessService.PermissionLookup lookup = starAccessService().lookupPermissionsAndAskable(Set.of(USER_FILE), USER_FILE, NEED_READ, context);

        assertEquals(new AccessService.PermissionLookup(Set.of(), false), lookup);
    }
}
