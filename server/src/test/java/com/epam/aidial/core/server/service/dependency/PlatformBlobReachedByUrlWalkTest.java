package com.epam.aidial.core.server.service.dependency;

import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.server.config.MergedConfigStore;
import com.epam.aidial.core.server.config.OnInvalidEntity;
import com.epam.aidial.core.server.security.EncryptionService;
import com.epam.aidial.core.server.service.ApplicationSchemaService;
import com.epam.aidial.core.server.service.CatalogSchemaService;
import com.epam.aidial.core.server.service.resource.ComplexResourceService;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;

/**
 * A platform blob in a folder, reached by its URL, with the store and the walker of production: the key under which a skip is recorded is
 * whatever the rebuild writes, not what a test says it writes.
 *
 * <p>The blob {@code team/m} has an interceptor that nothing defines, which the semantic pass of the rebuild skips by the key of the Model, its short
 * name {@code m}. A parse failure is recorded under the path of the blob instead, so the walk looks a skip up under both. The roles of a
 * caller who is not an administrator are those of the entity that the merged configuration holds under the short name, which is a blob's own
 * only when no other blob holds that name.
 */
public class PlatformBlobReachedByUrlWalkTest extends MergedConfigStoreTestSupport {

    private static final String SKIPPED_MODEL_BODY = "{\"type\":\"chat\",\"endpoint\":\"" + BLOB_ENDPOINT + "\",\"interceptors\":[\"missing\"]}";
    private static final String BLOB_URL = "models/platform/team/m";

    @Mock
    private ApplicationSchemaService schemaService;
    @Mock
    private CatalogSchemaService catalogSchemaService;
    @Mock
    private EncryptionService encryptionService;
    @Mock
    private ComplexResourceService complexResourceService;

    private final Map<String, String> stored = new HashMap<>();

    @BeforeEach
    void stubStorageOfTheWalk() {
        lenient().when(resourceService.getResource(any(ResourceDescriptor.class)))
                .thenAnswer(invocation -> stored.get(((ResourceDescriptor) invocation.getArgument(0)).getUrl()));
    }

    private MergedConfigStore storeWithSkippedBlobInFolder() {
        fileConfigIs(new Config());
        stubBlobs(blob(ResourceTypes.MODEL, "team/m", SKIPPED_MODEL_BODY));
        stored.put(BLOB_URL, SKIPPED_MODEL_BODY);
        return newStore(OnInvalidEntity.SKIP);
    }

    private DependencyWalker walkerOver(MergedConfigStore store) {
        return new DependencyWalker(() -> store.getState(), resourceService, schemaService, catalogSchemaService, encryptionService,
                complexResourceService, new DependencyListSettings(DependencyListSettings.DEFAULT_MAX_RESOURCES, DependencyListSettings.DEFAULT_MAX_REFERENCES));
    }

    /** The URLs of what the single root reaches: every node but the root, which is the first. */
    private static List<String> urlsOf(DependencyGraphResponse response) {
        return response.nodes().stream().skip(1).map(DependencyNode::url).toList();
    }

    private List<String> walkFromPlatformRoot(MergedConfigStore store, String reference) {
        stored.put("applications/platform/root", "{\"endpoint\":\"http://root.invalid\",\"dependencies\":[\"" + reference + "\"]}");
        ResourceDescriptor root = platformDescriptor(ResourceTypes.APPLICATION, "root");
        return urlsOf(walkerOver(store).walk(List.of(root), new AdminAccessPolicy(new UserAccessPolicy(targets -> Map.of(), List.of()))));
    }

    @Test
    public void testRebuildRecordsTheSemanticSkipOfBlobInFolderUnderItsShortName() {
        MergedConfigStore store = storeWithSkippedBlobInFolder();

        assertEquals(Set.of("models/platform/m"), store.getInvalidEntities().get(ResourceTypes.MODEL).keySet(),
                "the skip is recorded under the short name, not under the path of the blob");
    }

    @Test
    public void testShortNameOfSkippedBlobInFolderIsNotListed() {
        MergedConfigStore store = storeWithSkippedBlobInFolder();

        assertEquals(List.of(), walkFromPlatformRoot(store, "m"));
    }

    @Test
    public void testUrlOfSkippedBlobInFolderIsNotListedEither() {
        MergedConfigStore store = storeWithSkippedBlobInFolder();

        assertEquals(List.of(), walkFromPlatformRoot(store, BLOB_URL), "as it is not when it is reached by its short name");
    }

    /**
     * Two valid blobs of one short name lie in different folders, and the merged configuration holds one entity under that name. The roles that
     * the policy checks are the merged entity's, whichever blob the URL names: here the open one, though the URL names the restricted blob.
     */
    @Test
    public void testUserDoesNotGetBlobListedByTheRolesOfAnotherBlobOfTheSameShortName() {
        String openBody = "{\"type\":\"chat\",\"endpoint\":\"http://open.example/v1\"}";
        String restrictedBody = "{\"type\":\"chat\",\"endpoint\":\"http://restricted.example/v1\",\"userRoles\":[\"restricted\"]}";
        fileConfigIs(new Config());
        stubBlobs(blob(ResourceTypes.MODEL, "restricted/m", restrictedBody), blob(ResourceTypes.MODEL, "open/m", openBody));
        stored.put("models/platform/restricted/m", restrictedBody);
        MergedConfigStore store = newStore(OnInvalidEntity.SKIP);
        assertEquals("http://open.example/v1", store.get().getModels().get("m").getEndpoint(),
                "precondition: the merged configuration holds the open blob under the short name");
        stored.put("applications/public/root", "{\"endpoint\":\"http://root.invalid\",\"dependencies\":[\"models/platform/restricted/m\"]}");
        ResourceDescriptor root = ResourceDescriptorFactory.fromDecoded(ResourceTypes.APPLICATION, ResourceDescriptor.PUBLIC_BUCKET,
                ResourceDescriptor.PUBLIC_LOCATION, "root");
        UserAccessPolicy policy = new UserAccessPolicy(targets -> targets.stream()
                .collect(Collectors.toMap(Function.identity(), target -> Set.of(ResourceAccessType.READ))), List.of("user"));

        List<String> urls = urlsOf(walkerOver(store).walk(List.of(root), policy));

        assertEquals(List.of(), urls, "the caller does not hold the role that the blob they named asks for");
    }
}
