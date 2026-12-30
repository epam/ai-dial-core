package com.epam.aidial.core.server.config;

import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.Features;
import com.epam.aidial.core.server.plugin.PluginRegistry;
import com.epam.aidial.core.server.security.ApiKeyStore;
import com.epam.aidial.core.server.validation.ValidationModule;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;

import java.io.BufferedInputStream;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import javax.annotation.Nullable;

@Slf4j
public final class FileConfigStore implements ConfigStore {

    private final JsonMapper jsonMapper;
    private final String[] paths;
    private volatile Config config;
    @Nullable
    private final ApiKeyStore apiKeyStore;
    private final PluginRegistry pluginRegistry;
    private final List<Consumer<Config>> onReloadCallbacks;

    public FileConfigStore(Vertx vertx, JsonObject settings, @Nullable ApiKeyStore apiKeyStore, PluginRegistry pluginRegistry,
                           List<Consumer<Config>> initialOnReloadCallbacks) {
        this.jsonMapper = buildJsonMapper(settings);
        this.apiKeyStore = apiKeyStore;
        this.pluginRegistry = pluginRegistry;
        this.onReloadCallbacks = List.copyOf(initialOnReloadCallbacks);
        this.paths = settings.getJsonArray("files")
                .stream().map(path -> (String) path).toArray(String[]::new);

        long period = settings.getLong("reload");
        load(true);
        vertx.setPeriodic(period, period, event -> load(false));
    }

    @Override
    public Config get() {
        return config;
    }

    @Override
    public Config reload() {
        return load(true);
    }

    @SneakyThrows
    private Config load(boolean fail) {
        try {
            log.debug("Config loading is started");
            Config config = loadConfig();

            ConfigPostProcessor.process(config, apiKeyStore, pluginRegistry);

            this.config = config;
            for (Consumer<Config> callback : onReloadCallbacks) {
                callback.accept(config);
            }
            log.debug("Config loading is completed");
            return config;
        } catch (Throwable e) {
            if (fail) {
                throw e;
            }

            log.warn("Failed to reload config: {}", e.getMessage());
        }
        return null;
    }

    private Config loadConfig() throws Exception {
        JsonNode tree = jsonMapper.createObjectNode();

        for (String path : paths) {
            JsonNode file;
            try (InputStream stream = openStream(path)) {
                // as an update, the way files were read before: an empty file fails, a section repeated in a file merges
                file = jsonMapper.readerForUpdating(jsonMapper.createObjectNode()).readTree(stream);
            }
            renamePluginTypeAlias(file);
            rejectServiceAccounts(file, path);
            tree = jsonMapper.readerForUpdating(tree).readValue(file);
        }

        Config config = jsonMapper.convertValue(tree, Config.class);
        rejectCanonicalShapedKeys(config);
        String keyIdError = KeyValidator.validateFileKeyIds(config.getKeys());
        if (keyIdError != null) {
            throw new IllegalArgumentException(keyIdError);
        }
        return config;
    }

    // Service accounts are written through /v1/service_accounts, with a generated id. Config ignores a field it does not know,
    // so a file that declares them would look as if it had defined accounts that do not exist.
    private static void rejectServiceAccounts(JsonNode file, String path) {
        for (String field : List.of("serviceAccounts", "service_accounts")) {
            if (file.has(field)) {
                throw new IllegalArgumentException("File config '" + path + "' declares '" + field + "', which a file cannot define: "
                        + "service accounts are written through /v1/service_accounts");
            }
        }
    }

    // The deprecated alias of pluginId, renamed in each file before the merge: a base file's type and an overlay's
    // pluginId would otherwise meet in one entry, which does not bind
    private static void renamePluginTypeAlias(JsonNode file) {
        if (file.get("plugins") instanceof ObjectNode plugins) {
            for (JsonNode entry : plugins) {
                if (entry instanceof ObjectNode plugin && plugin.has("type") && !plugin.has("pluginId")) {
                    plugin.set("pluginId", plugin.remove("type"));
                }
            }
        }
    }

    // Canonical-ID shape "{typeSegment}/{bucket}/{name}" is reserved for API-managed entries
    // in the merged config (MergedConfigStore.canonicalId). File map keys with this shape would
    // collide with the API-origin discriminator used by listing/source projections, so reject
    // them at load time rather than carry an ambiguous origin signal downstream.
    private static void rejectCanonicalShapedKeys(Config config) {
        rejectShape("models", config.getModels());
        rejectShape("interceptors", config.getInterceptors());
        rejectShape("roles", config.getRoles());
        rejectShape("keys", config.getKeys());
        rejectShape("routes", config.getRoutes());
    }

    private static void rejectShape(String typeSegment, Map<String, ?> map) {
        String prefix = typeSegment + "/";
        for (String key : map.keySet()) {
            if (key.startsWith(prefix) && key.indexOf('/', prefix.length()) != -1) {
                throw new IllegalArgumentException(
                        "File config '" + typeSegment + "' key '" + key + "' has the reserved "
                                + "canonical-ID shape '" + typeSegment + "/<bucket>/<name>'. "
                                + "Use a simple name for file-defined entries; canonical IDs are "
                                + "reserved for API-managed entries via the Configuration API.");
            }
        }
    }

    @SneakyThrows
    private static InputStream openStream(String path) {
        try {
            return new BufferedInputStream(new FileInputStream(path));
        } catch (FileNotFoundException e) {
            InputStream stream = ConfigStore.class.getClassLoader().getResourceAsStream(path);
            if (stream == null) {
                throw new FileNotFoundException("File not found: " + path);
            }
            return stream;
        }
    }

    private JsonMapper buildJsonMapper(JsonObject settings) {
        JsonMapper mapper = JsonMapper.builder()
                .enable(MapperFeature.ACCEPT_CASE_INSENSITIVE_ENUMS)
                .addModule(new ValidationModule())
                .build();

        boolean overwriteArrays = settings
                .getJsonObject("jsonMergeStrategy", new JsonObject())
                .getBoolean("overwriteArrays", false);

        mapper.configOverride(ArrayNode.class)
                .setMergeable(!overwriteArrays);

        return mapper;
    }
}
