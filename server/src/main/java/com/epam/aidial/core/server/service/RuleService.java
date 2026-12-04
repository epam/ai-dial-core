package com.epam.aidial.core.server.service;

import com.epam.aidial.core.config.Rule;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.Publication;
import com.epam.aidial.core.server.security.RuleMatcher;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.data.MetadataBase;
import com.epam.aidial.core.storage.data.ResourceFolderMetadata;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import com.epam.aidial.core.storage.util.EtagHeader;
import com.fasterxml.jackson.core.type.TypeReference;
import org.apache.commons.lang3.tuple.Pair;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

public class RuleService {

    private static final String RULES_NAME = "rules";

    private static final TypeReference<Map<String, List<Rule>>> RULES_TYPE = new TypeReference<>() {
    };

    private static final ResourceDescriptor PUBLIC_RULES = ResourceDescriptorFactory.fromDecoded(
            ResourceTypes.RULES, ResourceDescriptor.PUBLIC_BUCKET, ResourceDescriptor.PUBLIC_LOCATION, RULES_NAME);

    /**
     * Key is updated time from the metadata. Value is decoded map (folder path, list of rules).
     */
    private final AtomicReference<Pair<Long, Map<String, List<Rule>>>> cachedRules = new AtomicReference<>();

    private final ResourceService resources;

    public RuleService(ResourceService resourceService) {
        this.resources = resourceService;
    }

    public void storeRules(Publication publication) {
        List<Rule> rules = publication.getRules();
        if (rules != null) {
            storeRules(publication.getTargetFolder(), rules);
        }
    }

    public void storeRules(String targetFolder, List<Rule> rules) {
        resources.computeResource(PUBLIC_RULES, body -> {
            Map<String, List<Rule>> rulesMap = decodeRules(body);
            List<Rule> previous = rulesMap.put(targetFolder, rules);
            return (rules.equals(previous)) ? body : encodeRules(rulesMap);
        });
    }

    /**
     * Removes the rules of the folder and of every folder below it.
     *
     * @param folder a folder of the shared space
     */
    public void removeRulesUnder(ResourceDescriptor folder) {
        String prefix = ruleUrl(folder);
        resources.computeResource(PUBLIC_RULES, body -> {
            Map<String, List<Rule>> rulesMap = decodeRules(body);
            return rulesMap.keySet().removeIf(key -> key.startsWith(prefix)) ? encodeRules(rulesMap) : body;
        });
    }

    public Map<String, List<Rule>> listRules(ResourceDescriptor resource) {
        if (!resource.isFolder() || !resource.isPublic()) {
            throw new IllegalArgumentException("Bad rule url: " + resource.getUrl());
        }

        Map<String, List<Rule>> rules = getCachedRules();
        Map<String, List<Rule>> result = new TreeMap<>();

        while (resource != null) {
            String url = ruleUrl(resource);
            List<Rule> list = rules.get(url);
            resource = resource.getParent();

            if (list != null) {
                result.put(url, list);
            }
        }

        return result;
    }

    public Set<ResourceDescriptor> getAllowedPublicResources(
            ProxyContext context, Set<ResourceDescriptor> resources) {
        resources = resources.stream()
                .filter(ResourceDescriptor::isPublic)
                .collect(Collectors.toUnmodifiableSet());

        if (resources.isEmpty()) {
            return Set.of();
        }

        Map<String, List<Rule>> rules = getCachedRules();
        Map<String, Boolean> cache = new HashMap<>();
        for (ResourceDescriptor resource : resources) {
            evaluate(context, resource, rules, cache);
        }

        return resources.stream()
                .filter(resource -> {
                    resource = resource.isFolder() ? resource : resource.getParent();
                    return resource == null || cache.get(ruleUrl(resource));
                })
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * The folders strictly below a public folder whose own rules the caller does not match; {@link #getAllowedPublicResources}
     * decides the folder itself and the folders above it.
     */
    public Set<ResourceDescriptor> listForbiddenFoldersBelow(ProxyContext context, ResourceDescriptor folder) {
        String prefix = ruleUrl(folder);
        String group = folder.getType().group() + ResourceDescriptor.PATH_SEPARATOR;
        return getCachedRules().entrySet().stream()
                .filter(entry -> entry.getKey().startsWith(prefix) && !entry.getKey().equals(prefix))
                .filter(entry -> !RuleMatcher.match(context, entry.getValue()))
                .flatMap(entry -> folderOf(group + entry.getKey()).stream())
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * Empty for a key that names no folder, as a rule-only publication may leave: no resource lies there to hide.
     */
    private static Optional<ResourceDescriptor> folderOf(String url) {
        try {
            return Optional.of(ResourceDescriptorFactory.fromPublicUrl(url));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    public void filterForbidden(ProxyContext context, ResourceDescriptor folder, ResourceFolderMetadata metadata) {
        if (!folder.isPublic() || !folder.isFolder()) {
            return;
        }

        Map<String, List<Rule>> rules = getCachedRules();
        Map<String, Boolean> cache = new HashMap<>();
        cache.put(ruleUrl(folder), true);

        List<? extends MetadataBase> filtered = metadata.getItems().stream().filter(item -> {
            ResourceDescriptor resource = ResourceDescriptorFactory.fromPublicUrl(item.getUrl());
            return evaluate(context, resource, rules, cache);
        }).toList();

        metadata.setItems(filtered);
    }

    private Map<String, List<Rule>> getCachedRules() {
        Pair<ResourceItemMetadata, String> resource = resources.getResourceWithMetadata(PUBLIC_RULES, EtagHeader.ANY);
        long key = (resource == null) ? Long.MIN_VALUE : resource.getKey().getUpdatedAt();
        Pair<Long, Map<String, List<Rule>>> current = cachedRules.get();

        if (current == null || current.getKey() != key) {
            Map<String, List<Rule>> decoded = decodeRules(resource == null ? null : resource.getValue());
            Pair<Long, Map<String, List<Rule>>> next = Pair.of(key, decoded);

            cachedRules.compareAndSet(current, next);
            current = next;
        }

        return current.getValue();
    }

    private static boolean evaluate(ProxyContext context,
                                    ResourceDescriptor resource,
                                    Map<String, List<Rule>> rules,
                                    Map<String, Boolean> cache) {

        if (resource != null && !resource.isFolder()) {
            resource = resource.getParent();
        }

        if (resource == null) {
            return true;
        }

        String folderUrl = ruleUrl(resource);
        Boolean evaluated = cache.get(folderUrl);

        if (evaluated != null) {
            return evaluated;
        }

        evaluated = evaluate(context, resource.getParent(), rules, cache);

        if (evaluated) {
            List<Rule> folderRules = rules.get(folderUrl);
            evaluated = folderRules == null || RuleMatcher.match(context, folderRules);
        }

        cache.put(folderUrl, evaluated);
        return evaluated;
    }

    public static String ruleUrl(ResourceDescriptor resource) {
        String prefix = resource.getType().group();
        return resource.getUrl().substring(prefix.length() + 1);
    }

    private static Map<String, List<Rule>> decodeRules(String json) {
        Map<String, List<Rule>> rules = ProxyUtil.convertToObject(json, RULES_TYPE);
        return (rules == null) ? new LinkedHashMap<>() : rules;
    }

    private static String encodeRules(Map<String, List<Rule>> rules) {
        return ProxyUtil.convertToString(rules);
    }
}
