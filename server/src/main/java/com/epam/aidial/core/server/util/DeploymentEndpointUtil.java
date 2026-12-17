package com.epam.aidial.core.server.util;

import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.DeploymentInterface;
import com.epam.aidial.core.config.InterfaceDefinition;
import com.epam.aidial.core.config.InterfaceMode;
import com.epam.aidial.core.config.InterfacePathMapping;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.KnownInterface;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.ModelType;
import com.epam.aidial.core.config.Router;
import com.epam.aidial.core.config.Translator;
import com.epam.aidial.core.config.TranslatorRef;
import com.epam.aidial.core.storage.util.UrlUtil;
import lombok.experimental.UtilityClass;
import org.apache.commons.lang3.Strings;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.annotation.Nullable;

/**
 * Resolves where a request for an interface type is forwarded, and which interface types a deployment
 * advertises. A deployment carries two configuration shapes: the typed {@code interfaces} map, whose
 * {@code base_url} is a root the ingress path is appended to, and the pre-{@code interfaces} {@code endpoint}
 * and {@code responsesEndpoint} fields, which hold a complete url that already carries the route.
 *
 * <p>Within the map, the interface's own {@code base_url} wins over the deployment-level one, and the
 * pre-{@code interfaces} fields are read only for a type the map does not declare.
 *
 * <p>A translated interface is served by a {@code translators} entry the deployment names, so every method
 * answering a url takes the registry — {@code Config.getTranslators()} of the config the deployment came
 * from — and resolves the name on each call rather than reading a copy frozen into the deployment.
 */
@UtilityClass
public class DeploymentEndpointUtil {

    private static final Pattern DEPLOYMENT_SEGMENT =
            Pattern.compile("/deployments/(?<deployment>.+?)/(?<action>completions|chat/completions|embeddings)(?=$|\\?)");

    private static final String OPENAI_RESPONSES_BASE_PATH = "/openai/v1/responses";
    private static final String DECIDE_PATH = "/decide";

    /**
     * The scheme of a base url naming a plugin: {@code dial-plugin://<name>}, optionally followed by a path. It names the plugin
     * wherever Core keeps a url (the synthetic upstream, the analytics row, the logs); no HTTP request is ever sent to it.
     */
    public static final String PLUGIN_URL_PREFIX = "dial-plugin://";

    /**
     * The plugin a {@link #PLUGIN_URL_PREFIX} url names: the text after the scheme up to the next {@code /}, empty when
     * the url names none. Null for any other url, and for null. Cut from the string: a URI gives no host for a name with
     * {@code _}.
     */
    @Nullable
    public String pluginName(@Nullable String url) {
        if (url == null || !url.startsWith(PLUGIN_URL_PREFIX)) {
            return null;
        }
        int slash = url.indexOf('/', PLUGIN_URL_PREFIX.length());
        return url.substring(PLUGIN_URL_PREFIX.length(), slash < 0 ? url.length() : slash);
    }

    /**
     * Whether {@code url} is a {@link #PLUGIN_URL_PREFIX} url, one with a blank name included.
     */
    public boolean isPluginUrl(@Nullable String url) {
        return pluginName(url) != null;
    }

    /**
     * The endpoint a request for the type is sent to, or null when the deployment has nothing serving it —
     * callers answer 503. Doubles as the synthetic upstream id when a deployment declares no upstreams.
     */
    @Nullable
    public String resolveServingEndpoint(Deployment deployment, KnownInterface type, Map<String, Translator> translators) {
        String baseUrl = resolveInterfaceBaseUrl(deployment, type, translators);
        return baseUrl != null ? baseUrl : resolveLegacyEndpoint(deployment, type);
    }

    /**
     * The interface types the listing APIs advertise for the deployment. A {@code interfaces} entry declares
     * its own type; a pre-{@code interfaces} field declares the type matching what the deployment says it is,
     * so {@code endpoint} on a {@code type: embedding} model declares embeddings and chat completions on
     * anything else. Advertising is narrower than serving: {@code endpoint} still serves the whole
     * deployments-POST family whatever it declares.
     *
     * <p>Advertising reads no registry: a translated interface is declared by carrying a translator
     * reference, whether or not the name resolves right now. A reference nothing registers is a serving
     * failure — the request path answers 503 for it — not a listing one, exactly as an application whose
     * backend is missing still lists.
     */
    public boolean isInterfaceDeclared(Deployment deployment, KnownInterface type) {
        DeploymentInterface deploymentInterface = findInterface(deployment, type);
        if (deploymentInterface != null && deploymentInterface.getMode() == InterfaceMode.TRANSLATOR) {
            return deploymentInterface.getTranslator() != null;
        }
        if (deploymentInterface != null && passthroughBaseUrl(deployment, deploymentInterface) != null) {
            return true;
        }
        if (resolveLegacyEndpoint(deployment, type) == null) {
            return false;
        }
        return switch (type) {
            case InterfaceType.OPENAI_CHAT_COMPLETIONS -> !isEmbeddingModel(deployment);
            case InterfaceType.OPENAI_EMBEDDINGS -> isEmbeddingModel(deployment);
            case InterfaceType.OPENAI_RESPONSES -> true;
            case InterfaceType.ANTHROPIC_MESSAGES -> false;
            case InterfaceDefinition definition -> false;
        };
    }

    /**
     * Whether the {@code interfaces} map contributes a servable type — an entry carrying a translator
     * reference or a url of its own, the deployment-level {@code baseUrl} included, or one whose type a
     * legacy field also serves. The map alone: a deployment routing only through legacy fields has no
     * such interface, and an entry resolving to nothing is not one — the request path answers 503 for
     * that same shape.
     */
    public boolean hasRoutingInterface(Deployment deployment) {
        for (KnownInterface type : KnownInterface.values()) {
            if (findInterface(deployment, type) != null && isInterfaceDeclared(deployment, type)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The absolute uri a deployments-POST request is forwarded to. Under {@code interfaces} that is the
     * ingress path appended to the base url, with the {@code /deployments/{id}/} segment rewritten to the
     * name the deployment is called by. A pre-{@code interfaces} endpoint is a complete url that already
     * carries the route, so the ingress path plays no part in it — only the query is carried over.
     *
     * @param ingressPath the inbound request path, without the query
     * @param query       the inbound query string, or null when absent
     */
    public String resolveRequestUri(Deployment deployment, KnownInterface type, Map<String, Translator> translators,
                                    String ingressPath, @Nullable String query) {
        String baseUrl = resolveInterfaceBaseUrl(deployment, type, translators);
        String uri;
        if (baseUrl == null) {
            uri = resolveLegacyEndpoint(deployment, type);
        } else {
            InterfacePathMapping pathMapping = type instanceof InterfaceType builtIn ? findRequestPathMapping(builtIn, ingressPath) : null;
            String template = findOverridePath(deployment, type, overridePathKey(type, pathMapping, ingressPath));
            boolean idApplicable = pathMapping != null && pathMapping.isIdApplicable();
            uri = template != null
                    ? baseUrl + leadingSlash(PathTemplateUtil.render(template, resolveDeploymentName(deployment),
                            idApplicable ? deployment.getName() : null))
                    : baseUrl + rewriteDeploymentName(ingressPath, resolveDeploymentName(deployment));
        }
        return query == null ? uri : uri + "?" + query;
    }

    /**
     * The absolute uri a Responses API item operation (get/delete/cancel, and the background poll) is
     * forwarded to, or null when nothing serves the type. An {@code overridePaths} template for the
     * operation replaces the whole path under the base url; otherwise the id and the operation's suffix
     * are appended to {@link #resolveResponsesBaseUri}. {@code responseId} is the id of this hop: the
     * upstream response id toward the provider, the dial one toward an interceptor.
     */
    @Nullable
    public String resolveResponseItemUri(Deployment deployment, Map<String, Translator> translators,
                                         InterfacePathMapping pathMapping, String responseId, @Nullable String query) {
        String baseUrl = resolveInterfaceBaseUrl(deployment, InterfaceType.OPENAI_RESPONSES, translators);
        String template = baseUrl == null ? null : findOverridePath(deployment, InterfaceType.OPENAI_RESPONSES, pathMapping.getValue());
        String uri;
        if (template != null) {
            uri = baseUrl + leadingSlash(PathTemplateUtil.render(template, resolveDeploymentName(deployment), responseId));
        } else {
            String responsesBaseUri = resolveResponsesBaseUri(deployment, translators);
            uri = responsesBaseUri == null ? null : responsesBaseUri + "/" + responseId + itemOperationSuffix(pathMapping);
        }
        return uri == null || query == null ? uri : uri + "?" + query;
    }

    /**
     * The absolute uri of a response item served by this Core itself, for {@code localBaseUrl} such as
     * {@code http://localhost:8080}. The trailing slash of the base is dropped and {@code responseId} is
     * escaped to stay inside one path segment.
     */
    public String resolveLocalResponseItemUri(String localBaseUrl, String responseId) {
        return Strings.CS.removeEnd(localBaseUrl, "/")
                + OPENAI_RESPONSES_BASE_PATH + "/" + UrlUtil.encodePathSegment(responseId);
    }

    /**
     * The Responses API base uri for the deployment. Callers append their own suffix and query, which is why
     * this cannot go through {@link #resolveRequestUri} — that one drops the ingress path in the
     * pre-{@code interfaces} flow, and an item operation still has to hang {@code /{id}/cancel} off the
     * legacy {@code responsesEndpoint}.
     */
    public String resolveResponsesBaseUri(Deployment deployment, Map<String, Translator> translators) {
        String baseUrl = resolveInterfaceBaseUrl(deployment, InterfaceType.OPENAI_RESPONSES, translators);
        // a pre-interfaces endpoint is a complete url that already carries the route, so nothing is appended
        return baseUrl != null
                ? baseUrl + OPENAI_RESPONSES_BASE_PATH
                : resolveLegacyEndpoint(deployment, InterfaceType.OPENAI_RESPONSES);
    }

    /**
     * How the deployment serves the type. Both an interface declaring no {@code mode} and a type served by
     * a pre-{@code interfaces} endpoint are {@link InterfaceMode#PASSTHROUGH}.
     */
    public InterfaceMode resolveMode(Deployment deployment, KnownInterface type) {
        DeploymentInterface deploymentInterface = findInterface(deployment, type);
        InterfaceMode mode = deploymentInterface == null ? null : deploymentInterface.getMode();
        return mode == null ? InterfaceMode.PASSTHROUGH : mode;
    }

    /**
     * The {@code plugins} entry serving the type, or null when an HTTP url or nothing serves it: the name in the plugin
     * url the entry resolves to, its own {@code base_url}, the deployment-level {@code baseUrl} or its translator's. A
     * name is returned whether or not an entry by that name exists: the request finds that out when it calls the plugin.
     */
    @Nullable
    public String resolvePlugin(Deployment deployment, KnownInterface type, Map<String, Translator> translators) {
        DeploymentInterface deploymentInterface = findInterface(deployment, type);
        return deploymentInterface == null ? null : pluginName(resolveBaseUrl(deployment, deploymentInterface, translators));
    }

    /**
     * Whether Core asks the router which deployment serves the type: the router is in decision mode and declares it.
     */
    public boolean decides(Router router, KnownInterface type) {
        return router.getMode() == Router.Mode.DECISION && findInterface(router, type) != null;
    }

    /**
     * Where a decision router is asked about the type: the interface's {@code base_url}, or the router's
     * {@code baseUrl} when it declares none, followed by {@code /decide}.
     */
    public String resolveDecideUri(Router router, KnownInterface type) {
        return resolveInterfaceBaseUrl(router, type, Map.of()) + DECIDE_PATH;
    }

    /**
     * The base url serving the type, trailing slash stripped, or null when the type is not in the
     * {@code interfaces} map or nothing declares a url for it. A deployment-level {@code baseUrl} on its
     * own serves nothing — an interface has to be declared to claim it.
     */
    @Nullable
    private String resolveInterfaceBaseUrl(Deployment deployment, KnownInterface type, Map<String, Translator> translators) {
        DeploymentInterface deploymentInterface = findInterface(deployment, type);
        if (deploymentInterface == null) {
            return null;
        }
        String baseUrl = resolveBaseUrl(deployment, deploymentInterface, translators);
        if (baseUrl == null) {
            return null;
        }
        return baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    /**
     * The url the entry is served by. A translated interface is served by its translator and by nothing
     * else — {@code mode} decides this, so that what a request is routed to and what it is charged for can
     * never disagree — while a pass-through one takes its own {@code base_url}, or the deployment-level {@code baseUrl}
     * when it declares none. Any of these may be a {@link #PLUGIN_URL_PREFIX} url. The translator reference is resolved against the registry on each call, never from a copy
     * held by the deployment.
     */
    @Nullable
    private String resolveBaseUrl(Deployment deployment, DeploymentInterface deploymentInterface, Map<String, Translator> translators) {
        if (deploymentInterface.getMode() == InterfaceMode.TRANSLATOR) {
            TranslatorRef translator = deploymentInterface.getTranslator();
            Translator definition = translator == null ? null : translator.resolve(translators);
            return definition == null ? null : definition.getBaseUrl();
        }
        return passthroughBaseUrl(deployment, deploymentInterface);
    }

    @Nullable
    private String passthroughBaseUrl(Deployment deployment, DeploymentInterface deploymentInterface) {
        return deploymentInterface.getBaseUrl() != null ? deploymentInterface.getBaseUrl() : deployment.getBaseUrl();
    }

    private String itemOperationSuffix(InterfacePathMapping pathMapping) {
        return switch (pathMapping) {
            case GET_OPENAI_RESPONSES_BY_ID, DELETE_OPENAI_RESPONSES_BY_ID -> "";
            case POST_OPENAI_RESPONSES_CANCEL -> "/cancel";
            default -> throw new IllegalArgumentException("Not a response item operation: " + pathMapping);
        };
    }

    /**
     * The override key the ingress request maps to, or null for the one deployments-POST action with no
     * key of its own — the legacy {@code /completions}. The anthropic paths carry no deployment segment,
     * so the path itself picks between messages and count_tokens.
     */
    @Nullable
    private InterfacePathMapping findRequestPathMapping(InterfaceType type, String ingressPath) {
        return switch (type) {
            case OPENAI_CHAT_COMPLETIONS -> isChatCompletionsPath(ingressPath)
                    ? InterfacePathMapping.POST_AZURE_OPENAI_CHAT_COMPLETIONS
                    : null;
            case OPENAI_EMBEDDINGS -> InterfacePathMapping.POST_AZURE_OPENAI_EMBEDDINGS;
            case OPENAI_RESPONSES -> InterfacePathMapping.POST_OPENAI_RESPONSES;
            case ANTHROPIC_MESSAGES -> ingressPath.endsWith("/count_tokens")
                    ? InterfacePathMapping.POST_ANTHROPIC_MESSAGES_COUNT_TOKENS
                    : InterfacePathMapping.POST_ANTHROPIC_MESSAGES;
        };
    }

    /**
     * The {@code overridePaths} key of the request: the built-in operation's, or the name of the definition's operation
     * the ingress path reached. Null when the operation has none.
     */
    @Nullable
    private String overridePathKey(KnownInterface type, @Nullable InterfacePathMapping pathMapping, String ingressPath) {
        if (type instanceof InterfaceDefinition definition) {
            InterfaceDefinition.Operation operation = definition.findOperation(ingressPath);
            return operation == null ? null : operation.name();
        }
        return pathMapping == null ? null : pathMapping.getValue();
    }

    private boolean isChatCompletionsPath(String ingressPath) {
        Matcher matcher = DEPLOYMENT_SEGMENT.matcher(ingressPath);
        return matcher.find() && "chat/completions".equals(matcher.group("action"));
    }

    /**
     * The {@code overridePaths} template the interface entry declares for the operation, or null when it
     * declares none. A translated interface routes to its translator's DIAL-contract url, and one served by a
     * plugin url to its plugin, so overrides never apply to either.
     */
    @Nullable
    private String findOverridePath(Deployment deployment, KnownInterface type, @Nullable String overridePathKey) {
        if (overridePathKey == null) {
            return null;
        }
        DeploymentInterface deploymentInterface = findInterface(deployment, type);
        if (deploymentInterface == null || deploymentInterface.getMode() == InterfaceMode.TRANSLATOR
                || pluginName(passthroughBaseUrl(deployment, deploymentInterface)) != null) {
            return null;
        }
        Map<String, String> overridePaths = deploymentInterface.getOverridePaths();
        return overridePaths == null ? null : overridePaths.get(overridePathKey);
    }

    private String leadingSlash(String path) {
        return path.startsWith("/") ? path : "/" + path;
    }

    /**
     * The {@code interfaces} entry for the type, or null when the map has none — an interface mapped to an
     * explicit {@code null} reads the same as an absent one.
     */
    @Nullable
    private DeploymentInterface findInterface(Deployment deployment, KnownInterface type) {
        Map<String, DeploymentInterface> interfaces = deployment.getInterfaces();
        return interfaces == null ? null : interfaces.get(type.getValue());
    }

    /**
     * The pre-{@code interfaces} field serving the type. {@code endpoint} predates the split into typed
     * interfaces, so it serves the whole deployments-POST family, {@code /embeddings} included.
     *
     * <p>A translated interface never falls back here: routing it to the deployment itself would send the
     * request pass-through while {@code mode} still exempted it from limits. That is the whole of the rule
     * that a translated interface is served by its translator or by nothing — one with no translator linked
     * resolves to no url here either, so it is neither served nor advertised.
     */
    @Nullable
    private String resolveLegacyEndpoint(Deployment deployment, KnownInterface type) {
        if (resolveMode(deployment, type) == InterfaceMode.TRANSLATOR) {
            return null;
        }
        return switch (type) {
            case InterfaceType.OPENAI_CHAT_COMPLETIONS, InterfaceType.OPENAI_EMBEDDINGS -> deployment.getEndpoint();
            case InterfaceType.OPENAI_RESPONSES -> deployment.getResponsesEndpoint();
            case InterfaceType.ANTHROPIC_MESSAGES -> null;
            case InterfaceDefinition definition -> null;
        };
    }

    private boolean isEmbeddingModel(Deployment deployment) {
        return deployment instanceof Model model && model.getType() == ModelType.EMBEDDING;
    }

    /**
     * The name the deployment is addressed by upstream, ready to sit in one {@code {id}} path segment: the
     * {@code overrideName} when set, the deployment's own name otherwise. A name is already in url form — a
     * custom application carries its encoded resource url as its name — while {@code overrideName} is plain
     * configuration text and has to be escaped to stay inside one segment.
     */
    private String resolveDeploymentName(Deployment deployment) {
        String overrideName = deployment.getOverrideName();
        return overrideName != null ? UrlUtil.encodePathSegment(overrideName) : deployment.getName();
    }

    /**
     * Rewrites the {@code /deployments/{id}/} ingress segment to {@code deploymentName}, whatever id it
     * carries — including a multi-segment canonical id such as {@code models/platform/{name}}. A request
     * forwarded through an interceptor carries the pseudo id {@code interceptor} instead of the deployment's
     * own name, so it needs rewriting back. No-op for ingress paths with no deployment segment, which is how
     * openaiResponses and anthropicMessages arrive — they name the deployment in the request body.
     */
    private String rewriteDeploymentName(String path, String deploymentName) {
        Matcher matcher = DEPLOYMENT_SEGMENT.matcher(path);
        if (!matcher.find()) {
            return path;
        }
        String replacement = "/deployments/" + deploymentName + "/" + matcher.group("action");
        return matcher.replaceFirst(Matcher.quoteReplacement(replacement));
    }
}
