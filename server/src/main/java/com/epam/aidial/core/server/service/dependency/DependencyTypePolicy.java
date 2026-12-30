package com.epam.aidial.core.server.service.dependency;

import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.Interceptor;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.Router;
import com.epam.aidial.core.config.ToolSet;
import com.epam.aidial.core.server.alias.AliasService;
import com.epam.aidial.core.server.security.EntityBucketBinding;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import javax.annotation.Nullable;

/**
 * What the dependency list supports. A type that is not listed is unsupported, so a new resource type starts unsupported and produces
 * no element.
 */
final class DependencyTypePolicy {

    /** What the walk does with a resource of a type. */
    enum Content {
        /** A Deployment: its body is read and its references are followed. */
        EXAMINED,
        /** A schema, a File, a Skill or a Prompt: listed when it exists, its content is never examined. */
        LEAF,
        /** Any other type: not listed, and a reference to it is not followed. */
        UNSUPPORTED
    }

    private record EntityTraits(Class<? extends Deployment> entityClass, Function<Config, Map<String, ? extends Deployment>> entities) {
    }

    /**
     * @param name   the name of the type in the answer and in the log; {@code null} for an unsupported type, which falls back to its URL segment
     * @param isRoot whether a request may name the type as a root: an Application, a Model, an Interceptor, a Router, an Alias and a ToolSet, which are chosen one by one
     *               so that a type the walk reads later is not a root before its access rules are decided
     * @param entity {@code null} unless the content is {@link Content#EXAMINED}
     */
    private record Traits(@Nullable String name, boolean isRoot, Content content, @Nullable EntityTraits entity) {
    }

    private static final Traits UNSUPPORTED = new Traits(null, false, Content.UNSUPPORTED, null);

    private static final EntityTraits APPLICATION_ENTITY = new EntityTraits(Application.class, Config::getApplications);
    private static final EntityTraits MODEL_ENTITY = new EntityTraits(Model.class, Config::getModels);
    private static final EntityTraits INTERCEPTOR_ENTITY = new EntityTraits(Interceptor.class, Config::getInterceptors);
    private static final EntityTraits TOOL_SET_ENTITY = new EntityTraits(ToolSet.class, Config::getToolsets);
    private static final EntityTraits ROUTER_ENTITY = new EntityTraits(Router.class, Config::getRouters);
    private static final EntityTraits ALIAS_ENTITY = new EntityTraits(Alias.class, Config::getAliases);

    private static final Map<ResourceTypes, Traits> TRAITS = Map.ofEntries(
            Map.entry(ResourceTypes.APPLICATION, new Traits("application", true, Content.EXAMINED, APPLICATION_ENTITY)),
            Map.entry(ResourceTypes.MODEL, new Traits("model", true, Content.EXAMINED, MODEL_ENTITY)),
            Map.entry(ResourceTypes.INTERCEPTOR, new Traits("interceptor", true, Content.EXAMINED, INTERCEPTOR_ENTITY)),
            Map.entry(ResourceTypes.TOOL_SET, new Traits("toolset", true, Content.EXAMINED, TOOL_SET_ENTITY)),
            Map.entry(ResourceTypes.ROUTER, new Traits("router", true, Content.EXAMINED, ROUTER_ENTITY)),
            Map.entry(ResourceTypes.ALIAS, new Traits("alias", true, Content.EXAMINED, ALIAS_ENTITY)),
            Map.entry(ResourceTypes.APP_TYPE_SCHEMA, new Traits("application-type-schema", false, Content.LEAF, null)),
            Map.entry(ResourceTypes.CATALOG_SCHEMA, new Traits("catalog-schema", false, Content.LEAF, null)),
            Map.entry(ResourceTypes.FILE, new Traits("file", false, Content.LEAF, null)),
            Map.entry(ResourceTypes.SKILL, new Traits("skill", false, Content.LEAF, null)),
            Map.entry(ResourceTypes.PROMPT, new Traits("prompt", false, Content.LEAF, null)));

    private DependencyTypePolicy() {
    }

    private static Traits resolveTraits(ResourceTypes type) {
        return TRAITS.getOrDefault(type, UNSUPPORTED);
    }

    static ResourceTypes resolveType(ResourceDescriptor descriptor) {
        return (ResourceTypes) descriptor.getType();
    }

    static boolean isRoot(ResourceTypes type) {
        return resolveTraits(type).isRoot();
    }

    /**
     * Whether the walk may follow a resource: its type has a content rule, and it is an entity of the file configuration or lies in
     * {@code platform/} or {@code public/}, in a bucket that the configuration API allows for its type. A folder is a candidate only when it
     * is not the root of a bucket and not in {@code platform/}, which has no folder rules. An alias in {@code public/} is a candidate only directly in
     * {@code aliases/public/}. The stores of a user are not covered: {@link UserAccessPolicy} adds them.
     */
    static boolean isSupported(ResourceDescriptor target) {
        ResourceTypes type = resolveType(target);
        if (FileConfigEntities.isFile(target)) {
            return resolveContent(type) != Content.UNSUPPORTED;
        }
        if (target.isRootFolder() || target.isFolder() && ResourceDescriptor.PLATFORM_LOCATION.equals(target.getBucketLocation())) {
            return false;
        }
        if (type == ResourceTypes.ALIAS && ResourceDescriptor.PUBLIC_LOCATION.equals(target.getBucketLocation()) && !AliasService.isStoredAliasLocation(target)) {
            return false; // a public alias lies directly in aliases/public/: a body in a folder below is no alias
        }
        return isSupportedDependency(type, target.getBucketLocation());
    }

    /**
     * Whether a resource of this type in this location is supported: the type has a content rule, the location is exactly {@code platform/} or
     * {@code public/}, and the bucket binding of the configuration API allows the type in that bucket.
     *
     * @param bucketLocation the decrypted bucket location of the dependency
     */
    static boolean isSupportedDependency(ResourceTypes type, String bucketLocation) {
        if (resolveContent(type) == Content.UNSUPPORTED) {
            return false;
        }
        if (ResourceDescriptor.PLATFORM_LOCATION.equals(bucketLocation)) {
            return isBound(type, ResourceDescriptor.PLATFORM_BUCKET);
        }
        return ResourceDescriptor.PUBLIC_LOCATION.equals(bucketLocation) && isBound(type, ResourceDescriptor.PUBLIC_BUCKET);
    }

    /**
     * The bucket binding of the configuration API ({@link EntityBucketBinding}), checked before a resource is read or probed. It is keyed by
     * the URL segment of the type: {@code schemas} for an application type schema, not its blob group {@code app_type_schemas}.
     */
    static boolean isBound(ResourceTypes type, String bucketName) {
        if (type == ResourceTypes.SKILL) {
            // EntityBucketBinding has no entry for a complex resource; a Skill is bound to the public bucket only
            return ResourceDescriptor.PUBLIC_BUCKET.equals(bucketName);
        }
        return EntityBucketBinding.isAllowed(type.urlSegment(), bucketName);
    }

    static Content resolveContent(ResourceTypes type) {
        return resolveTraits(type).content();
    }

    /** The name in the answer and in the log, such as {@code toolset}; an unsupported type has its URL segment. */
    static String resolveTypeName(ResourceTypes type) {
        String name = resolveTraits(type).name();
        return name == null ? type.urlSegment() : name;
    }

    static List<ResourceTypes> listExaminedTypes() {
        return Arrays.stream(ResourceTypes.values()).filter(type -> resolveContent(type) == Content.EXAMINED).toList();
    }

    /**
     * @return the entity of that name, or {@code null} if there is none or the type has no entity
     */
    @Nullable
    static Deployment findDeployment(Config config, ResourceTypes type, String name) {
        EntityTraits entity = resolveTraits(type).entity();
        return entity == null ? null : entity.entities().apply(config).get(name);
    }

    /**
     * @throws IllegalArgumentException if the type has no entity that the walk binds
     */
    static Class<? extends Deployment> resolveEntityClass(ResourceTypes type) {
        EntityTraits entity = resolveTraits(type).entity();
        if (entity == null) {
            throw new IllegalArgumentException("This type has no entity that the walk binds");
        }
        return entity.entityClass();
    }
}
