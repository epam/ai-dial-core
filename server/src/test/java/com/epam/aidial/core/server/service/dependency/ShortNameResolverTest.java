package com.epam.aidial.core.server.service.dependency;

import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Interceptor;
import com.epam.aidial.core.server.config.ConfigState;
import com.epam.aidial.core.server.config.MergedConfigStore;
import com.epam.aidial.core.server.config.PlatformBlobPaths;
import com.epam.aidial.core.server.service.dependency.ShortNameResolution.Origin;
import com.epam.aidial.core.server.service.dependency.ShortNameResolution.Outcome;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The short-name resolver reports where a deployment name comes from (file, platform, skipped, not found or unknown) from the signals of a
 * real {@link MergedConfigStore}, which holds the platform blob paths that its rebuild saw. A lag between those paths and the blob
 * storage is set up with {@link #scanningPathsOver}.
 */
public class ShortNameResolverTest extends MergedConfigStoreTestSupport {

    private ShortNameResolution resolve(MergedConfigStore store, String name) {
        return newResolver(store).resolve(name);
    }

    private ShortNameResolution resolve(MergedConfigStore store, PlatformBlobPaths paths, String name) {
        return new ShortNameResolver(new ConfigState(store.get(), store.getFileSourcedConfig(), store.getInvalidEntities(), paths)).resolve(name);
    }

    private ShortNameResolution resolve(MergedConfigStore store, ResourceTypes type, String name) {
        return newResolver(store).resolve(type, name);
    }

    private ShortNameResolution resolveWithoutFileConfiguration(MergedConfigStore store, String name) {
        return new ShortNameResolver(new ConfigState(store.get(), null, store.getInvalidEntities(), store.getState().platformBlobPaths())).resolve(name);
    }

    private ShortNameResolution resolveInterceptor(MergedConfigStore store, String name) {
        return newResolver(store).resolveInterceptor(name);
    }

    private ShortNameResolver newResolver(MergedConfigStore store) {
        return new ShortNameResolver(new ConfigState(store.get(), store.getFileSourcedConfig(), store.getInvalidEntities(),
                store.getState().platformBlobPaths()));
    }

    private static void assertFound(ShortNameResolution result, ResourceTypes type, Origin origin) {
        assertEquals(Outcome.FOUND, result.outcome());
        assertEquals(type, result.type());
        assertEquals(origin, result.origin());
    }

    private static void assertOriginUnknown(ShortNameResolution result) {
        assertEquals(Outcome.ORIGIN_UNKNOWN, result.outcome());
        assertNull(result.origin(), "no origin is claimed when the signals do not establish one");
    }

    @Test
    public void testFileOnlyEntityIsFileOrigin() {
        fileConfigIs(fileConfig(model(FILE_ENDPOINT), "m"));
        stubBlobs();
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);

        ShortNameResolution result = resolve(store, "m");

        assertFound(result, ResourceTypes.MODEL, Origin.FILE);
        assertEquals("m", result.name());
        assertNull(result.blobPath());
    }

    @Test
    public void testPlatformOnlyEntityIsPlatformOrigin() {
        fileConfigIs(new Config());
        stubBlobs(blob(ResourceTypes.MODEL, "m", modelBody(BLOB_ENDPOINT)));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);

        ShortNameResolution result = resolve(store, "m");

        assertFound(result, ResourceTypes.MODEL, Origin.PLATFORM);
    }


    @Test
    public void testPlatformBlobIsPlatformOriginWhileTheStoreHasNoFileConfiguration() {
        fileConfigIs(new Config());
        stubBlobs(blob(ResourceTypes.MODEL, "m", modelBody(BLOB_ENDPOINT)));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);

        ShortNameResolution result = resolveWithoutFileConfiguration(store, "m");

        assertFound(result, ResourceTypes.MODEL, Origin.PLATFORM);
    }

    @Test
    public void testEntityWithoutPlatformBlobIsOriginUnknownWhileTheStoreHasNoFileConfiguration() {
        fileConfigIs(fileConfig(model(FILE_ENDPOINT), "m"));
        stubBlobs();
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);

        assertOriginUnknown(resolveWithoutFileConfiguration(store, "m"));
    }

    @Test
    public void testPlatformModelInFolderIsPlatformOrigin() {
        fileConfigIs(new Config());
        stubBlobs(blob(ResourceTypes.MODEL, "team/m", modelBody(BLOB_ENDPOINT)));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);
        assertTrue(store.get().getModels().containsKey("m"), "precondition: the model is effective under its short name");

        assertFound(resolve(store, "m"), ResourceTypes.MODEL, Origin.PLATFORM);
        assertEquals("team/m", resolve(store, "m").blobPath(), "the result carries the path of the blob, which the name does not give");
    }

    @Test
    public void testNameHeldByBlobsInTwoFoldersIsOriginUnknown() {
        Config merged = fileConfig(model(BLOB_ENDPOINT), "m");
        PlatformBlobPaths paths = scanningPathsOver(blob(ResourceTypes.MODEL, "a/m", modelBody(BLOB_ENDPOINT)),
                blob(ResourceTypes.MODEL, "b/m", modelBody(BLOB_ENDPOINT)));

        ShortNameResolution result = newResolverOver(merged, new Config(), paths).resolve("m");

        assertOriginUnknown(result);
        assertNull(result.blobPath(), "none of the two blobs is chosen");
    }


    @Test
    public void testPlatformRouterIsPlatformOrigin() {
        fileConfigIs(new Config());
        stubBlobs(blob(ResourceTypes.ROUTER, "team/r", routerBody()));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);

        ShortNameResolution result = resolve(store, "r");

        assertFound(result, ResourceTypes.ROUTER, Origin.PLATFORM);
        assertEquals("team/r", result.blobPath(), "a Router in a folder is found by its short name, as a Model is");
    }

    @Test
    public void testRouterOfTheFileConfigurationIsFileOrigin() {
        fileConfigIs(fileConfig(router(), "r"));
        stubBlobs();
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);

        ShortNameResolution result = resolve(store, "r");

        assertFound(result, ResourceTypes.ROUTER, Origin.FILE);
        assertNull(result.blobPath());
    }

    @Test
    public void testSkippedRouterIsSkipped() {
        fileConfigIs(new Config());
        stubBlobs(blob(ResourceTypes.ROUTER, "r", "{\"baseUrl\":\"http://router.example\",\"endpoint\":\"http://x\"}"));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);

        assertEquals(Outcome.SKIPPED, resolve(store, "r").outcome(), "a Router that declares an endpoint is skipped as invalid");
    }

    @Test
    public void testLookupByTypeIgnoresAnotherTypeThatHoldsTheName() {
        fileConfigIs(new Config());
        stubBlobs(blob(ResourceTypes.MODEL, "m", modelBody(BLOB_ENDPOINT)));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);

        assertFound(resolve(store, ResourceTypes.MODEL, "m"), ResourceTypes.MODEL, Origin.PLATFORM);
        assertEquals(Outcome.NOT_FOUND, resolve(store, ResourceTypes.ROUTER, "m").outcome(), "the type decides, as for the link of a Router");
    }

    @Test
    public void testPlatformAliasIsPlatformOrigin() {
        fileConfigIs(new Config());
        stubBlobs(blob(ResourceTypes.ALIAS, "team/a", aliasBody()));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);

        ShortNameResolution result = resolve(store, "a");

        assertFound(result, ResourceTypes.ALIAS, Origin.PLATFORM);
        assertEquals("team/a", result.blobPath(), "an Alias in a folder is found by its short name, as a Model is");
    }

    @Test
    public void testAliasOfTheFileConfigurationIsFileOrigin() {
        fileConfigIs(fileConfig(alias(), "a"));
        stubBlobs();
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);

        ShortNameResolution result = resolve(store, "a");

        assertFound(result, ResourceTypes.ALIAS, Origin.FILE);
        assertNull(result.blobPath());
    }

    @Test
    public void testSkippedAliasIsSkipped() {
        fileConfigIs(new Config());
        stubBlobs(blob(ResourceTypes.ALIAS, "a", "{\"target\":{\"path\":\"aliases/other\"}}"));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);

        assertEquals(Outcome.SKIPPED, resolve(store, "a").outcome(), "an alias that targets an alias is skipped as invalid");
    }

    @Test
    public void testNameThatOnlyPublicAliasWouldHoldIsNotFound() {
        fileConfigIs(new Config());
        stubBlobs();
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);

        assertEquals(Outcome.NOT_FOUND, resolve(store, "fast").outcome(), "a public alias is a stored resource that the merged configuration does not hold");
    }

    @Test
    public void testSkippedModelInFolderIsSkipped() {
        fileConfigIs(new Config());
        String body = "{\"type\":\"chat\",\"endpoint\":\"" + BLOB_ENDPOINT + "\",\"interceptors\":[\"missing\"]}";
        stubBlobs(blob(ResourceTypes.MODEL, "team/m", body));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);

        assertEquals(Outcome.SKIPPED, resolve(store, "m").outcome(), "the skipped record of the blob in the folder is found");
    }

    @Test
    public void testPlatformBlobWinsOverFileEntityForEveryShortNameType() {
        Config file = new Config();
        file.setApplications(new LinkedHashMap<>(Map.of("an-app", appWithEndpoint(FILE_ENDPOINT))));
        Interceptor interceptor = new Interceptor();
        interceptor.setEndpoint(FILE_ENDPOINT);
        file.setInterceptors(new LinkedHashMap<>(Map.of("an-interceptor", interceptor)));
        fileConfigIs(file);
        stubBlobs(blob(ResourceTypes.APPLICATION, "an-app", "{\"endpoint\": \"" + BLOB_ENDPOINT + "\"}"),
                blob(ResourceTypes.INTERCEPTOR, "an-interceptor", "{\"endpoint\": \"" + BLOB_ENDPOINT + "\"}"));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);

        for (Object[] expected : new Object[][] {{"an-app", ResourceTypes.APPLICATION},
                {"an-interceptor", ResourceTypes.INTERCEPTOR}}) {
            ShortNameResolution result = resolve(store, (String) expected[0]);

            assertFound(result, (ResourceTypes) expected[1], Origin.PLATFORM);
        }
    }

    @Test
    public void testUnparsableBlobOverFileEntityStillResolvesAsFile() {
        fileConfigIs(fileConfig(model(FILE_ENDPOINT), "m"));
        stubBlobs(blob(ResourceTypes.MODEL, "m", "{ this is not json "));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);

        ShortNameResolution result = resolve(store, "m");

        assertFound(result, ResourceTypes.MODEL, Origin.FILE);
    }

    @Test
    public void testSkippedApplicationOfTheSameNameDoesNotHideTheFileModel() {
        fileConfigIs(fileConfig(model(FILE_ENDPOINT), "shared"));
        stubBlobs(blob(ResourceTypes.APPLICATION, "shared", applicationBody(BLOB_ENDPOINT)));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);

        ShortNameResolution result = resolve(store, "shared");

        assertFound(result, ResourceTypes.MODEL, Origin.FILE);
    }

    @Test
    public void testFileInstanceWithValidBlobAndNoSkippedRecordIsPlatformOrigin() {
        fileConfigIs(fileConfig(model(FILE_ENDPOINT), "m"));
        stubBlobs();
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);

        ShortNameResolution result = resolve(store, scanningPathsOver(blob(ResourceTypes.MODEL, "m", modelBody(BLOB_ENDPOINT))), "m");

        assertFound(result, ResourceTypes.MODEL, Origin.PLATFORM);
    }

    @Test
    public void testPlatformEntityWhoseBlobIsGoneIsOriginUnknown() {
        fileConfigIs(new Config());
        stubBlobs(blob(ResourceTypes.MODEL, "m", modelBody(BLOB_ENDPOINT)));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);

        assertOriginUnknown(resolve(store, scanningPathsOver(), "m"));
    }

    @Test
    public void testMergedEntityOlderThanFileReloadIsOriginUnknown() {
        Config first = fileConfig(model(FILE_ENDPOINT), "m");
        fileConfigIs(first);
        stubBlobs();
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);
        fileConfigIs(fileConfig(model("http://file.example/v2"), "m"));

        assertOriginUnknown(resolve(store, "m"));
    }

    @Test
    public void testSkippedEntityWithNothingHoldingTheNameIsSkipped() {
        fileConfigIs(new Config());
        String body = "{\"type\":\"chat\",\"endpoint\":\"" + BLOB_ENDPOINT + "\",\"interceptors\":[\"missing\"]}";
        stubBlobs(blob(ResourceTypes.MODEL, "m", body));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);

        ShortNameResolution result = resolve(store, "m");

        assertEquals(Outcome.SKIPPED, result.outcome(), "the skipped record wins over the existing blob");
    }

    @Test
    public void testNameThatNothingHoldsAndNothingSkippedIsNotFound() {
        fileConfigIs(fileConfig(model(FILE_ENDPOINT), "m"));
        stubBlobs();
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);

        ShortNameResolution result = resolve(store, "nobody");

        assertEquals(Outcome.NOT_FOUND, result.outcome());
        assertEquals("nobody", result.name());
    }

    @Test
    public void testValidPlatformBlobAbsentFromTheMergedMapIsOriginUnknown() {
        fileConfigIs(new Config());
        stubBlobs();
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);

        assertOriginUnknown(resolve(store, scanningPathsOver(blob(ResourceTypes.APPLICATION, "late", applicationBody(BLOB_ENDPOINT))), "late"));
    }

    @Test
    public void testInterceptorHintLooksOnlyAmongInterceptors() {
        Config file = new Config();
        file.setModels(new LinkedHashMap<>(Map.of("only-model", model(FILE_ENDPOINT))));
        Interceptor interceptor = new Interceptor();
        interceptor.setEndpoint(FILE_ENDPOINT);
        file.setInterceptors(new LinkedHashMap<>(Map.of("only-interceptor", interceptor)));
        fileConfigIs(file);
        stubBlobs();
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);

        assertFound(resolveInterceptor(store, "only-interceptor"), ResourceTypes.INTERCEPTOR, Origin.FILE);
        assertEquals(Outcome.NOT_FOUND, resolveInterceptor(store, "only-model").outcome(),
                "a model of that name is not an interceptor");
        assertFound(resolve(store, "only-model"), ResourceTypes.MODEL, Origin.FILE);
    }

    /** A snapshot that a rebuild would refuse because two types hold the name; only the replica path of a real store can leave it behind. */
    private ShortNameResolver newResolverOver(Config merged, Config file, PlatformBlobPaths paths) {
        return new ShortNameResolver(new ConfigState(merged, file, Map.of(), paths));
    }

    @Test
    public void testNameHeldByTwoDeploymentMapsIsOriginUnknown() {
        Config merged = fileConfig(model(FILE_ENDPOINT), "shared");
        merged.setApplications(new LinkedHashMap<>(Map.of("shared", appWithEndpoint(BLOB_ENDPOINT))));
        Config file = fileConfig(model(FILE_ENDPOINT), "shared");
        PlatformBlobPaths withBlob = scanningPathsOver(blob(ResourceTypes.APPLICATION, "shared", applicationBody(BLOB_ENDPOINT)));

        assertOriginUnknown(newResolverOver(merged, file, withBlob).resolve("shared"));
        assertOriginUnknown(newResolverOver(merged, file, scanningPathsOver()).resolve("shared"));
    }

    @Test
    public void testInterceptorLookupResolvesTheInterceptorWhileAnotherTypeAlsoHoldsTheName() {
        Config merged = fileConfig(model(FILE_ENDPOINT), "shared");
        Interceptor interceptor = new Interceptor();
        interceptor.setEndpoint(BLOB_ENDPOINT);
        merged.setInterceptors(new LinkedHashMap<>(Map.of("shared", interceptor)));
        ShortNameResolver resolver = newResolverOver(merged, fileConfig(model(FILE_ENDPOINT), "shared"),
                scanningPathsOver(blob(ResourceTypes.INTERCEPTOR, "shared", interceptorBody(BLOB_ENDPOINT))));

        assertOriginUnknown(resolver.resolve("shared"));
        assertFound(resolver.resolveInterceptor("shared"), ResourceTypes.INTERCEPTOR, Origin.PLATFORM);
    }

    @Test
    public void testSkippedModelOfAnEarlierTypeDoesNotInfluenceTheApplicationThatHoldsTheName() {
        fileConfigIs(new Config());
        stubBlobs(blob(ResourceTypes.MODEL, "shared", "{ this is not json "),
                blob(ResourceTypes.APPLICATION, "shared", applicationBody(BLOB_ENDPOINT)));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);
        assertTrue(store.get().getApplications().containsKey("shared"), "precondition: the application is effective");
        assertTrue(store.getInvalidEntities().get(ResourceTypes.MODEL).containsKey("models/platform/shared"),
                "precondition: the model is recorded as skipped");

        ShortNameResolution result = resolve(store, "shared");

        assertFound(result, ResourceTypes.APPLICATION, Origin.PLATFORM);
    }
}
