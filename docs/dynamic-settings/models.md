# Dynamic Setting for Models

In dynamic settings you can include language models and their parameters you wish to enable in DIAL.

> Refer to [DIAL Admin](https://docs.dialx.ai/tutorials/admin/entities-models) to learn how to manage models in DIAL Admin UI.

## models

A list of deployed models and their [parameters](#modelsmodel_name).

* `<model_name>`: A unique model name.

**Example**

```json
"models": {
        "chat-gpt-35-turbo": {},
        "embedding-ada": {}
}
```

### models.<model_name>

An object containing parameters for each [model](#models).

* `type`: A string defining the model type (chat or embedding). DIAL Core uses this to choose the correct API endpoint and a payload schema. Two more values describe what a chat model is for: `moderation` and `transcription`. DIAL Core serves them exactly as `chat` (chat completions, cost and limits, the `chat` interface of the deployment listing); the model listing reports them with `capabilities.chat_completion` and `capabilities.moderation` or `capabilities.transcription` set to `true`. Older DIAL Core versions cannot read a config that uses these two values, so set them only after every instance runs a version that supports them.
* `iconUrl`: A string with the URL with the icon location to display for the model on UI.
* `description`: A string with a brief model description.
* `intro`: A string with a short introductory/onboarding text for the model, shown to end users separately from `description`.
* `displayName`: A string with the models's name. Display name is shown in all DIAL client UI dropdowns, tables, and logs so operators can quickly identify the model.
* `displayVersion`: A string with the model's version. Use it to distinguish between "latest," "beta," or date-stamped builds.
* `provider`: A string with the hosting provider that supplies the model's API endpoint, e.g. `AWS`, `Google`, `Azure`. Free-form and informational only: DIAL Core does not interpret it.
* `deprecationDate`: A date in ISO-8601 format (`YYYY-MM-DD`) after which the model is considered deprecated, even though existing deployments continue to function. Informational only: DIAL Core neither validates nor enforces it.
* `endOfService`: A date in ISO-8601 format (`YYYY-MM-DD`) when the provider terminates access to the model, making it unavailable. Informational only: DIAL Core neither validates nor enforces it.
* `endpoint`: Model API for chat completions or embeddings.
* `overrideName`: If set, the model is called under this name: the outgoing request body's `model` field (and the `X-DIAL-OVERRIDE-NAME` header) are rewritten to this value before the request reaches the model adapter. Doesn't change routing — only the value the adapter receives.
* `embeddingDimensions`: The size of the embedding vector returned by an embedding model (e.g. `1536` for `text-embedding-ada-002`). Omit for chat/completion models.
* `tokenizerModel`: Identifies the specific model whose tokenization algorithm exactly matches that of the referenced model. This is typically the name of the earliest-released model in a series of models sharing an identical tokenization algorithm (e.g. gpt-3.5-turbo-0301, gpt-4-0314, or gpt-4-1106-vision-preview). This parameter is essential for DIAL clients that reimplement tokenization algorithms on their side, instead of utilizing the tokenizeEndpoint provided by the model.
* `userRoles`: A specific claim value provided by a specific IDP in JWT or an API key role. If not defined, the language model is available to all users. Refer to [IDP Configuration](https://docs.dialx.ai/tutorials/devops/auth-and-access-control/configure-idps/overview) to view examples.
* `descriptionKeywords`: A list of keywords describes the model, e.g. code-gen, text2image.
* `maxRetryAttempts`: The number of times DIAL Core will [retry](https://docs.dialx.ai/platform/core/load-balancer#fallbacks) a connection in case of upstream errors (e.g. on timeouts or 5xx responses).
* `inputAttachmentTypes`: A list of allowed MIME types for the input attachments.
* `maxInputAttachments`: Maximum number of input attachments (default is zero when inputAttachmentTypes is unset, otherwise, infinity).
* `author`: The model's developer.
* `createdAt`: The date of the model creation.
* `updatedAt`: The date of the last model update.
* `defaults`: Default parameters are applied if a request doesn't contain them in an OpenAI `chat/completions` or `embeddings` API call. Used only where the interface entry declares no `defaults` of its own. Refer to [models.<model_name>.interfaces](#modelsmodel_nameinterfaces).
* `responsesEndpoint`: Endpoint of the model adapter that supports the OpenAI Responses API. Currently only OpenAI adapters support this. When set, DIAL Core proxies the following Responses API operations to this endpoint:
  * `POST /openai/v1/responses` — create a response (streaming and non-streaming, including background mode).
  * `GET /openai/v1/responses/{id}` — retrieve a response by its DIAL-assigned ID; supports streaming via SSE.
  * `DELETE /openai/v1/responses/{id}` — delete a response and remove its stored ID mapping.
  * `POST /openai/v1/responses/{id}/cancel` — cancel an in-progress background response.

  DIAL Core rewrites upstream response IDs to stable `resp_dial_*` identifiers and uses sticky routing to ensure follow-up requests are forwarded to the same upstream instance that handled the original request. `previous_response_id`, conversations, prompts, and files are not supported.
* `responsesDefaults`: Default parameters applied if a request doesn't contain them in an OpenAI Responses API call. Works the same way as `defaults` for the chat completions API, and is used only where `interfaces.openaiResponses` declares no `defaults` of its own.
* `defaultHeaders`: HTTP headers DIAL Core adds to a request that doesn't already carry them, for every interface the model serves. Refer to [models.<model_name>.defaultHeaders](#modelsmodel_namedefaultheaders).
* `baseUrl`: The root URL shared by every `interfaces` entry that declares no `base_url` of its own. Refer to [models.<model_name>.interfaces](#modelsmodel_nameinterfaces).
* `interfaces`: An alternative to the flat `endpoint`/`responsesEndpoint` fields for declaring routing targets, keyed by interface type. Both shapes are first-class — pick whichever you prefer per model. Refer to [models.<model_name>.interfaces](#modelsmodel_nameinterfaces).
* `analyticsSecured` (or `analytics_secured`): A boolean, default `false`. When `true`, the analytics log rows of the calls to the model, of the calls its interceptors make, and of the callers above it in the same trace are written without request and response bodies, as for a [secured key](keys.md#keyscore_key). Refer to [Secured deployments](analytics.md#secured-deployments).
* `interceptors`: A list of interceptors to be triggered for the given model. Refer to [Interceptors](https://github.com/epam/ai-dial/blob/main/docs/platform/3.core/6.interceptors.md) to learn more.
* `fieldsHashingOrder`: **Deprecated, no longer has any effect.** It used to let `POST /openai/deployments/{deployment_name}/chat/completions` customize the order in which request components are hashed for upstream-cache pinning. DIAL Core now always uses a built-in, non-configurable order per interface, fixed by that API's wire format — the same mechanism `POST /anthropic/v1/messages` and `POST /openai/v1/responses` use:
  - OpenAI Chat Completions: `prefix.body.tools`, `prefix.body.messages`.
  - Anthropic Messages: `prefix.body.tools`, `prefix.body.system`, `prefix.body.messages` (block-level, i.e. `messages[i].content[j]`).
  - OpenAI Responses: `prefix.body.tools`, `prefix.body.instructions`, `prefix.body.input`.

  The hash uniquely identifies prefixes of the request that are marked by [cache breakpoints](https://docs.dialx.ai/tutorials/developers/prompt-caching) and lets DIAL Core redirect independent requests sharing the same prefix to the same upstream endpoint — essential for LLM providers whose caching scope is limited to a single upstream endpoint. For Anthropic, candidates come from the client's native `cache_control` blocks and/or `autoCachingSupported`; for Responses, only from `autoCachingSupported` (OpenAI prompt caching has no client breakpoint concept). On Anthropic Messages a string `messages[i].content` or `system` hashes as its one-text-block form `[{"type": "text", "text": <the string>}]`, so a client that sends the same text in either shape keeps its pinned upstream wherever DIAL Core looks the pin up: at every position with `autoCachingSupported`, only at positions with `cache_control` otherwise. The `fieldsHashingOrder` field is still accepted in config for backward compatibility, but its value is ignored.
* `features`: An object with the model features that define optional capabilities of the model. Refer to [models.<model_name>.features](#modelsmodel_namefeatures).
* `limits`: An object with the model token limits. Refer to [models.<model_name>.limits](#modelsmodel_namelimits)
* `pricing`: An object with the model cost estimation parameters. Refer to [models.<model_name>.pricing](#modelsmodel_namepricing).
* `upstreams`: An object with the upstreams parameters. Used for load-balancing—request is sent to model endpoint containing X-UPSTREAM-ENDPOINT and X-UPSTREAM-KEY headers. Refer to [models.<model_name>.upstreams](#modelsmodel_nameupstreams).
* `webSearchAffinity` (or `web_search_affinity`): A boolean, default `false`. Set it on an Anthropic model whose upstreams cannot read each other's web search results, for example Vertex AI upstreams in different Google Cloud projects, where a conversation that continues on another upstream fails with `Invalid encrypted_content in search_result block`. When `true`, DIAL Core stamps the `encrypted_content` of each web search result and the `encrypted_index` of each web search citation in the answers of `POST /anthropic/v1/messages` and of chat completions (inside `custom_content.state`) with the model name and the `id` of the upstream that answered; the stamp is encoded, not encrypted, so a client that decodes it reads the `id` (the same holds for the stamps of Responses reasoning items), and an `id` should not hold anything sensitive. Clients send these values back unchanged. On the next request DIAL Core restores them and sends the request to that upstream with one attempt; if the upstream is cooling down or has weight `0`, DIAL Core removes its web search content instead and picks an upstream as usual, and when the one attempt fails the next request moves. The pin of a stamp comes after `X-UPSTREAM-ID` and before an upstream cache pin and the balancer. Every upstream of the model needs an `id`; the configuration is rejected otherwise. The behaviour is verified for the basic web search tool (`web_search_20250305`) on Vertex AI and Bedrock. Dynamic filtering (`web_search_20260209` and later, which runs the search from code execution) is not verified: DIAL Core stamps and removes its search blocks the same way and keeps the code execution blocks, and whether a provider accepts that history after a removal is not checked.

  Restoring and removing run for every model, whatever this field says: web search content that the chosen upstream cannot read (stamped by another model, by an upstream the model no longer has, or by another upstream) is removed together with its `server_tool_use` block, and the request goes on. An assistant message that is left without content by this is dropped as well (the user messages around it stay, and the API combines them), and a list in a chat completions state that is left empty, such as `claude_message_content`, is removed. What is removed is the whole block: the `url`, `title` and `page_age` of the removed results and the `url`, `title` and `cited_text` of the removed citations go too, not only the encrypted text, so a later question about such a source cannot be answered from the history. This is not a short loss during a cool-down: the client keeps sending the earlier content stamped, and DIAL Core removes it on every later turn, also after the first upstream has recovered, because the conversation stays on the upstream that made its newest search. DIAL Core records a removal only as a warning in its log (`Removed N web search block(s) ...`); the answer, the response headers and the analytics log do not show it. Set the field on every deployment that a router can pick for the same conversation, so that the content any of them makes carries a stamp. Content made before the field was set has no stamp and is forwarded as before.

  Set the field only after every DIAL Core instance runs a version that knows it: an older version rejects a model with an unknown field, and forwards stamped values unchanged, so the provider answers `400`. Before a rollback to such a version, update the model without the field; conversations that already hold stamped values still fail on the older version.


**Example**

```json
"models": {
        "chat-gpt-35-turbo": {
            "type": "chat",
            "tokenizerModel": "tokenizer",
            "limits": {
                "maxTotalTokens": 1000,
                "maxPromptTokens": 200,
                "maxCompletionTokens": 800
            },
            "pricing": {
                "unit": "token",
                "prompt": "0.56",
                "completion": "0.67"
            },
            "overrideName": "/some[!exotic?]/model/name",
            "displayName": "GPT-3.5",
            "displayVersion": "Turbo",
            "provider": "Azure",
            "deprecationDate": "2027-06-30",
            "endOfService": "2027-12-31",
            "endpoint": "http://localhost:7001/openai/deployments/gpt-35-turbo/chat/completions",
            "upstreams": [
                {
                    "endpoint": "http://localhost:7001",
                    "key": "modelKey1"
                },
                {
                    "endpoint": "http://localhost:7002",
                    "key": "modelKey2"
                },
                {
                    "endpoint": "http://localhost:7003",
                    "key": "modelKey3"
                }
            ],
            "userRoles": ["role1", "role2"],
            "forwardAuthToken": true,
            "features": {
                "rateEndpoint": "http://host/rate",
                "tokenizeEndpoint": "http://host/tokinize",
                "truncatePromptEndpoint": "http://host/truncate",
                "configurationEndpoint": "http://host/configure",
                "systemPromptSupported": false,
                "toolsSupported": false,
                "seedSupported":false,
                "urlAttachmentsSupported": false,
                "folderAttachmentsSupported": false,
                "accessibleByPerRequestKey": true,
                "contentPartsSupported": false
            },
            "maxInputAttachments": 10,
            "inputAttachmentTypes": ["type1", "type2"],
            "defaults": {
                "paramStr": "value",
                "paramBool": true,
                "paramInt": 123,
                "paramFloat": 0.25
            },
            "responsesEndpoint": "http://localhost:7001/openai/v1/responses",
            "responsesDefaults": {
                "store": false
            },
            "interceptors": ["interceptor1"]
        },
        "embedding-ada": {
            "type": "embedding",
            "endpoint": "http://localhost:7001/openai/deployments/ada/embeddings",
            "embeddingDimensions": 1536,
            "upstreams": [
                {
                    "endpoint": "http://localhost:7001",
                    "key": "modelKey4"
                }
            ],
            "userRoles": ["role3"]
        }
    },
```

#### models.<model_name>.interfaces

An optional, typed alternative to the flat `endpoint`/`responsesEndpoint` fields. Both shapes are first-class and fully supported — choose whichever you prefer per model. There is no migration between them in either direction, and declaring `interfaces` never rewrites or removes the legacy fields.

The two shapes route differently:

* `endpoint`/`responsesEndpoint` are forwarded **verbatim** — the configured URL is used as-is and the ingress path is not appended.
* An `interfaces` entry is served by a base URL, and DIAL Core forwards each request to that base URL + **the exact ingress path it was received on** (e.g. `POST /openai/v1/responses` is routed to `<base_url>/openai/v1/responses`). A trailing slash is normalized.

The base URL serving an interface is resolved in this order:

1. `interfaces.<interface_type>.base_url`, when the entry declares one.
2. The model-level `baseUrl`. Usually a single root serves every interface and only the path differs (`/openai/deployments/{name}/chat/completions`, `/openai/v1/responses`, `/anthropic/v1/messages`), so declaring it once at the model level and listing the supported interfaces with no `base_url` of their own is enough; an entry that does declare one overrides it for that interface only.
3. The `translator` serving the entry, when `mode` is `translator`. A translated interface is served by its translator and by nothing else — it takes neither base URL above nor the legacy field below. Refer to [translators](translators.md).
4. `endpoint`/`responsesEndpoint`, for interface types the `interfaces` map does not declare at all.

A base URL may be a plugin URL, `dial-plugin://<plugin_name>` (preview, may change incompatibly): the interface is then answered by that [plugin](plugins.md) inside DIAL Core, with no HTTP request, and checked and charged exactly as one sent over HTTP. A path may follow the name; DIAL Core keeps it in front of the path it appends. A plugin URL with no name is rejected, and so is one in `endpoint` or `responsesEndpoint`, which no plugin serves. A name with no `plugins` entry yet is accepted; requests for the interface answer `502` until the entry exists.

`interfaces` is the whitelist of what the model serves: a model-level `baseUrl` on its own declares no interface, and an interface listed with neither base URL is answered with `503`. If both `interfaces` and a legacy field are declared for the same interface type, `interfaces` takes precedence; the legacy field is left untouched in config and ignored for routing.

An interface mapped to `null` reads exactly as an absent one — `"openaiResponses": null` documents that the model does not serve the Responses API.

Supported interface types for models:

* `openaiChatCompletions`: the OpenAI deployments POST family (`chat/completions`, `completions`). Peer of `endpoint`.
* `openaiEmbeddings`: the OpenAI deployments `embeddings` endpoint.
* `openaiResponses`: the OpenAI Responses API. Peer of `responsesEndpoint`.
* `openaiDecisions`, `geminiDecisions`, `typesafeSystemOne`: decision APIs, pass-through only. No legacy field serves them. Refer to [Decision APIs](#decision-apis).
* `anthropicMessages`: the Anthropic Messages API (`/anthropic/v1/messages`, `/anthropic/v1/messages/count_tokens`).

The `interfaces` map is strict: chat completions is configured via `openaiChatCompletions` and embeddings via `openaiEmbeddings`, and one never stands in for the other — a model declaring only `openaiChatCompletions` answers `503` to `embeddings`, and a model declaring only `openaiEmbeddings` answers `503` to `chat/completions` and `completions`. The untyped legacy `endpoint` predates the split and keeps serving `embeddings` requests verbatim, so models configured before the split keep working unchanged.

Each value is an object with the following fields:

* `base_url`: The root URL that the matching ingress path is appended to. Optional — the model-level `baseUrl` serves an entry that omits it.
* `mode`: `passthrough` (default) or `translator`. It declares whether the request is forwarded in the shape it arrived in, or handed to a service that translates it into an API the model does speak. A `translator` interface **does not touch the caller's [role limits](roles.md#rolesrole_namelimits)** — neither checks nor charges them. The translator calls DIAL Core back to have the completion served, and that second call is the real request: it carries the tokens, the cost and the `requestHour`/`requestDay` slot, so a client call is counted once rather than twice. An exhausted quota is therefore enforced on the callback rather than on the translated call itself. Refer to [Limits and a translated request](translators.md#limits-and-a-translated-request).
* `translator`: The translator serving this interface, required by `mode: translator` and rejected without it. Either the name of a [translators](translators.md) entry, or a definition written inline as `{"out": ..., "baseUrl": ...}`, where `baseUrl` may be a plugin URL. An interface is served either by a base URL or by a translator, never by both — a model declaring both is rejected on config load.
* `defaultHeaders`: Headers applied to requests for this interface only, laid over the model-level `defaultHeaders`. Refer to [models.<model_name>.defaultHeaders](#modelsmodel_namedefaultheaders).
* `features`: Feature fields that override model-level `features` for this interface only. Unspecified fields inherit the model-level value, then Core defaults apply. Refer to [Features per interface](#features-per-interface).
* `defaults`: Body parameters applied to requests for this interface only, replacing whichever model-level defaults would otherwise serve it. They are injected the same way the model-level ones are — a key the request already carries is never replaced. Refer to [Defaults per interface](#defaults-per-interface).
* `overridePaths`: Per-operation upstream paths that replace the default "base URL + ingress path" routing for this interface. Refer to [Override paths per interface](#override-paths-per-interface).

**Example**

```json
"models": {
    "gpt-4-via-interfaces": {
        "type": "chat",
        "interfaces": {
            "openaiChatCompletions": { "base_url": "http://localhost:7005" },
            "openaiResponses": { "base_url": "http://localhost:7005" }
        }
    },
    "openai-gpt-5.4-mini": {
        "type": "chat",
        "overrideName": "gpt-5.4-mini",
        "baseUrl": "http://dial-openai-adapter",
        "interfaces": {
            "openaiChatCompletions": { "mode": "passthrough" },
            "openaiResponses": null,
            "anthropicMessages": {
                "mode": "translator",
                "translator": "anthropicMessagesToOpenaiChatCompletions"
            }
        }
    },
    "cloud-model-in-core": {
        "type": "chat",
        "upstreams": [{ "endpoint": "https://cloud.example.com/v1", "key": "..." }],
        "interfaces": {
            "openaiChatCompletions": { "base_url": "dial-plugin://cloud-signer" }
        }
    },
    "text-embedding-3-small": {
        "type": "embedding",
        "interfaces": {
            "openaiEmbeddings": { "base_url": "http://localhost:7006" }
        }
    }
}
```

### Decision APIs

These interfaces serve APIs that take a shared input and a set of typed questions and return typed answers (a probability, a choice, a score) instead of text. DIAL Core forwards the body to `<base_url>` + the route and relays the answer. Each needs an adapter that serves the route and calls the provider, such as [ai-dial-adapter-openai](https://github.com/epam/ai-dial-adapter-openai/pull/613) for OpenAI Decisions.

| Interface           | API                                                                                                                                      | DIAL Core route                          | Upstream path                        | Usage counters read from the answer                                                                       |
|---------------------|------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------|--------------------------------------|-----------------------------------------------------------------------------------------------------------|
| `openaiDecisions`   | [OpenAI Decisions](https://developers.openai.com/api/docs/guides/decisions), also served by Azure OpenAI                                | `POST /openai/v1/decisions`              | `/v1/decisions`                      | `usage.input_tokens`, `output_tokens`, `total_tokens`, `input_tokens_details.cached_tokens`, `cache_write_tokens` |
| `geminiDecisions`   | [Gemini Decisions](https://aistudio.google.com/api-reference/decisions)                                                                 | `POST /gemini/v1beta/decisions`          | `/v1beta/decisions`                  | `usage.total_input_tokens`, `total_output_tokens`, `total_tokens`, `total_cached_tokens`                  |
| `typesafeSystemOne` | [TypeSafe System One](https://docs.typesafe.ai/api/system-one), also served by Microsoft Foundry and Databricks                            | `POST /typesafe/v1/systemone`            | `/v1/systemone`                      | `usage.input_tokens`, `output_tokens`                                                                     |

The upstream path is appended to an upstream's `baseUrl` to give the `X-UPSTREAM-ENDPOINT` the adapter calls, see [models.<model_name>.upstreams.interfaces](#modelsmodel_nameupstreamsinterfaces). Each interface is served the same way:

* The body names the deployment in `model`. The call is handled like any other generation call to a model: role access, consent, `defaults` and `defaultHeaders` of the entry, `overrideName`, the [override path](#override-paths-per-interface) of the route (no `{id}`), a per-request key, and retries over the model's upstreams. Models, applications, routers and aliases can serve it, and `GET /v1/deployments` lists the interface in `interfaces` and `interface_configs`. A deployment that does not serve the interface answers `503`.
* Limits and budgets are checked before the call and charged after it from the answer's usage counters. A counter the answer lacks counts as `0`, also in a [pricing decision tree](#modelsmodel_namepricing), and a total the answer lacks is the prompt and the completion tokens together, so token limits are charged for an API that reports no total. These APIs bill input tokens, so the output tokens are mostly `0`.
* A model has one `pricing`: a decision API on a model that also serves Responses is charged at that model's rates, in cost limits, budgets and the row's `price`, and token and request limits are per deployment too. To price or limit it on its own, declare an independent model for it, with its own name and the same upstreams. Cache-write tokens are billed at the `prompt` rate unless `cacheWrite` is set; the split by cache TTL is not read.
* `openaiDecisions` and `geminiDecisions` cache by the items of `input` (a string is one item): with `features.autoCachingSupported` in the interface entry, DIAL Core sends `prefix.body.input[i]`, pins the upstream that cached the longest prefix and honors `X-DIAL-CACHE-POLICY`, as for Responses. `questions` are not part of the prefix, and a prefix of one API never shares a pin with a prefix of another. `typesafeSystemOne` reports no cached tokens and is never pinned.
* Every call writes a prompt-log row with `request.body`, `response.body`, the token usage and the price, under the rules of [analytics](analytics.md).
* No interceptor runs on these routes, and a DIAL file URL in the body is forwarded unchanged: DIAL Core grants the per-request key no access to it. The APIs have no streaming: `stream: true` is forwarded and the origin's answer is relayed. `POST /openai/decisions` is not routed.

An Azure OpenAI upstream serves OpenAI Decisions at `/openai/v1/decisions`, and the upstream path of `openaiDecisions` has no `/openai` segment, so the upstream's `baseUrl` ends in `/openai`, or the entry names the whole `endpoint`. Likewise [Microsoft Foundry](https://learn.microsoft.com/en-us/azure/foundry/foundry-models/how-to/use-foundry-models-microsoft-decision) serves TypeSafe System One under `/providers/microsoft` and a Databricks workspace under `/ai-gateway/typesafe`, so a `typesafeSystemOne` upstream's `baseUrl` ends in that prefix (`https://my-resource.services.ai.azure.com/providers/microsoft`, `https://my-workspace.cloud.databricks.com/ai-gateway/typesafe`). The adapter authenticates to either:

```json
"models": {
    "gpt-6-luna": {
        "type": "chat",
        "overrideName": "gpt-6-luna",
        "baseUrl": "http://dial-openai-adapter:5000",
        "interfaces": {
            "openaiResponses": {},
            "openaiDecisions": { "features": { "autoCachingSupported": true } }
        },
        "pricing": { "unit": "token", "prompt": "0.000001", "completion": "0.000002", "cacheRead": "0.0000001" },
        "upstreams": [
            {
                "id": "azure",
                "baseUrl": "https://my-resource.cognitiveservices.azure.com/openai",
                "key": "AZURE_KEY",
                "interfaces": { "openaiResponses": {}, "openaiDecisions": {} }
            }
        ]
    },
    "openjev": {
        "type": "chat",
        "overrideName": "system.ai.openjev-qwen35-4b",
        "baseUrl": "http://dial-system-one-adapter:5000",
        "interfaces": { "typesafeSystemOne": {} },
        "pricing": { "unit": "token", "prompt": "0.0000001" },
        "upstreams": [
            {
                "id": "databricks",
                "baseUrl": "https://my-workspace.cloud.databricks.com/ai-gateway/typesafe",
                "key": "DATABRICKS_TOKEN",
                "interfaces": { "typesafeSystemOne": {} }
            }
        ]
    }
}
```

### Override paths per interface

By default an `interfaces` entry forwards each request to its base URL + the exact ingress path.
`overridePaths` replaces that path per operation, which is how DIAL Core fronts services that do not
follow the DIAL API path contract.

The map is keyed by a constant naming the Core operation (`{http_method}{api_provider}{api_type}`),
and the value is the path applied to the base URL instead of the ingress path:

| Key                                | Core operation                                   |
|------------------------------------|--------------------------------------------------|
| `postAzureOpenaiChatCompletions`   | `POST /openai/deployments/{id}/chat/completions` |
| `postAzureOpenaiEmbeddings`        | `POST /openai/deployments/{id}/embeddings`       |
| `postOpenaiResponses`              | `POST /openai/v1/responses`                      |
| `getOpenaiResponsesById`           | `GET /openai/v1/responses/{id}`                  |
| `deleteOpenaiResponsesById`        | `DELETE /openai/v1/responses/{id}`               |
| `postOpenaiResponsesCancel`        | `POST /openai/v1/responses/{id}/cancel`          |
| `postOpenaiDecisions`              | `POST /openai/v1/decisions`                      |
| `postGeminiDecisions`              | `POST /gemini/v1beta/decisions`                  |
| `postTypesafeSystemOne`            | `POST /typesafe/v1/systemone`                    |
| `postAnthropicMessages`            | `POST /anthropic/v1/messages`                    |
| `postAnthropicMessagesCountTokens` | `POST /anthropic/v1/messages/count_tokens`       |

A key sits under the interface that owns it — a known key declared under a
different interface is rejected on config load, while a key this Core version does not know is
ignored, exactly as an unknown interface type is. Operations without an override keep the default routing, so overriding
only some of an interface's operations is fine. Operation keys use the exact camelCase spellings
listed above; `override_paths` is an alias for the `overridePaths` field itself.
Malformed templates are rejected before API writes persist the deployment, including admin
validate/apply and application writes.

The value is a path in which exactly two tokens are substituted: `{id}` and `{overrideName}`,
matched by their literal spelling. Nothing else is interpreted: any other text, braces included, is
forwarded exactly as written — so a near-miss such as `{Id}` reaches the upstream literally, as the
misconfiguration it is.

* `{id}` renders the id of the operation: the deployment's name for the deployments-POST family
  (`postAzureOpenaiChatCompletions`, `postAzureOpenaiEmbeddings`), and the response id for the
  Responses API item operations (`getOpenaiResponsesById`, `deleteOpenaiResponsesById`,
  `postOpenaiResponsesCancel`) — the upstream response id toward the provider, the DIAL one toward
  an interceptor. The remaining operations carry no id, so `{id}` there is rejected on config load.
* `{overrideName}` renders the deployment's URL-encoded `overrideName`, or its own name when none
  is set.

Override paths apply only to the interfaces/base-URL routing: the legacy `endpoint`/
`responsesEndpoint` fields are still forwarded verbatim, a `mode: translator` interface is
served by its translator and one with a plugin URL by its plugin — declaring `overridePaths` on either is
rejected on config load. Query
strings are appended to the overridden URL exactly as they are to the default one.

**Example**

```json
"models": {
    "gpt_switchyard": {
        "type": "chat",
        "overrideName": "switchyard-gpt",
        "baseUrl": "https://dm-switchyard/",
        "interfaces": {
            "openaiChatCompletions": {
                "overridePaths": { "postAzureOpenaiChatCompletions": "/v1/chat/completions" }
            },
            "openaiResponses": {
                "overridePaths": {
                    "postOpenaiResponses": "/v1/responses",
                    "getOpenaiResponsesById": "/v1/responses/{id}",
                    "deleteOpenaiResponsesById": "/v1/responses/{id}",
                    "postOpenaiResponsesCancel": "/v1/responses/{id}/cancel"
                }
            },
            "anthropicMessages": {
                "overridePaths": {
                    "postAnthropicMessages": "/v1/messages",
                    "postAnthropicMessagesCountTokens": "/v1/messages/count_tokens"
                }
            }
        }
    }
}
```

With this configuration, `POST {core}/openai/deployments/gpt_switchyard/chat/completions` is
forwarded to `POST https://dm-switchyard/v1/chat/completions` instead of
`https://dm-switchyard/openai/deployments/switchyard-gpt/chat/completions`.

### Features per interface

Effective features are resolved field by field in this order:

1. `interfaces.<type>.features`, when the field has a non-null value.
2. Model-level `features`.
3. DIAL Core's existing default for that feature.

An absent, `null`, or empty interface `features` object inherits all model-level fields. A field set to `null` also inherits. Explicit `false` overrides `true`. Arrays replace the entire inherited array: `"reasoning_efforts": []` clears the supported efforts. Snake-case and camelCase feature names are both accepted.

```json
{
  "models": {
    "openai-gpt-5.4-mini": {
      "type": "chat",
      "baseUrl": "http://dial-openai-adapter/",
      "features": {
        "tools_supported": true,
        "temperature_supported": true,
        "reasoning_efforts": ["low", "medium", "high"]
      },
      "interfaces": {
        "openaiChatCompletions": {"mode": "passthrough"},
        "openaiResponses": {"mode": "passthrough"},
        "anthropicMessages": {
          "mode": "passthrough",
          "features": {"reasoning_efforts": ["low", "medium", "high", "xhigh", "max"]}
        }
      }
    }
  }
}
```

Chat completions and Responses inherit `["low", "medium", "high"]`; Anthropic Messages uses `["low", "medium", "high", "xhigh", "max"]`. All three retain `tools_supported: true` and `temperature_supported: true`. Tool support is explicitly enabled here because Core's default is `false`.

The same rule applies to `openaiEmbeddings`. It needs its own interface declaration when using `interfaces` for routing. Passthrough and translator requests receive effective features in `X-DIAL-DEPLOYMENT-FEATURES`, using the existing header format (`tools`, `temperature`, `reasoning_efforts`, etc.). Request-time caching, automatic caching, per-request-key access, and consent checks also use the requested interface's features. Consent reviews include requirements declared on interfaces.

Core defaults are applied after merging, and resolving a request does not modify the shared configuration.

#### models.<model_name>.defaultHeaders

An object of HTTP header names and values DIAL Core adds to a request that does not already carry a header of that name. A header sent by the client always wins, and so does one DIAL Core sets itself (`Api-Key`, `X-UPSTREAM-*`, `X-DIAL-DEPLOYMENT-ID`, ...). Names are matched case-insensitively.

A default header behaves exactly as if the client had sent it: DIAL Core reads it as part of the incoming request — so `X-DIAL-CACHE-POLICY` set this way drives upstream cache pinning, not just what the adapter receives — and forwards it under the same rules as a client header. That cuts both ways: a name DIAL Core strips on the way to the model — a hop-by-hop header, `Api-Key`/`x-api-key`, `traceparent`/`tracestate`, or `Authorization` unless `forwardAuthToken` is set — is stripped when it comes from `defaultHeaders` too, even though DIAL Core itself still sees it on the incoming request.

The model-level `defaultHeaders` apply to every interface the model serves. `interfaces.<type>.defaultHeaders` is laid over them for that interface only: a name it repeats is overridden, a new name is added, and every other model-level header still applies.

### Defaults per interface

Unlike `defaultHeaders`, the model-level defaults are **not** shared by every interface — each holds parameters of one API, so each serves only the interfaces speaking that API:

| Interface | Model-level source (fallback) | Interface-level, when declared |
|---|---|---|
| `openaiChatCompletions` | `defaults` | `interfaces.openaiChatCompletions.defaults` |
| `openaiEmbeddings` | `defaults` | `interfaces.openaiEmbeddings.defaults` |
| `openaiResponses` | `responsesDefaults` | `interfaces.openaiResponses.defaults` |
| `openaiDecisions`, `geminiDecisions`, `typesafeSystemOne` | *none* | `interfaces.<interface_type>.defaults` |
| `anthropicMessages` | *none* | `interfaces.anthropicMessages.defaults` |

`defaults` and `responsesDefaults` hold OpenAI parameters, so **neither reaches an Anthropic request**: a model defaults an Anthropic parameter on `interfaces.anthropicMessages.defaults` or nowhere. On `/anthropic/v1/messages/count_tokens` every default is added except the message fields Anthropic's token count does not take (`max_tokens`, `temperature`, `top_p`, `top_k`, `stop_sequences`, `stream`, `metadata`, `service_tier`, `container`, `inference_geo` and `diagnostics`), so a generation default such as `max_tokens` or `temperature` is left out of a count.

Unlike `defaultHeaders`, the two levels are **not** merged. An interface entry declaring `defaults` states the whole set for that interface, and the model-level source is not laid under it — a key it does not name is simply not defaulted. The model-level source applies only where the entry declares no `defaults` at all.

Each entry speaks for its own interface alone: `interfaces.openaiChatCompletions.defaults` does not reach an `embeddings` request, which takes the model-level `defaults` unless `interfaces.openaiEmbeddings.defaults` declares its own.

Whatever the source, a default is only ever a **fallback**: a parameter the request body already carries is taken from the request, and one it omits is filled in from the defaults. That is unchanged from how the model-level `defaults` has always behaved.

```json
"openai-gpt-5.4-mini": {
    "type": "chat",
    "baseUrl": "http://dial-openai-adapter",
    "defaults": {
        "temperature": 1,
        "custom_fields": { "configuration": "foo.baz" }
    },
    "interfaces": {
        "openaiChatCompletions": { "mode": "passthrough" },
        "openaiResponses": { "mode": "passthrough" },
        "anthropicMessages": {
            "mode": "passthrough",
            "defaults": { "temperature": 0.5 }
        }
    }
}
```

Effective defaults for that model:

* `POST /openai/deployments/{name}/chat/completions` and `POST /openai/deployments/{name}/embeddings` — `{"temperature": 1, "custom_fields": {"configuration": "foo.baz"}}`, from the model level, since neither entry declares `defaults`.
* `POST /openai/v1/responses` — nothing: `responsesDefaults` is absent and the entry declares no `defaults` of its own. The model-level `defaults` does not serve this interface.
* `POST /anthropic/v1/messages` — `{"temperature": 0.5}` and nothing else: the entry declares `defaults`, so that is the whole set.

They are applied once per request, when it enters the model: with `interceptors` configured that is the hop to the first interceptor, from where they travel down the chain. An interceptor's own `defaultHeaders` are applied on the hop that calls it and take precedence over the model's.

**Example**

```json
"models": {
    "openai-gpt-5.4-mini": {
        "type": "chat",
        "defaultHeaders": {
            "x-dial-cache-policy": "cache-priority",
            "x-dial-custom-header": "foo-bar"
        },
        "interfaces": {
            "openaiChatCompletions": { "base_url": "http://dial-openai-adapter" },
            "openaiResponses": { "base_url": "http://dial-openai-adapter" },
            "anthropicMessages": {
                "base_url": "http://dial-anthropic-adapter",
                "defaultHeaders": {
                    "x-dial-custom-header": "foo-bar-2",
                    "x-dial-custom-header-2": "some-value"
                }
            }
        }
    }
}
```

The effective headers are `x-dial-cache-policy: cache-priority` and `x-dial-custom-header: foo-bar` for `chat/completions`, `embeddings` and the Responses API, and `x-dial-cache-policy: cache-priority`, `x-dial-custom-header: foo-bar-2`, `x-dial-custom-header-2: some-value` for the Anthropic Messages API.

#### models.<model_name>.limits

Parameters defining the token limits that apply to the model. Use to ensure that the model does not exceed a specified token limit during interactions.

* `maxPromptTokens`: Maximum number of tokens in a completion request.
* `maxCompletionTokens`: Maximum number of tokens in a completion response.
* `maxTotalTokens`: Maximum number of tokens in completion request and response combined. Typically either `maxTotalTokens` is specified or `maxPromptTokens` and `maxCompletionTokens`.

**Example**

```json
"models": {
        "chat-gpt-35-turbo": {
            "limits": {
                "maxTotalTokens": 1000,
                "maxPromptTokens": 200,
                "maxCompletionTokens": 800,
            },
        }
}
```

#### models.<model_name>.pricing

Parameters defining the pricing for the model. Use to enables real-time cost estimation and quota enforcement.

* `unit`: the pricing units
    * `token`: Every token sent or received by the model is counted towards your cost metrics.
    * `char_without_whitespace`: Tells DIAL to count only non-whitespace characters (letters, numbers, punctuation) in each request as the billing unit.
    * `none`: disables all cost tracking for this model.
* `prompt`: Cost per unit for prompt tokens.
* `completion`: Cost per unit for completion tokens (chat responses).
* `cacheRead` / `cacheWrite` (optional, `unit: "token"` only): Cost per cache-read/cache-write
  token. Each is either a flat rate string (same convention as `prompt`/`completion`) or a
  decision-tree object that picks a rate based on the call's own usage data — the field is
  either a standard name (`cachedReadTokens`, `cachedWriteTokens`, `promptTokens`, `serviceTier`,
  `ttl`) or a `$`-prefixed JSON Path expression. `ttl` is defined only in `cacheWrite`, where it is
  evaluated separately for each cache TTL bucket the upstream reports: Anthropic Messages
  `usage.cache_creation.ephemeral_<ttl>_input_tokens` and OpenAI Responses
  `usage.input_tokens_details.cache_write_tokens_details.ttl_<ttl>_tokens`, including translated upstream usage.
  A call that writes both 30-minute and 12-hour prefixes is billed at each bucket's own rate. Core preserves
  raw TTL labels, so `60m` and `1h` are distinct condition values. Buckets are ordered by duration, longest first;
  unparseable labels are kept last and logged at DEBUG. A mistyped or numeric `ttl` condition is not rejected,
  and may select the wrong rate. Cache-write tokens not covered by that breakdown, or all of them when there is none, are
  billed as if `ttl` were unresolved. The analytics log entry carries this split as
  `token_usage.prompt_tokens_details.cache_write_tokens_by_ttl` (see [tracing](../tracing.md)). In `prompt`, `completion` and `cacheRead`, `ttl` is never
  resolved, so a `ttl` condition there always takes `ifFalse`; use a `$`-prefixed JSON Path instead.
  Left unset, cache tokens are billed at the `prompt` rate, exactly as if caching weren't split out at
  all.

A model is **unpriced** when it has no `pricing`, a `unit` other than `token` and `char_without_whitespace`, or every
rate it gives (`prompt`, `completion`, `cacheRead`, `cacheWrite`, each rate of a decision tree included) equal to `0`.
A call to an unpriced model costs nothing, so a spent cost limit never refuses it: the role
[`costLimit`](roles.md#rolesrole_namecostlimit) is not checked for it, a used-up budget or cap does not refuse it
(budget coverage still does, see [policies](policies.md#which-budget-pays-a-call)), and the Messages and Responses
routes report no spend caps for it. Its token and request limits still apply. Use this for models on your own
servers that callers should keep using once the money for paid models is spent. A model that does cost money but
has no `pricing` in DIAL is therefore not cost-limited at all.

**Example**

```json
"models": {
        "chat-gpt-35-turbo": {
            "pricing": {
                "unit": "token",
                "prompt": "0.56",
                "completion": "0.67"
            },
        },
        "claude-sonnet-4-5": {
            "pricing": {
                "unit": "token",
                "prompt": "0.000003",
                "completion": "0.000015",
                "cacheRead": "0.0000003",
                "cacheWrite": {
                    "test": { "field": "ttl", "operator": "==", "value": "1h" },
                    "ifTrue": "0.000006",
                    "ifFalse": "0.00000375"
                }
            },
        }
}
```

#### models.<model_name>.features

In features you can specify optional capabilities of the model. You can use model's features to tailor DIAL Core’s Unified Protocol behavior—turning features on when your model supports them, or off when it doesn’t.

Some models adapters expose specialized HTTP endpoints for tokenization, rate estimation, prompt truncation, or live configuration. You can override the default Unified Protocol calls by specifying them in this section.

* `rateEndpoint`: URL to invoke the model’s cost‐estimation or billing API. Exposed by DIAL Core as `<deployment name>/rate`.
* `tokenizeEndpoint`: URL to invoke a standalone tokenization service. Exposed by DIAL Core as `<deployment name>/tokenize`. Use when you need precise token counts before truncation or batching. Models without built-in tokenization require this.
* `truncatePromptEndpoint`: URL to invoke a prompt‐truncation API. Exposed by DIAL Core as `<deployment name>/truncate_prompt`. Ensures prompts are safely cut to max context length. Useful when working with very long user inputs.
* `configurationEndpoint`: A URL to fetch JSON Schema describing settings of the DIAL model. DIAL Core exposes this endpoint to DIAL clients as `GET v1/deployments/<deployment name>/configuration`. DIAL client must provide a JSON value corresponding to the configuration JSON Schema in a chat completion request in the `custom_fields.configuration` field.
* `systemPromptSupported`: A boolean parameter to enable/disable a system‐level message (the "agent’s instructions") at the start of every chat. Disable for models that ignore or block system prompts. Default is `true`.
* `toolsSupported`: A boolean parameter to enable/disable `tools` (a.k.a. functions) feature for safe external API calls. Enable if you plan to use DIAL Add-ons or function calling. Default is `false`.
* `seedSupported`: A boolean parameter to enable/disable `seed` parameter for deterministic output. Use in testing or reproducible workflows. Default is `false`.
* `urlAttachmentsSupported`: A boolean parameter to enable/disable passing URLs as attachments (images, docs) to the model. Can be required for image-based or file-referencing prompts. Default is `false`.
* `folderAttachmentsSupported`: A boolean parameter to enable/disable attaching folders (batching multiple files). Default is `false`.
* `accessibleByPerRequestKey`: A boolean parameter to enable/disable access to the model with a [per-request API key](https://docs.dialx.ai/platform/core/per-request-keys). Default is `true`.
* `contentPartsSupported`: A boolean parameter that indicates whether the deployment supports requests with content parts. Default is `false`.
* `maxTokensSupported`: A boolean parameter that indicates whether the upstream accepts the legacy `max_tokens` parameter in chat completions requests. Default is `true`.
* `maxCompletionTokensSupported`: A boolean parameter that indicates whether the upstream accepts `max_completion_tokens` parameter in chat completions requests. Default is `false`.
* `customTemperatureSupported`: A boolean parameter that indicates whether arbitrary `temperature` values are accepted. If `false`, only the API default (usually `1`) should be used and the client is recommended not to send the `temperature` parameter. Default is `true`.
* `cacheSupported`: A boolean parameter that indicates whether the deployment supports [LLM caching](https://docs.dialx.ai/tutorials/developers/prompt-caching). Default is `false`.
* `autoCachingSupported`: A boolean parameter that indicates whether the deployment supports [automatic caching](https://docs.dialx.ai/tutorials/developers/prompt-caching), where it's possible. Automatically cached prefixes are scoped to the request initiator (the user id, or the API key project when there is no user), so requests that share a prompt prefix but come from different initiators are balanced across upstreams instead of being pinned to one. Prefixes marked by explicit cache breakpoints are shared across initiators. Default is `false`.
* `parallelToolCallsSupported`: A boolean parameter that indicates whether the deployment supports `parallel_tool_calls` parameter in a chat completion request. Default is `true`.
* `assistantAttachmentsInRequestSupported`: A boolean parameter that indicates whether the deployment supports DIAL attachments in the assistant messages. Default is `false`. When set to `true`, DIAL Chat must preserve attachments in the assistant messages, instead of removing them. The feature is especially useful for models that can generate attachments as well as take attachments in its input. A typical example of such a model is an image-editing model.
* `supportCommentInRateResponse`: A boolean parameters that indicates whether the application supports the field `comment` in rate response payload.
* `reasoningEfforts`: A list of supported `effort` values for chat completions requests (e.g., `low`, `medium`, `high`). An empty list means the deployment does not support the `effort` parameter. Default is `[]`.

**Example**

```json
"models": {
        "chat-gpt-35-turbo": {
            "features": {
                "rateEndpoint": "http://host/rate",
                "tokenizeEndpoint": "http://host/tokinize",
                "truncatePromptEndpoint": "http://host/truncate",
                "configurationEndpoint": "http://host/configure",
                "maxTokensSupported": true,
                "maxCompletionTokensSupported": false,
                "customTemperatureSupported": true,
                "systemPromptSupported": false,
                "toolsSupported": false,
                "seedSupported":false,
                "urlAttachmentsSupported": false,
                "folderAttachmentsSupported": false,
                "accessibleByPerRequestKey": true,
                "contentPartsSupported": false,
                "assistantAttachmentsInRequestSupported": false,
                "reasoningEfforts": []
            },
        }
}
```

#### models.<model_name>.upstreams.interfaces

A typed alternative to the flat `endpoint`/`responsesEndpoint` fields, declaring the upstream backend URL per LLM API rather than per field. Both shapes are first-class and fully supported — choose whichever you prefer per upstream. Use `interfaces` when a provider serves several APIs for the same model (for example, Fireworks exposes both the OpenAI and the Anthropic API), so that one model deployment can front all of them instead of one deployment per API.

The interface types are the same as on the [model level](#modelsmodel_nameinterfaces) — `openaiChatCompletions`, `openaiEmbeddings`, `openaiResponses`, `anthropicMessages` and the [decision APIs](#decision-apis) — but each value carries a complete `endpoint` rather than a `base_url`, because an upstream is the provider itself and no ingress path is routed into it.

Each value is an object with the following fields, every one of which overrides its upstream-level namesake for that interface alone:

* `endpoint`: The complete upstream backend URL for this interface. Optional when the upstream declares a `baseUrl`.
* `key`: API key, token, or credential for this interface. Falls back to the upstream's `key`.
* `extraData`: Additional metadata for this interface. Falls back to the upstream's `extraData`.
* `secretExtraData`: Secret additional metadata for this interface. Falls back to the upstream's `secretExtraData`.

Each field falls back independently, so an interface overriding only `key` still inherits `extraData`. `extraData` and `secretExtraData` are then merged into the single `X-UPSTREAM-EXTRA-DATA` header exactly as at the upstream level, with `secretExtraData` winning on shared keys. Declaring the same key in *both* halves of one level is rejected as ambiguous, but an interface's half overriding the upstream's is the point of the feature and is allowed.

An entry with no `endpoint` is completed from the upstream's `baseUrl` plus the path the interface's own API spec serves it at, ignoring the `/openai` and `/anthropic` ingress keywords:

| Interface type          | Path appended to `baseUrl` |
|-------------------------|----------------------------|
| `openaiChatCompletions` | `/v1/chat/completions`     |
| `openaiEmbeddings`      | `/v1/embeddings`           |
| `openaiResponses`       | `/v1/responses`            |
| `openaiDecisions`       | `/v1/decisions`            |
| `geminiDecisions`       | `/v1beta/decisions`        |
| `typesafeSystemOne`     | `/v1/systemone`            |
| `anthropicMessages`     | `/v1/messages`             |

This is the one difference from `interfaces.<interface_type>.base_url` on the model level, which is instead concatenated with the ingress path the request reached DIAL Core on (`/openai/v1/responses`, `/openai/deployments/{name}/chat/completions`, `/anthropic/v1/messages`, ...).

`baseUrl` applies only to the interface types the upstream declares: `interfaces` is a whitelist, not a default. An interface type absent from the map falls back to the legacy field serving it — `responsesEndpoint` for `openaiResponses`, `endpoint` for every other type except the [decision APIs](#decision-apis), which no legacy field serves — so upstreams configured before the split keep working unchanged. An upstream that is not to be left without an endpoint header therefore names the decision API in its `interfaces` (an empty `{}` is enough when `baseUrl` is set).

Two rules are enforced on load, and a model violating either is rejected:

* Every declared interface must resolve to a URL — its own `endpoint`, or the upstream's `baseUrl`.
* The upstream must declare an `id`. Without `interfaces`, an upstream falls back to its `endpoint` as its identifier for `X-UPSTREAM-ID` routing and prompt-cache pinning; this shape has no `endpoint`, so the `id` has to be explicit.

**Example**

```json
"models": {
        "openai-gpt-5.4-mini": {
            "overrideName": "gpt-5.4-mini",
            "type": "chat",
            "upstreams": [
                {
                    "id": "fireworks",
                    "key": "modelKey1",
                    "extraData": {"region": "us-east-1"},
                    "baseUrl": "https://api.fireworks.ai/inference",
                    "interfaces": {
                        "openaiChatCompletions": {},
                        "openaiResponses": {},
                        "anthropicMessages": {
                            "endpoint": "https://api.fireworks.ai/inference/something-else/v1/messages",
                            "key": "anthropicKey1"
                        }
                    }
                }
            ]
        }
}
```

Here `openaiChatCompletions` resolves to `https://api.fireworks.ai/inference/v1/chat/completions`, `openaiResponses` to `https://api.fireworks.ai/inference/v1/responses`, and `anthropicMessages` to the explicit URL, which wins over `baseUrl`. All three send `{"region": "us-east-1"}` as extra data, inherited from the upstream; the first two authenticate with `modelKey1` and `anthropicMessages` with `anthropicKey1`.

The legacy fields coexist with the map, yielding only for the types it declares. Given an upstream that sets `endpoint`, `responsesEndpoint` and `interfaces: {"openaiChatCompletions": {}, "anthropicMessages": {}}`, chat completions and Anthropic Messages are served by the map (from `baseUrl`), while the Responses API — which the map does not declare — still uses `responsesEndpoint`.

#### models.<model_name>.upstreams

Upstreams configurations. Use to configure [load balancing](https://docs.dialx.ai/platform/core/load-balancer).

* `endpoint`: The upstream backend URL for the chat completions API. Passed to the model adapter in the `X-UPSTREAM-ENDPOINT` header. It also backs the embeddings and Anthropic Messages APIs — prefer `interfaces` to configure those explicitly.
* `responsesEndpoint`: The upstream backend URL for the Responses API. Passed to the model adapter in the `X-UPSTREAM-ENDPOINT` header when routing Responses API requests.
* `interfaces`: A typed alternative to `endpoint`/`responsesEndpoint`, declaring one upstream backend URL per LLM API. Refer to [models.<model_name>.upstreams.interfaces](#modelsmodel_nameupstreamsinterfaces).
* `baseUrl`: The provider root that completes every `interfaces` entry declaring no `endpoint` of its own. Refer to [models.<model_name>.upstreams.interfaces](#modelsmodel_nameupstreamsinterfaces).
* `id`: A stable identifier for this upstream. Clients can set the `X-UPSTREAM-ID` request header to this value to pin a request to a specific upstream (supported in chat completions and Responses API). When the Responses API is enabled (via the model-level `responsesEndpoint`), `id` is required — it is used to route Responses API follow-up requests (retrieve, cancel, delete) back to the same upstream that handled the initial request. `id` is also required on any upstream declaring `interfaces`, because that shape has no `endpoint` to fall back on as an identifier, and on every upstream of a model with [`webSearchAffinity`](#modelsmodel_name), where the ids must also differ. The analytics log entry of a request carries the chosen upstream's `id` as `response.upstream_id` (see [Upstream in analytics](../tracing.md#upstream-in-analytics)), so set it on upstreams that have no `endpoint`, or differ only in `extraData`, to tell their entries apart.
* `key`: API key, token, or credential passed to the upstream.
* `weight`: Weight for upstream endpoint; positive number represents an endpoint capacity, zero or negative disables this endpoint from routing. Higher = more traffic share. Default value: 1.
* `tier`: Specifies tier group for the endpoint. Only positive numbers allowed. All requests will be routed to the endpoints with the highest tier (the lowest tier value), other endpoints (with lower tier/higher tier value) may be used only if the highest tier endpoints are unavailable. Default value: 0 - highest tier. Refer to [load balancing](https://docs.dialx.ai/platform/core/load-balancer) to learn more.
* `extraData`: Additional metadata containing any information that is passed to the upstream's endpoint. It can be a JSON or String.

**Example**

```json
"models": {
        "gpt-5.4-2026-03-05": {
            "upstreams": [
                {
                    "endpoint": "http://localhost:7001/openai/deployments/gpt-5.4-2026-03-05/chat/completions",
                    "responsesEndpoint": "http://localhost:7001/openai/v1/responses",
                    "key": "modelKey1"
                },
                {
                    "endpoint": "http://localhost:7002/openai/deployments/gpt-5.4-2026-03-05/chat/completions",
                    "responsesEndpoint": "http://localhost:7002/openai/v1/responses",
                    "key": "modelKey2"
                },
                {
                    "endpoint": "http://localhost:7003/openai/deployments/gpt-5.4-2026-03-05/chat/completions",
                    "responsesEndpoint": "http://localhost:7003/openai/v1/responses",
                    "key": "modelKey3"
                }
            ],
        }
}
```

