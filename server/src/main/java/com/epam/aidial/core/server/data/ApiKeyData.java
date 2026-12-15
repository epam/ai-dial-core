package com.epam.aidial.core.server.data;

import com.epam.aidial.core.config.Interceptor;
import com.epam.aidial.core.config.Key;
import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.config.ResourceDependency;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.alias.AliasPass;
import com.epam.aidial.core.server.data.permission.PerRequestSharedData;
import com.epam.aidial.core.server.security.ExtractedClaims;
import com.epam.aidial.core.server.service.DeploymentGrants;
import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.vertx.core.MultiMap;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.ToString;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import javax.annotation.Nullable;

/**
 * The container keeps data associated with API key.
 *
 * <p>
 *     There are two types of API keys:
 *     <ul>
 *         <li>Project key is supplied from the Core config</li>
 *         <li>Per request key is generated in runtime and valid during the request</li>
 *     </ul>
 * </p>
 *
 * <p>
 *     Unknown fields are ignored, so that a key stored by another Core version during a rolling upgrade still decodes.
 * </p>
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class ApiKeyData {
    private static final List<String> HTTP_HEADERS_TO_STORE = List.of(
            Proxy.HEADER_JOB_TITLE,
            Proxy.HEADER_CONVERSATION_ID
    );
    // per request key is available with during the request lifetime. It's generated in runtime
    private String perRequestKey;
    // the key of root request initiator
    private Key originalKey;
    // user claims extracted from JWT
    private ExtractedClaims extractedClaims;
    // the root request's budget indication and the cost object its headers named (ProxyContext has the meaning). Left out
    // when null: a Core without these fields refuses a stored key that has them, so only keys of roots that sent a budget
    // header carry them
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String budgetIndication;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String headerCostObject;
    // the id of the API key that started the chain, which a budget binding names and the analytics row carries. The root
    // key's own id is never written. Left out when null: a Core before 0.51.0 refuses a key that has it
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String keyId;
    // the uid of that key (see Key.uid), carried beside keyId because originalKey never has it. Left out when null, as keyId
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String keyUid;
    // OpenTelemetry trace ID
    private String traceId;
    // OpenTelemetry span ID created by the Core
    private String spanId;
    // list of attached file URLs collected from conversation history of the current request. Volatile: a grant from an
    // origin plugin's in-process call replaces these maps (copy on write) while its other calls read them on virtual threads
    private volatile Map<String, AutoSharedData> attachedFiles = new HashMap<>();
    private volatile Map<String, AutoSharedData> attachedFolders = new HashMap<>();
    // list of deployments included into application properties
    @JsonAlias({"attachedToolSets", "attachedDeployments"})
    private Map<String, AutoSharedData> attachedDeployments = new HashMap<>();
    private Map<String, AutoSharedData> attachedResourceCredentials = new HashMap<>();
    // list of prompts included into application properties
    private Map<String, AutoSharedData> attachedPrompts = new HashMap<>();
    // list of skills included into application properties
    private Map<String, AutoSharedData> attachedSkills = new HashMap<>();
    // deployment name of the source(application/model/interceptor) associated with the current request
    private String sourceDeployment;
    // Execution path of the root request
    private List<String> executionPath;
    // List of interceptors copied from the deployment config
    private List<String> interceptors;
    // Index to track which interceptor is called next
    private int interceptorIndex = -1;
    // a Responses or Messages alias pass made this key for its target pass. That pass then marks its no-budget 429, which by status
    // and body its alias pass cannot tell from another limit's 429; to other callers it stays unmarked. A key made from this one does
    // not copy it. Kept in memory only, for the target pass served in process: a Core without this field rejects a stored key with it
    @JsonIgnore
    private boolean madeByAliasPass;
    // deployment triggers interceptors
    private String initialDeployment;
    // the interface Core called the interceptor on; the Anthropic route continues only a chain of its own
    private String initialDeploymentApi;
    // the router's pick of initialDeployment, when a decided pass handed the candidate to its interceptors: the row of the
    // pass the chain ends in carries it. Left out when null, as rootDeployment
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private RouterDecision.Selection selection;
    // Original HTTP headers to be stored during an interceptor invocation chain
    private Map<String, String> httpHeaders = new HashMap<>();
    // Map of receivers whom resources are shared to by per request API key.
    // A key is a deployment ID, value is a map of resource IDs and per request shared data
    private Map<String, Map<String, PerRequestSharedData>> perRequestReceivers = new HashMap<>();
    // Map of resources are shared by per request API key.
    // A key is a resource ID and value - per request shared data
    private Map<String, PerRequestSharedData> perRequestSharedResources = new HashMap<>();
    // the per request key this one was built from and the receivers whose permissions were copied from it, for the key
    // store to copy them once more from the Redis master (see addCallerPermissions); never stored
    @JsonIgnore
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    private String callerKey;
    @JsonIgnore
    @EqualsAndHashCode.Exclude
    private List<String> callerReceivers = List.of();
    // the name of the alias whose call this key serves, recorded by the alias pass next to its grant of the target and
    // carried on with that grant; null otherwise
    private String aliasName;
    // the deployment or route the client called in the request that started the chain: set on a root request and copied
    // into every key minted below it, see resolveRootDeployment. Left out when null: a Core that does not ignore unknown fields refuses
    // a stored key that has it, so a key without a root keeps the shape such a Core reads
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String rootDeployment;
    // the key was minted at or below a pass that served a analyticsSecured deployment, see ProxyContext.isAnalyticsSecured.
    // Left out when false, as rootDeployment is when null
    @JsonInclude(JsonInclude.Include.NON_DEFAULT)
    private boolean analyticsSecured;
    // the star covered when the key was issued, for the called application only: never copied into the keys it sends on.
    // Left out when null, as rootDeployment
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private InitiatorAccess initiatorAccess;
    // the star the user's consent decides on each request made with the key, not copied into the keys it sends on; left out when false
    @JsonInclude(JsonInclude.Include.NON_DEFAULT)
    private boolean pendingStar;

    public ApiKeyData() {
    }

    /** The id the user's consent to the key's application is given by: the alias the call came by, else the application. */
    public String resolveConsentApplicationId() {
        return aliasName != null ? aliasName : sourceDeployment;
    }

    public static ApiKeyData createProxyApiKeyData(ProxyContext context) {
        ApiKeyData proxyApiKeyData = new ApiKeyData();
        context.setProxyApiKeyData(proxyApiKeyData);
        initFromContext(proxyApiKeyData, context);
        return proxyApiKeyData;
    }

    /**
     * The execution path of the key this pass mints: the incoming key's path (none for a root request), the router
     * after its decision, then the called deployment or route.
     */
    public static List<String> pathOf(ProxyContext context) {
        ApiKeyData apiKeyData = context.getApiKeyData();
        List<String> path = apiKeyData.getPerRequestKey() == null ? new ArrayList<>() : new ArrayList<>(apiKeyData.getExecutionPath());
        if (context.getDecision() != null) {
            // the deployment the client called, so the router is the parent of the one it chose
            path.add(context.getDecision().getRouterName());
        }
        if (context.getDeployment() != null) {
            path.add(context.getDeployment().getName());
        } else if (context.getRoute() != null) {
            path.add(context.getRoute().getName());
        }
        return path;
    }

    /**
     * The deployment or route the client called in the request that started the chain: what the incoming per-request key
     * carries, or on a root request the first entry of the pass's path, which is the router of a decided pass. A pass
     * that enters an interceptor chain reads it before it switches to the interceptor, whose name would then come first.
     */
    @Nullable
    public static String resolveRootDeployment(ProxyContext context) {
        ApiKeyData apiKeyData = context.getApiKeyData();
        if (apiKeyData.getPerRequestKey() != null) {
            return apiKeyData.getRootDeployment();
        }
        List<String> path = pathOf(context);
        return path.isEmpty() ? null : path.getFirst();
    }

    public static void initFromContext(ApiKeyData proxyApiKeyData, ProxyContext context) {
        ApiKeyData apiKeyData = context.getApiKeyData();
        proxyApiKeyData.setHttpHeaders(collectHttpHeaders(context));

        if (apiKeyData.getPerRequestKey() == null) {
            proxyApiKeyData.setOriginalKey(context.getKey());
            proxyApiKeyData.setExtractedClaims(context.getExtractedClaims());
            proxyApiKeyData.setBudgetIndication(context.getBudgetIndication());
            proxyApiKeyData.setHeaderCostObject(context.getHeaderCostObject());
            if (context.getExtractedClaims() == null) {
                proxyApiKeyData.setKeyId(context.getKeyId());
                proxyApiKeyData.setKeyUid(context.getKeyUid());
            }
            proxyApiKeyData.setTraceId(context.getTraceId());
        } else {
            proxyApiKeyData.setOriginalKey(apiKeyData.getOriginalKey());
            proxyApiKeyData.setExtractedClaims(apiKeyData.getExtractedClaims());
            proxyApiKeyData.setBudgetIndication(apiKeyData.getBudgetIndication());
            proxyApiKeyData.setHeaderCostObject(apiKeyData.getHeaderCostObject());
            proxyApiKeyData.setKeyId(apiKeyData.getKeyId());
            proxyApiKeyData.setKeyUid(apiKeyData.getKeyUid());
            proxyApiKeyData.setTraceId(apiKeyData.getTraceId());
        }
        String receiver = null;
        if (context.getDeployment() != null) {
            receiver = context.getDeployment().getName();
            proxyApiKeyData.setSourceDeployment(receiver);
        } else if (context.getRoute() != null) {
            receiver = context.getRoute().getName();
            proxyApiKeyData.setSourceDeployment(receiver);
        }
        if (apiKeyData.getPerRequestKey() != null) {
            Map<String, Map<String, PerRequestSharedData>> receivers = apiKeyData.getPerRequestReceivers();
            if (receiver != null) {
                sharePerRequestPermissions(proxyApiKeyData, receivers, receiver);
            }
            // per request permissions are always shared to interceptors if the initial deployment has them
            if (context.getInitialDeployment() != null) {
                sharePerRequestPermissions(proxyApiKeyData, receivers, context.getInitialDeployment());
            }
            List<String> callerReceivers = Stream.of(receiver, context.getInitialDeployment()).filter(Objects::nonNull).toList();
            // a pass served in process has the caller's key from memory, not from a replica
            if (!callerReceivers.isEmpty() && !context.isChildPass()) {
                proxyApiKeyData.setCallerKey(apiKeyData.getPerRequestKey());
                proxyApiKeyData.setCallerReceivers(callerReceivers);
            }
        }
        // after the sharing above, whose putAll would replace a granted entry with a plain one of the same url
        if (context.getDeployment() instanceof AliasPass pass) {
            // the right to call the target, for the target pass, and the alias call it is granted by
            for (ResourceDependency dependency : pass.getTargetDependencies()) {
                proxyApiKeyData.grant(dependency.getTarget().getUrl(), dependency.getAccess());
            }
            proxyApiKeyData.setAliasName(pass.getAlias().getName());
        } else if (context.getDeployment() != null && context.getDecision() == null && apiKeyData.getPerRequestKey() != null) {
            // an interceptor in front of the target, and the target's own callback such as a translator's, call
            // Core back for the same target; the right to call it goes with them and covers that target only. A
            // granted router's choice is checked against the caller's own rights, so the right stops at the decision
            String url = DeploymentGrants.urlOf(context.getConfig(), servedDeployment(context, receiver));
            if (url != null && DeploymentGrants.isGranted(apiKeyData, url)) {
                proxyApiKeyData.grant(url, ResourceAccessType.READ_ONLY);
                proxyApiKeyData.setAliasName(apiKeyData.getAliasName());
            }
        }
        if (context.getLinkGrant() != null && !(context.getDeployment() instanceof AliasPass)) {
            // the deployment a delegated link granted this pass, for its interceptors and its own callbacks; only the
            // deployment the key is minted for, and with no alias name: a link has no alias in front
            String url = DeploymentGrants.urlOf(context.getConfig(), servedDeployment(context, receiver));
            if (context.getLinkGrant().equals(url)) {
                proxyApiKeyData.grant(url, ResourceAccessType.READ_ONLY);
            }
        }
        proxyApiKeyData.setExecutionPath(pathOf(context));
        proxyApiKeyData.setRootDeployment(resolveRootDeployment(context));
        proxyApiKeyData.setAnalyticsSecured(context.isAnalyticsSecured());
        proxyApiKeyData.setSpanId(context.getSpanId());
    }

    /**
     * Grants {@code access} on {@code url} in {@code perRequestSharedResources}, joined with what the key holds there.
     * Copy-on-write: the entry may be shared with the calling key's receivers.
     */
    public void grant(String url, Set<ResourceAccessType> access) {
        perRequestSharedResources.merge(url, new PerRequestSharedData(new HashSet<>(access)), (existing, added) -> {
            Set<ResourceAccessType> union = new HashSet<>(existing.permissions());
            union.addAll(added.permissions());
            return new PerRequestSharedData(union);
        });
    }

    /**
     * The deployment the pass acts for: for an interceptor's hop, the deployment its chain is in front of; for any other
     * pass, its own deployment {@code receiver}.
     */
    @Nullable
    private static String servedDeployment(ProxyContext context, @Nullable String receiver) {
        return context.getDeployment() instanceof Interceptor ? context.getInitialDeployment() : receiver;
    }

    private static void sharePerRequestPermissions(ApiKeyData proxyApiKeyData, Map<String, Map<String, PerRequestSharedData>> receivers,
                                                   String receiver) {
        if (receiver == null) {
            return;
        }
        Map<String, PerRequestSharedData> resources = receivers.get(receiver);
        if (resources != null) {
            proxyApiKeyData.getPerRequestSharedResources().putAll(resources);
        }
    }

    /**
     * Adds the permissions that the caller's key holds for this key's receivers and this key does not have yet.
     * {@link #initFromContext} copies them from the caller's key as the request was authenticated with it, which may
     * be a copy from a Redis replica that is behind a grant made a moment ago.
     *
     * @param receivers the receivers of the caller's key as the Redis master holds them.
     */
    public void addCallerPermissions(Map<String, Map<String, PerRequestSharedData>> receivers) {
        // built as initFromContext builds them, where for a resource granted to two receivers the later receiver's grant
        // counts, then added to what the key holds: the copied grants share the map with those that dependencies add
        // (ResolveResourceDependenciesFn), so the union keeps them, and with them a grant revoked within the replica lag
        ApiKeyData onMaster = new ApiKeyData();
        for (String receiver : callerReceivers) {
            sharePerRequestPermissions(onMaster, receivers, receiver);
        }
        onMaster.getPerRequestSharedResources().forEach((url, granted) ->
                perRequestSharedResources.merge(url, granted, (existing, added) -> {
                    Set<ResourceAccessType> union = new HashSet<>(existing.permissions());
                    union.addAll(added.permissions());
                    return new PerRequestSharedData(union);
                }));
    }

    /**
     * The router pick of the pass's row: the decision's on a decided pass; on the pass an interceptor chain ends in, the one
     * the chain carries; none on an interceptor's own pass or any other.
     */
    @Nullable
    public static RouterDecision.Selection resolveSelection(ProxyContext context) {
        if (context.getDecision() != null) {
            return context.getDecision().toSelection();
        }
        ApiKeyData key = context.getApiKeyData();
        return key.isInterceptor() && !(context.getDeployment() instanceof Interceptor) ? key.getSelection() : null;
    }

    @JsonIgnore
    public boolean isInterceptor() {
        return perRequestKey != null && interceptors != null && interceptorIndex >= 0 && interceptorIndex < interceptors.size();
    }

    private static Map<String, String> collectHttpHeaders(ProxyContext context) {
        if (!context.getApiKeyData().getHttpHeaders().isEmpty()) {
            return context.getApiKeyData().getHttpHeaders();
        }
        Map<String, String> headers = new HashMap<>();
        MultiMap requestHeaders = context.getRequest().headers();
        for (String header : HTTP_HEADERS_TO_STORE) {
            if (requestHeaders.contains(header)) {
                headers.put(header, requestHeaders.get(header));
            }
        }
        return headers;
    }
}
