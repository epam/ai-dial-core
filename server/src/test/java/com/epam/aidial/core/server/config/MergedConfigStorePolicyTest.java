package com.epam.aidial.core.server.config;

import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.GlobalSettings;
import com.epam.aidial.core.config.policy.BudgetInstance;
import com.epam.aidial.core.config.policy.Policy;
import com.epam.aidial.core.config.policy.PolicyAssignment;
import com.epam.aidial.core.credentials.service.ResourceAuthSettingsEncryptionService;
import com.epam.aidial.core.server.plugin.PluginRegistry;
import com.epam.aidial.core.server.security.ApiKeyStore;
import com.epam.aidial.core.server.service.ExternalServiceService;
import com.epam.aidial.core.server.service.policy.PolicyRecordCodec;
import com.epam.aidial.core.server.tracing.BackgroundOperationTracer;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.data.ResourceEvent;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.LockService;
import com.epam.aidial.core.storage.service.ResourceService;
import com.epam.aidial.core.storage.util.EtagHeader;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.vertx.core.Vertx;
import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class MergedConfigStorePolicyTest {

    private static final String GRANT = """
            { "priority": 10, "kind": "budget", "quantity": "cost", "object": "*", "per": ["subject"], "cost": { "month": 500 } }
            """;
    private static final String GRANT_PRIORITY_20 = GRANT.replace("\"priority\": 10", "\"priority\": 20");
    private static final String ASSIGNMENT = """
            { "policy": "%s", "costObject": "%s",
              "subject": [ { "source": "sub", "function": "EQUAL", "targets": ["alice"] } ] }
            """;

    private static final String PACKAGE_GRANT = GRANT.replace("\"object\": \"*\"", "\"object\": \"@learning\"");
    private static final String LEARNING = """
            { "deployments": [%s], "description": "Learning" }
            """;

    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final Map<ResourceTypes, List<Pair<ResourceItemMetadata, String>>> storedByType = new EnumMap<>(ResourceTypes.class);

    @Mock
    private Vertx vertx;
    @Mock
    private AsyncTaskExecutor taskExecutor;
    @Mock
    private ResourceService resourceService;
    @Mock
    private ApiKeyStore apiKeyStore;
    @Mock
    private SecretFieldProcessor secretFieldProcessor;
    @Mock
    private FileConfigStore fileConfigStore;
    @Mock
    private LockService lockService;
    @Mock
    private ExternalServiceService externalServiceService;
    @Mock
    private ResourceAuthSettingsEncryptionService resourceAuthSettingsEncryptionService;

    @BeforeEach
    void setUp() {
        Metrics.addRegistry(meterRegistry);
        lenient().when(lockService.underBucketLocks(any(), any()))
                .thenAnswer(invocation -> ((Supplier<?>) invocation.getArgument(1)).get());
        lenient().when(apiKeyStore.getMutationLock()).thenReturn(new ReentrantLock());
    }

    @AfterEach
    void tearDown() {
        Metrics.removeRegistry(meterRegistry);
    }

    @Test
    void testReplicaEventsOfOnePodBecomeVisibleOnAnother() {
        MergedConfigStore store = initStore(MergedConfigStore.MODE_ABORT);

        applyReplica(store, ResourceTypes.POLICY, "grant", ResourceEvent.Action.CREATE, GRANT);
        applyReplica(store, ResourceTypes.POLICY_ASSIGNMENT, "IMF/a-1", ResourceEvent.Action.CREATE, ASSIGNMENT.formatted("grant", "IMF"));

        assertTrue(store.get().getPolicies().containsKey("grant"));
        assertTrue(store.get().getPolicyAssignments().containsKey("IMF/a-1"));
        assertEquals(List.of("IMF/a-1"), instanceIds(store.get(), "IMF"));

        applyReplica(store, ResourceTypes.POLICY_ASSIGNMENT, "IMF/a-1", ResourceEvent.Action.DELETE, null);

        assertTrue(store.get().getPolicyAssignments().isEmpty());
        assertTrue(instanceIds(store.get(), "IMF").isEmpty());
    }

    @Test
    void testEditTimesAreReadByTheRebuildAndFollowEachChange() {
        stubStored(ResourceTypes.POLICY, "grant", GRANT);
        stubStored(ResourceTypes.POLICY_ASSIGNMENT, "IMF/a-1", ASSIGNMENT.formatted("grant", "IMF"));
        storedByType.get(ResourceTypes.POLICY).get(0).getLeft().setUpdatedAt(1000L);
        storedByType.get(ResourceTypes.POLICY_ASSIGNMENT).get(0).getLeft().setUpdatedAt(2000L);
        MergedConfigStore store = initStore(MergedConfigStore.MODE_ABORT);
        ConfigState rebuilt = store.getState();
        assertEquals(1000L, rebuilt.findEditTime(ResourceTypes.POLICY, "grant"));
        assertEquals(2000L, rebuilt.findEditTime(ResourceTypes.POLICY_ASSIGNMENT, "IMF/a-1"));

        store.applyEntityWrite(ResourceTypes.POLICY, "grant", policy(20), 3000L);
        store.applySettingsWrite(new GlobalSettings());

        assertEquals(3000L, store.getState().findEditTime(ResourceTypes.POLICY, "grant"));
        assertEquals(2000L, store.getState().findEditTime(ResourceTypes.POLICY_ASSIGNMENT, "IMF/a-1"));
        assertEquals(1000L, rebuilt.findEditTime(ResourceTypes.POLICY, "grant"), "a published state never changes");
        assertEquals(rebuilt.builtAt(), store.getState().builtAt(), "only a full rebuild moves it");

        store.applyEntityDelete(ResourceTypes.POLICY_ASSIGNMENT, "IMF/a-1");

        assertNull(store.getState().findEditTime(ResourceTypes.POLICY_ASSIGNMENT, "IMF/a-1"));
    }

    @Test
    void testRejectedChangeKeepsTheEditTime() {
        stubStored(ResourceTypes.POLICY, "grant", GRANT);
        storedByType.get(ResourceTypes.POLICY).get(0).getLeft().setUpdatedAt(1000L);
        MergedConfigStore store = initStore(MergedConfigStore.MODE_ABORT);

        Map<String, String> failures = store.applyBatch(List.of(
                new EntityChange(ResourceTypes.POLICY_ASSIGNMENT, "IMF/a-1", assignment("missing"), 5000L),
                new EntityChange(ResourceTypes.POLICY, "grant", policy(20), 6000L)));

        assertEquals(Set.of("IMF/a-1"), failures.keySet());
        assertNull(store.getState().findEditTime(ResourceTypes.POLICY_ASSIGNMENT, "IMF/a-1"));
        assertEquals(6000L, store.getState().findEditTime(ResourceTypes.POLICY, "grant"));
    }

    @Test
    void testOnlySuccessfulRebuildMovesTheBuildTime() {
        MergedConfigStore store = initStore(MergedConfigStore.MODE_ABORT);
        Instant first = store.getState().builtAt();

        store.rebuildNow();
        Instant second = store.getState().builtAt();
        assertTrue(second.isAfter(first));

        stubStored(ResourceTypes.POLICY, "broken", "{ \"kind\": \"budget\" }");
        assertThrows(InvalidEntityException.class, store::rebuildNow);
        assertEquals(second, store.getState().builtAt());
    }

    @Test
    void testReplicaTakesTheEditTimeOfTheStoredRecord() {
        MergedConfigStore store = initStore(MergedConfigStore.MODE_ABORT);
        ResourceDescriptor descriptor = descriptor(ResourceTypes.POLICY, "grant");
        Pair<ResourceItemMetadata, String> stored = stored(descriptor, GRANT);
        stored.getLeft().setUpdatedAt(4000L);
        lenient().when(resourceService.getResourceWithMetadata(descriptor, EtagHeader.ANY)).thenReturn(stored);

        store.applyReplicaEvent(descriptor, ResourceEvent.Action.UPDATE, null);

        assertEquals(4000L, store.getState().findEditTime(ResourceTypes.POLICY, "grant"));

        store.applyReplicaEvent(descriptor, ResourceEvent.Action.DELETE, null);

        assertNull(store.getState().findEditTime(ResourceTypes.POLICY, "grant"));
    }

    private static Policy policy(int priority) {
        return PolicyRecordCodec.readPolicy(GRANT.replace("\"priority\": 10", "\"priority\": " + priority));
    }

    private static PolicyAssignment assignment(String policy) {
        return PolicyRecordCodec.readAssignment(ASSIGNMENT.formatted(policy, "IMF"));
    }

    @Test
    void testUpdateOfPolicyReachesItsInstances() {
        MergedConfigStore store = initStore(MergedConfigStore.MODE_ABORT);
        applyReplica(store, ResourceTypes.POLICY, "grant", ResourceEvent.Action.CREATE, GRANT);
        applyReplica(store, ResourceTypes.POLICY_ASSIGNMENT, "IMF/a-1", ResourceEvent.Action.CREATE, ASSIGNMENT.formatted("grant", "IMF"));

        applyReplica(store, ResourceTypes.POLICY, "grant", ResourceEvent.Action.UPDATE, GRANT_PRIORITY_20);

        assertEquals(20, store.get().getCostObjectIndex().getInstances("IMF").get(0).policy().getPriority());
    }

    @Test
    void testEqualIdsInDifferentFoldersCoexist() {
        MergedConfigStore store = initStore(MergedConfigStore.MODE_ABORT);
        applyReplica(store, ResourceTypes.POLICY, "grant", ResourceEvent.Action.CREATE, GRANT);

        applyReplica(store, ResourceTypes.POLICY_ASSIGNMENT, "IMF/a-1", ResourceEvent.Action.CREATE, ASSIGNMENT.formatted("grant", "IMF"));
        applyReplica(store, ResourceTypes.POLICY_ASSIGNMENT, "ORG/a-1", ResourceEvent.Action.CREATE, ASSIGNMENT.formatted("grant", "ORG"));

        assertEquals(2, store.get().getPolicyAssignments().size());
        assertEquals(List.of("IMF/a-1"), instanceIds(store.get(), "IMF"));
        assertEquals(List.of("ORG/a-1"), instanceIds(store.get(), "ORG"));
    }

    @Test
    void testGlobalAndProjectPolicyOfTheSameNameResolveSeparately() {
        MergedConfigStore store = initStore(MergedConfigStore.MODE_ABORT);
        applyReplica(store, ResourceTypes.POLICY, "grant", ResourceEvent.Action.CREATE, GRANT);
        applyReplica(store, ResourceTypes.POLICY, "IMF/grant", ResourceEvent.Action.CREATE, GRANT_PRIORITY_20);

        applyReplica(store, ResourceTypes.POLICY_ASSIGNMENT, "IMF/a-1", ResourceEvent.Action.CREATE, ASSIGNMENT.formatted("grant", "IMF"));
        applyReplica(store, ResourceTypes.POLICY_ASSIGNMENT, "IMF/a-2", ResourceEvent.Action.CREATE, ASSIGNMENT.formatted("IMF/grant", "IMF"));

        List<BudgetInstance> instances = store.get().getCostObjectIndex().getInstances("IMF");
        assertEquals(2, instances.size());
        for (BudgetInstance instance : instances) {
            assertEquals("IMF/a-1".equals(instance.id()) ? 10 : 20, instance.policy().getPriority());
        }
    }

    @Test
    void testAssignmentBeforeItsPolicyLeavesConfigUnchangedAndRequestsRebuild() {
        MergedConfigStore store = initStore(MergedConfigStore.MODE_SKIP);

        applyReplica(store, ResourceTypes.POLICY_ASSIGNMENT, "IMF/a-1", ResourceEvent.Action.CREATE, ASSIGNMENT.formatted("grant", "IMF"));

        assertTrue(store.get().getPolicyAssignments().isEmpty());
        assertTrue(store.getInvalidEntities().isEmpty());
        verify(vertx).setTimer(anyLong(), any());
    }

    @Test
    void testRebuildKeepsRecordsOfEqualIdInDifferentFolders() {
        stubStored(ResourceTypes.POLICY, "grant", GRANT);
        stubStored(ResourceTypes.POLICY_ASSIGNMENT, "IMF/a-1", ASSIGNMENT.formatted("grant", "IMF"));
        stubStored(ResourceTypes.POLICY_ASSIGNMENT, "ORG/a-1", ASSIGNMENT.formatted("grant", "ORG"));

        MergedConfigStore store = initStore(MergedConfigStore.MODE_ABORT);

        assertEquals(List.of("IMF/a-1", "ORG/a-1"), store.get().getPolicyAssignments().keySet().stream().sorted().toList());
        assertEquals(List.of("IMF/a-1"), instanceIds(store.get(), "IMF"));
        assertEquals(List.of("ORG/a-1"), instanceIds(store.get(), "ORG"));
    }

    @Test
    void testDanglingAssignmentAbortsRebuildInAbortMode() {
        stubStored(ResourceTypes.POLICY_ASSIGNMENT, "IMF/a-1", ASSIGNMENT.formatted("gone", "IMF"));

        InvalidEntityException error = assertThrows(InvalidEntityException.class, () -> initStore(MergedConfigStore.MODE_ABORT));

        assertEquals(ResourceTypes.POLICY_ASSIGNMENT, error.getType());
        assertEquals("IMF/a-1", error.getMapKey());
    }

    @Test
    void testDanglingAssignmentIsSkippedAndCountedInSkipMode() {
        stubStored(ResourceTypes.POLICY, "grant", GRANT);
        stubStored(ResourceTypes.POLICY_ASSIGNMENT, "IMF/a-1", ASSIGNMENT.formatted("grant", "IMF"));
        stubStored(ResourceTypes.POLICY_ASSIGNMENT, "IMF/a-2", ASSIGNMENT.formatted("gone", "IMF"));

        MergedConfigStore store = initStore(MergedConfigStore.MODE_SKIP);

        assertEquals(List.of("IMF/a-1"), List.copyOf(store.get().getPolicyAssignments().keySet()));
        assertEquals(List.of("IMF/a-1"), instanceIds(store.get(), "IMF"));
        InvalidEntityRecord record = store.getInvalidEntities().get(ResourceTypes.POLICY_ASSIGNMENT)
                .get("policy_assignments/platform/IMF/a-2");
        assertNotNull(record);
        assertEquals("api", record.getSource());
        assertEquals(1, skipCount(ResourceTypes.POLICY_ASSIGNMENT));
    }

    @Test
    void testInvalidPolicyRecordIsSkippedAndItsAssignmentsDangle() {
        stubStored(ResourceTypes.POLICY, "grant", GRANT.replace("\"kind\": \"budget\"", "\"kind\": \"budget\", \"harness\": {}"));
        stubStored(ResourceTypes.POLICY_ASSIGNMENT, "IMF/a-1", ASSIGNMENT.formatted("grant", "IMF"));

        MergedConfigStore store = initStore(MergedConfigStore.MODE_SKIP);

        assertTrue(store.get().getPolicies().isEmpty());
        assertTrue(store.get().getPolicyAssignments().isEmpty());
        assertEquals(1, store.getInvalidEntities().get(ResourceTypes.POLICY).size());
        assertEquals(1, store.getInvalidEntities().get(ResourceTypes.POLICY_ASSIGNMENT).size());
    }

    @Test
    void testSelfApplyingPolicyWithoutFolderIsSkipped() {
        stubStored(ResourceTypes.POLICY, "loose", GRANT.replace("\"per\"",
                "\"costObject\": \"IMF\", \"subject\": [ { \"source\": \"sub\", \"function\": \"TRUE\" } ], \"per\""));

        MergedConfigStore store = initStore(MergedConfigStore.MODE_SKIP);

        assertTrue(store.get().getPolicies().isEmpty());
        assertTrue(store.getInvalidEntities().get(ResourceTypes.POLICY).containsKey("policies/platform/loose"));
    }

    private static final String CAP = """
            { "kind": "cap", "quantity": "cost", "object": "*", "per": ["subject"], "cost": { "month": 500 } }
            """;
    private static final String CAP_ASSIGNMENT = """
            { "policy": "cap", "costObject": "IMF", "attachedTo": "%s",
              "subject": [ { "source": "sub", "function": "EQUAL", "targets": ["alice"] } ] }
            """;

    @Test
    void testAttachedCapOfMissingHostIsSkipped() {
        stubStored(ResourceTypes.POLICY, "grant", GRANT);
        stubStored(ResourceTypes.POLICY, "cap", CAP);
        stubStored(ResourceTypes.POLICY_ASSIGNMENT, "IMF/host", ASSIGNMENT.formatted("grant", "IMF"));
        stubStored(ResourceTypes.POLICY_ASSIGNMENT, "IMF/cap-1", CAP_ASSIGNMENT.formatted("IMF/host"));
        stubStored(ResourceTypes.POLICY_ASSIGNMENT, "IMF/cap-2", CAP_ASSIGNMENT.formatted("IMF/gone"));

        MergedConfigStore store = initStore(MergedConfigStore.MODE_SKIP);

        assertEquals(List.of("IMF/cap-1", "IMF/host"), store.get().getPolicyAssignments().keySet().stream().sorted().toList());
        assertEquals(List.of("IMF/cap-1"), store.get().getCostObjectIndex().getAttachedCaps("IMF/host").stream().map(BudgetInstance::id).toList());
        assertTrue(store.getInvalidEntities().get(ResourceTypes.POLICY_ASSIGNMENT).containsKey("policy_assignments/platform/IMF/cap-2"));
    }

    @Test
    void testCapsAttachedToCapsAndAttachedBudgetsAreSkipped() {
        stubStored(ResourceTypes.POLICY, "grant", GRANT);
        stubStored(ResourceTypes.POLICY, "cap", CAP);
        stubStored(ResourceTypes.POLICY_ASSIGNMENT, "IMF/cap-1", CAP_ASSIGNMENT.formatted("IMF/cap-2"));
        stubStored(ResourceTypes.POLICY_ASSIGNMENT, "IMF/cap-2", CAP_ASSIGNMENT.formatted("IMF/cap-1"));
        stubStored(ResourceTypes.POLICY_ASSIGNMENT, "IMF/bad", ASSIGNMENT.formatted("grant", "IMF").replace("{ \"policy\"", "{ \"attachedTo\": \"IMF/x\", \"policy\""));

        MergedConfigStore store = initStore(MergedConfigStore.MODE_SKIP);

        assertTrue(store.get().getPolicyAssignments().isEmpty());
        assertEquals(3, store.getInvalidEntities().get(ResourceTypes.POLICY_ASSIGNMENT).size());
    }

    @Test
    void testCapInReservedFolderIsSkipped() {
        stubStored(ResourceTypes.POLICY, "caps/p", GRANT);

        MergedConfigStore store = initStore(MergedConfigStore.MODE_SKIP);

        assertTrue(store.get().getPolicies().isEmpty());
        assertTrue(store.getInvalidEntities().get(ResourceTypes.POLICY).containsKey("policies/platform/caps/p"));
    }

    @Test
    void testSelfApplyingCapWithoutCostObjectKeepsItsPlace() {
        String everyone = "\"subject\": [ { \"source\": \"sub\", \"function\": \"TRUE\" } ], \"per\"";
        stubStored(ResourceTypes.POLICY, "company", CAP.replace("\"per\"", everyone));
        stubStored(ResourceTypes.POLICY, "IMF/misplaced", CAP.replace("\"per\"", everyone));

        MergedConfigStore store = initStore(MergedConfigStore.MODE_SKIP);

        assertEquals(List.of("company"), List.copyOf(store.get().getPolicies().keySet()));
        assertEquals(1, store.get().getCostObjectIndex().getUnscopedCaps().size());
        assertTrue(store.getInvalidEntities().get(ResourceTypes.POLICY).containsKey("policies/platform/IMF/misplaced"));
    }

    @Test
    void testPolicyNamingMissingPackageIsSkippedAndItsAssignmentsDangle() {
        stubStored(ResourceTypes.POLICY, "eng", PACKAGE_GRANT);
        stubStored(ResourceTypes.POLICY_ASSIGNMENT, "IMF/a-1", ASSIGNMENT.formatted("eng", "IMF"));

        MergedConfigStore store = initStore(MergedConfigStore.MODE_SKIP);

        assertTrue(store.get().getPolicies().isEmpty());
        assertTrue(store.get().getPolicyAssignments().isEmpty());
        InvalidEntityRecord record = store.getInvalidEntities().get(ResourceTypes.POLICY).get("policies/platform/eng");
        assertNotNull(record);
        assertEquals("Package 'learning' does not exist", record.getValidationWarnings().get(0).getMessage());
    }

    @Test
    void testPolicyNamingMissingPackageAbortsRebuildInAbortMode() {
        stubStored(ResourceTypes.POLICY, "eng", PACKAGE_GRANT);

        InvalidEntityException error = assertThrows(InvalidEntityException.class, () -> initStore(MergedConfigStore.MODE_ABORT));

        assertEquals(ResourceTypes.POLICY, error.getType());
        assertEquals("eng", error.getMapKey());
    }

    @Test
    void testInvalidPackageIsSkippedInSkipMode() {
        stubStored(ResourceTypes.PACKAGE, "learning", "{ \"deployments\": [\"@other\"] }");

        MergedConfigStore store = initStore(MergedConfigStore.MODE_SKIP);

        assertTrue(store.get().getPackages().isEmpty());
        assertTrue(store.getInvalidEntities().get(ResourceTypes.PACKAGE).containsKey("packages/platform/learning"));
    }

    @Test
    void testPackageEditRescopesItsPolicies() {
        MergedConfigStore store = initStore(MergedConfigStore.MODE_ABORT);
        applyReplica(store, ResourceTypes.PACKAGE, "learning", ResourceEvent.Action.CREATE, LEARNING.formatted("\"weak\""));
        applyReplica(store, ResourceTypes.POLICY, "eng", ResourceEvent.Action.CREATE, PACKAGE_GRANT);
        applyReplica(store, ResourceTypes.POLICY_ASSIGNMENT, "IMF/a-1", ResourceEvent.Action.CREATE, ASSIGNMENT.formatted("eng", "IMF"));

        BudgetInstance before = store.get().getCostObjectIndex().getInstances("IMF").get(0);
        assertTrue(before.covered().contains("weak"));
        assertFalse(before.covered().contains("medium"));
        assertFalse(before.covered().contains("@learning"));

        applyReplica(store, ResourceTypes.PACKAGE, "learning", ResourceEvent.Action.UPDATE, LEARNING.formatted("\"weak\", \"medium\""));

        BudgetInstance after = store.get().getCostObjectIndex().getInstances("IMF").get(0);
        assertTrue(after.covered().contains("medium"));
        assertEquals("\"@learning\"", ProxyUtil.MAPPER.valueToTree(after.policy().getObject()).toString());
        verify(vertx, never()).setTimer(anyLong(), any());
    }

    @Test
    void testPackageWriteRequestsRebuildWhenPoliciesWereSkipped() {
        stubStored(ResourceTypes.POLICY, "eng", PACKAGE_GRANT);
        MergedConfigStore store = initStore(MergedConfigStore.MODE_SKIP);
        assertTrue(store.get().getPolicies().isEmpty());

        applyReplica(store, ResourceTypes.PACKAGE, "learning", ResourceEvent.Action.CREATE, LEARNING.formatted("\"weak\""));

        assertTrue(store.get().getPackages().containsKey("learning"));
        verify(vertx).setTimer(anyLong(), any());
    }

    @Test
    void testRebuildLeavesOtherManagedTypesEmptyWhenNoneStored() {
        stubStored(ResourceTypes.POLICY, "grant", GRANT);

        MergedConfigStore store = initStore(MergedConfigStore.MODE_ABORT);

        assertTrue(store.get().getModels().isEmpty());
        assertTrue(store.get().getRoles().isEmpty());
        assertTrue(store.get().getKeys().isEmpty());
    }

    private void stubStored(ResourceTypes type, String path, String body) {
        List<Pair<ResourceItemMetadata, String>> items = storedByType.computeIfAbsent(type, key -> new ArrayList<>());
        items.add(Pair.of(new ResourceItemMetadata(descriptor(type, path)), body));
        lenient().when(resourceService.listResources(argThat(folder -> folder != null && folder.getType() == type), any()))
                .thenReturn(items);
    }

    private MergedConfigStore initStore(String onInvalidEntity) {
        Config file = new Config();
        file.setModels(new LinkedHashMap<>());
        file.setInterceptors(new LinkedHashMap<>());
        file.setRoles(new HashMap<>());
        file.setKeys(new HashMap<>());
        file.setRoutes(new LinkedHashMap<>());
        file.setApplicationTypeSchemas(new LinkedHashMap<>());
        file.setApplications(new HashMap<>());
        file.setToolsets(new LinkedHashMap<>());
        lenient().when(fileConfigStore.get()).thenReturn(file);
        MergedConfigStore store = new MergedConfigStore(
                vertx, taskExecutor, resourceService, apiKeyStore, new PlatformEntityLocationStrategy(),
                secretFieldProcessor, lockService, onInvalidEntity, false, "pod-this", PluginRegistry.EMPTY,
                externalServiceService, resourceAuthSettingsEncryptionService, Mockito.mock(BackgroundOperationTracer.class));
        store.init(fileConfigStore);
        return store;
    }

    private void applyReplica(MergedConfigStore store, ResourceTypes type, String path, ResourceEvent.Action action, String body) {
        ResourceDescriptor descriptor = descriptor(type, path);
        lenient().when(resourceService.getResourceWithMetadata(descriptor, EtagHeader.ANY)).thenReturn(stored(descriptor, body));
        store.applyReplicaEvent(descriptor, action, null);
    }

    private static ResourceDescriptor descriptor(ResourceTypes type, String path) {
        return ResourceDescriptorFactory.fromDecoded(type, ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION, path);
    }

    private static List<String> instanceIds(Config config, String costObject) {
        return config.getCostObjectIndex().getInstances(costObject).stream().map(BudgetInstance::id).sorted().toList();
    }

    private double skipCount(ResourceTypes type) {
        Counter counter = meterRegistry.find("dial_config_skip_events_total")
                .tag("type", type.urlSegment()).tag("reason", "validation_error").counter();
        return counter == null ? 0 : counter.count();
    }

    private static Pair<ResourceItemMetadata, String> stored(ResourceDescriptor descriptor, String body) {
        if (body == null) {
            return null;
        }
        ResourceItemMetadata metadata = new ResourceItemMetadata(descriptor);
        metadata.setCreatedAt(1_700_000_000_000L);
        return Pair.of(metadata, body);
    }
}
