# Dynamic Setting for Interceptors

You can add an additional logic into the processing of every request and response for models and apps, enabling PII obfuscation, guardrails, safety checks, and beyond. This is achieved through the integration of pluggable components known as Interceptors.

> * Refer to [DIAL Interceptors SDK](https://github.com/epam/ai-dial-interceptors-sdk/blob/development/README.md) for a comprehensive information about interceptors as well as configuration examples.
> * Refer to [DIAL Admin](https://docs.dialx.ai/tutorials/admin/entities-interceptors) to learn how to manage interceptors in DIAL Admin UI.

## interceptors

An object containing deployed DIAL Interceptors and their [parameters](#interceptorsinterceptor_name). Interceptors must be defined in the `interceptors` object to be used in any of the [category](#categories-of-interceptors). Once you have declared your interceptors, you can use them as global, application type, or local interceptors.

* `<interceptor_name>`: A unique key for this interceptor (e.g. reject-external-links, audit-logger). Used when attaching to Models or Applications under their Interceptors tab. Keep it URL-safe and lowercase with hyphens. **Required**.

**Example**:

```json
{
  "interceptors": {
    "interceptor1": {
      "endpoint": "http://localhost:4088/api/v1/interceptor/handle"
    },
    "interceptor2": {
      "endpoint": "http://localhost:4089/api/v1/interceptor/handle"
    },
    "interceptor3": {
      "endpoint": "http://localhost:4090/api/v1/interceptor/handle"
    }
  }
}
```

### interceptors.<interceptor_name>

An object containing parameters for each [interceptor](#interceptors).

* `endpoint`: The URL of the interceptor service. This URL is used to handle requests and responses for the interceptor. An interceptor without it or `interfaces.openaiChatCompletions` does not run on chat completions and embeddings requests.
* `responsesEndpoint`: The URL of the interceptor service for the Responses API. An interceptor without it or `interfaces.openaiResponses` does not run on Responses requests.
* `baseUrl`: The interceptor service root shared by every `interfaces` entry that declares no `base_url` of its own.
* `interfaces`: A typed alternative to the flat `endpoint` field for declaring the interceptor service target. For interceptors, the `openaiChatCompletions`, `openaiResponses` and `anthropicMessages` interfaces are supported; other interfaces are not. Refer to [interceptors.<interceptor_name>.interfaces](#interceptorsinterceptor_nameinterfaces).
* `overrideName`: If set, the interceptor is called under this name: the outgoing chat completion request body's `model` field (and the `X-DIAL-OVERRIDE-NAME` header) are rewritten to this value before the request reaches the interceptor's endpoint. Only applied when the interceptor is invoked as part of a chat-completions request; interceptors are also invoked when processing Responses API and Anthropic Messages requests, but those flows ignore `overrideName`. Doesn't change routing — only the value the endpoint receives.
* `iconUrl`: A string with the URL with the icon location to display for the interceptor on UI.
* `description`: A brief summary of what this interceptor does and any parameters it uses (e.g. BLACKLIST=bar or Logs request/response payloads).
* `displayName`: A string with the interceptor's name. Display name is shown in all DIAL client UI dropdowns, tables, and logs so operators can quickly identify the interceptor.
* `forwardAuthToken`: A boolean parameter that specifies whether to forward an Auth Token to your interceptor's endpoint. Use this when your interceptor service requires its own authentication. If flag is set to `true` forward Http header with authorization token to chat completion endpoint of the interceptor. On the Anthropic Messages API the client's `Authorization` header reaches the interceptor only with this flag set. Refer to [Interceptors](https://github.com/epam/ai-dial/blob/main/docs/platform/3.core/6.interceptors.md) to learn more.
* `analyticsSecured` (or `analytics_secured`): A boolean, default `false`. When `true`, every deployment the interceptor is in front of is treated as secured: the analytics log rows of the deployment's calls, of the calls the interceptor makes, and of the callers above them are written without bodies. An interceptor writes no row of its own. Refer to [Secured deployments](analytics.md#secured-deployments).
* `author`: The interceptor's developer. 
* `createdAt`: The date of the interceptor creation. 
* `updatedAt`: The date of the last interceptor update.
* `features`: Features supported by the interceptors.
*  `configurationEndpoint`: The URL that exposes the configuration of the interceptor.
*  `defaults`: Default parameters are applied if a request doesn't contain them in OpenAI `chat/completions` API call. Used only where the interface entry declares no `defaults` of its own. Refer to [interceptors.<interceptor_name>.interfaces](#interceptorsinterceptor_nameinterfaces).
*  `defaultHeaders`: HTTP headers DIAL Core adds to a request that doesn't already carry them, on the hop that calls this interceptor. Refer to [interceptors.<interceptor_name>.defaultHeaders](#interceptorsinterceptor_namedefaultheaders).

### interceptors.<interceptor_name>.interfaces

An optional, typed alternative to the flat `endpoint` field. Both shapes are first-class — choose whichever you prefer per interceptor; there is no migration between them.

Unlike `endpoint`, which is forwarded **verbatim**, an `interfaces` entry declares a `base_url` and DIAL Core forwards each request to `base_url` + **the ingress path**, with the `{deployment-id}` segment rewritten to the interceptor's own name (e.g. `/openai/deployments/<model>/chat/completions` is routed to `<base_url>/openai/deployments/<interceptor-name>/chat/completions`). A trailing slash on `base_url` is normalized. If both `interfaces` and `endpoint` are declared, `interfaces` takes precedence.

Interceptors support three interface types:

* `openaiChatCompletions`: the OpenAI chat completions interface. Peer of `endpoint`.
* `openaiResponses`: the OpenAI Responses API. Peer of `responsesEndpoint`.
* `anthropicMessages`: the Anthropic Messages interface. Refer to [Interceptors on the Anthropic Messages API](#interceptors-on-the-anthropic-messages-api).

> Other interface types are **not** supported for interceptors.

> An interceptor may be served by a plugin that DIAL Core runs in process instead of an HTTP service. Refer to [Interceptors served by a plugin](#interceptors-served-by-a-plugin).

Each value is an object with the following fields:

* `base_url`: The interceptor service root that the matching ingress path is appended to. Optional — the interceptor-level `baseUrl` serves an entry that omits it.
* `mode` and `translator`: an entry in `translator` mode is served by the named translator instead of `base_url`, as for models. Under `anthropicMessages` such an entry is skipped.
* `defaultHeaders`: Headers applied to requests for this interface only, laid over the interceptor-level `defaultHeaders`. Refer to [interceptors.<interceptor_name>.defaultHeaders](#interceptorsinterceptor_namedefaultheaders).
* `defaults`: Body parameters applied to requests for this interface only. Unlike `defaultHeaders`, the two levels are **not** merged: an entry declaring `defaults` states the whole set and **replaces** the interceptor-level `defaults`, so a key it does not name is not defaulted at all. The interceptor-level `defaults` applies only where the entry declares none, and never under `anthropicMessages`, which gets only its own `defaults`. Whatever the source, a default is only a fallback — a parameter the request body already carries is never replaced.
* `overridePaths`: Per-operation upstream paths that replace the default routing for the hop that calls this interceptor, working exactly as they do for models — for interceptors the applicable keys are `postAzureOpenaiChatCompletions`; under `openaiResponses`, `postOpenaiResponses`, `getOpenaiResponsesById`, `deleteOpenaiResponsesById` and `postOpenaiResponsesCancel`; and under `anthropicMessages`, `postAnthropicMessages` and `postAnthropicMessagesCountTokens`; and `{id}` renders the interceptor's own name. See [Override paths per interface](models.md#override-paths-per-interface).

**Example**

```json
"interceptors": {
    "interceptor-via-interfaces": {
        "interfaces": {
            "openaiChatCompletions": { "base_url": "http://localhost:4088" }
        }
    }
}
```

### Interceptors on the Anthropic Messages API

`POST /anthropic/v1/messages` and `POST /anthropic/v1/messages/count_tokens` run the called deployment's interceptors (global, application-type and its own, in the same order as on chat completions) whose `interfaces.anthropicMessages` entry is pass-through and has a configured service URL. Omitting `mode` means pass-through; the URL can come from the entry's `base_url` or the interceptor's shared `baseUrl`. Entries in translator mode are skipped, whether or not their translator resolves; they do not invoke the interceptor service. Interceptors without a pass-through Anthropic URL are also skipped. An interceptor that serves `anthropicMessages` must answer both paths: one with nothing to check on a token count calls DIAL Core back with it unchanged.

* **What the interceptor receives:** the client's Anthropic Messages body as `POST` to the entry's `base_url` + the path the client called (`/anthropic/v1/messages` or `/anthropic/v1/messages/count_tokens`), or the entry's `overridePaths` for it, the client's headers (`anthropic-version` and `anthropic-beta` included), `X-DIAL-DEPLOYMENT-ID` with the deployment the client called, and a per-request key in `Api-Key`. The client's `Authorization` header is not forwarded unless the interceptor sets `forwardAuthToken`: Claude Code can send its DIAL API key there, and the interceptor needs only the per-request key to call DIAL Core back. The entry's `defaults` apply to token count bodies too, except the message fields Anthropic's token count does not take (`max_tokens`, `temperature`, `top_p`, `top_k`, `stop_sequences`, `stream`, `metadata`, `service_tier`, `container`, `inference_geo` and `diagnostics`): a generation default such as `max_tokens` or `temperature` is left out of a count.
* **How it goes on:** the interceptor calls DIAL Core back on the path the client called, with that key and the body's `model` as it received it. DIAL Core forwards to the next interceptor of the chain, and after the last one to the deployment the client called. A key goes on along the chain on either path, so an interceptor can count the tokens of the request it guards with its own key, and the count passes the interceptors behind it. DIAL Core adds `defaults` only at the chain's first pass, for the path the client called: a body an interceptor sends on to the other path is its own, so a message sent on from a count gets no generation defaults, and a count sent on from a message keeps the generation fields the interceptor leaves in it.
* **Keys from another API:** Core continues a stored chain only when the key was made for an Anthropic interceptor and the body's `model` names the chain's deployment. It then goes on along the key's own list, so a router's candidate runs only the interceptors that did not already run in front of the router. A key made for a chat completions or Responses interceptor starts the deployment's Anthropic chain at the first interceptor, or calls the deployment directly if the chain is empty; the key still supplies the caller's permissions and accounting identity.
* **Calling another model:** with the same key and a body `model` naming another deployment, the call goes to that deployment, as `/openai/deployments/<other>/...` does on chat completions. A safety check uses this to ask its classifier model; the call is charged to the caller.
* **What the client gets:** the interceptor's answer, streamed or not, as the interceptor sends it.
* **Calls back on the other APIs:** `/openai/v1/chat/completions` and the Responses API continue an interceptor key's chain by its position, whatever the body's `model` names. An Anthropic interceptor that asks a chat model calls `/openai/deployments/<model>/chat/completions`, or the model's Anthropic interface.
* **Calls an interceptor makes go through interceptors too:** a global interceptor, or one the called deployment lists, receives the interceptor's own call to its classifier. It must pass that call on without checking it again, for example when `X-DIAL-DEPLOYMENT-ID` names the classifier, or it calls itself without end.
* **Translated deployments:** when a translator serves the deployment's `anthropicMessages`, the translator calls DIAL Core back on chat completions, and that call runs the deployment's chat interceptors. An interceptor that declares both `openaiChatCompletions` (or `endpoint`) and `anthropicMessages` therefore runs twice per request: on the Anthropic request, then on the translated chat completions request.
* **The other routes:** chat completions, embeddings and the Responses API likewise skip the interceptors that do not declare their interface: `endpoint` or `interfaces.openaiChatCompletions` declares chat completions and embeddings, `responsesEndpoint` or `interfaces.openaiResponses` declares the Responses API. An interceptor written for one API can therefore be attached to a model that serves several. An interceptor with `endpoint` and no Responses entry does not see Responses requests: they reach the model without it. An entry in translator mode declares its interface even when its translator is not registered, so such an interceptor still runs on that route and the request fails at it with `503`. A pass-through entry with no URL, from its `base_url` or the interceptor's `baseUrl`, and no flat field for its API declares nothing, so the interceptor is skipped, as on the Anthropic Messages API.
* **Chains continued on another API:** an interceptor that calls DIAL Core back on another API than the one it received continues the chain of the route the client called, so interceptors that route skipped do not run on the callback either, and a later interceptor of the chain that does not serve the callback's API answers `503`.
* **Skipped interceptors are logged:** on every route, DIAL Core logs each interceptor it skips at INFO, for example `Skipping interceptor safety-check of deployment gpt-5.5: it does not serve openaiChatCompletions`.

```json
"interceptors": {
    "safety-check": {
        "interfaces": {
            "anthropicMessages": { "base_url": "http://safety-check:5000" }
        }
    }
},
"models": {
    "gpt-5.5": {
        "interfaces": {
            "openaiChatCompletions": { "base_url": "http://dial-openai:5000" },
            "anthropicMessages": { "mode": "translator", "translator": "anthropicMessagesToOpenaiChatCompletions" }
        },
        "interceptors": ["safety-check"]
    }
}
```

A request to `POST /anthropic/v1/messages` for `gpt-5.5` goes to `http://safety-check:5000/anthropic/v1/messages`. When `safety-check` calls DIAL Core back, the request goes on to the translator. A chat completion for `gpt-5.5` skips `safety-check`, which declares no `openaiChatCompletions` interface.

### Interceptors served by a plugin

An interceptor may name a [plugin](plugins.md#origin-plugins) by a plugin URL, `dial-plugin://<plugin_name>`, wherever a model or an application may: in its `baseUrl`, in an interface's `base_url`, or in the `baseUrl` of its translator, inline or named. DIAL Core then hands the interceptor's hop to the plugin in process, with no HTTP request out of DIAL Core and none back into it. The plugin answers the hop as the interceptor service would.

```json
"plugins": {
    "pii-mask": { "pluginId": "pii-mask", "settings": {} }
},
"interceptors": {
    "pii-mask": {
        "interfaces": {
            "openaiChatCompletions": { "base_url": "dial-plugin://pii-mask" }
        }
    }
}
```

* **Which routes run it:** the same as for an HTTP interceptor. An interceptor runs on the routes its interfaces declare, whether a plugin or an HTTP service serves them, and an `anthropicMessages` entry in translator mode is skipped.
* **What the plugin receives:** what an HTTP interceptor at the plugin URL would get: the client's method, the path after the plugin's name followed by the path and query DIAL Core appends (`/openai/deployments/pii-mask/chat/completions` for a chat completion), the headers DIAL Core sends an interceptor, with the per-request key in `API-KEY` and the deployment the client called in `X-DIAL-DEPLOYMENT-ID`, and the body. As every plugin, it also gets the body as a parsed object (`bodyTree`) and the caller. There is no `traceparent` header.
* **How it goes on:** the plugin calls DIAL Core through its `HostDelegate` on the paths an HTTP interceptor calls back on. Its calls carry the interceptor's per-request key, so on deployments-POST a call to `/openai/deployments/interceptor/<action>` reaches the next interceptor, and after the last one the deployment the client called. `/openai/v1/chat/completions`, the Responses API, `/anthropic/v1/messages` and `/anthropic/v1/messages/count_tokens` go on as for an HTTP interceptor (see [Interceptors on the Anthropic Messages API](#interceptors-on-the-anthropic-messages-api)). A call naming another deployment calls that deployment, through its own interceptors. On deployments-POST, do not call the chain's own deployment by name: while interceptors remain after the caller, that call starts the chain again at its first interceptor, which loops until the depth limit below. Chains that mix plugin and HTTP interceptors work in either order.
* **Answering by itself:** a plugin may answer without calling DIAL Core, as a guard that blocks a request does. The chain ends there: no later interceptor and not the deployment receive the request.
* **What the client gets:** the plugin's answer, its status, headers and body as it arrives, streamed or not. DIAL Core writes no analytics row for the interceptor's hop, as for an HTTP interceptor; the deployment's pass writes its row and is charged to the caller.
* **Its calls are a plugin's calls:** the rules of [Calling another deployment](plugins.md#calling-another-deployment) apply. A Responses create with `"background": true` that the plugin passes on fails, so the client gets `502`; a plugin interceptor that declares `openaiResponses` answers background creates itself, or the interceptor declares no `openaiResponses`. The headers DIAL Core sets for an origin (`X-DIAL-OVERRIDE-NAME`, `X-DIAL-DEPLOYMENT-ID`, the upstream, application and features headers) are dropped from its calls, and the body of a call to a create operation is not measured against `resources.maxSize`.
* **Failures:** DIAL Core answers `502` `Failed to connect to upstream server` when no `plugins` entry has the name, its plugin code is not loaded, or the plugin cannot be created from its settings. A plugin that fails its answer, or completes with none, gets the client `502` `Failed to receive response header from interceptor`. In both cases the deployment receives nothing. A plugin URL with a blank name (`dial-plugin://`) is rejected on write and on load; a name no `plugins` entry has yet is accepted.
* **Client gone:** DIAL Core cancels the plugin's answer when the client goes away during the relay, and tells the plugin through `HostDelegate.cancelled()` when the client goes away before it answers. The hop's per-request key is deleted when the hop ends, however it ends.
* **Depth limit:** a loop of in-process calls stops at 32 deployments: the call past that gets the answer `400` `Call depth limit reached: 32`.
* **Rollout:** roll the DIAL Core version that serves interceptors by a plugin out on every pod first, then write the `plugins` entry and the interceptor's plugin URL: an older DIAL Core rejects an interceptor with a plugin URL. To roll back, write the interceptor's HTTP URL back, then roll DIAL Core back.

The plugin runs on DIAL Core's event loop for every request of every deployment it fronts, and a global interceptor for every request: it must not block.

### interceptors.<interceptor_name>.defaultHeaders

An object of HTTP header names and values DIAL Core adds to a request that does not already carry a header of that name, on the hop that calls this interceptor. A header sent by the client always wins, and so does one DIAL Core sets itself (`Api-Key`, `X-DIAL-DEPLOYMENT-ID`, ...). Names are matched case-insensitively.

A default header behaves exactly as if the client had sent it: DIAL Core reads it as part of the incoming request and forwards it to the interceptor under the same rules as a client header. That cuts both ways: a name DIAL Core strips on the way to the interceptor — a hop-by-hop header, `Api-Key`/`x-api-key`, or `traceparent`/`tracestate` — is stripped when it comes from `defaultHeaders` too, even though DIAL Core itself still sees it on the incoming request.

The interceptor-level `defaultHeaders` apply to every interface the interceptor serves. `interfaces.openaiChatCompletions.defaultHeaders` is laid over them for that interface only: a name it repeats is overridden, a new name is added, and every other interceptor-level header still applies.

The `defaultHeaders` of the model or application the interceptor fronts are applied at the first interceptor of the chain and travel down it from there. Where both declare the same name, the interceptor's value wins.

**Example**

```json
"interceptors": {
    "interceptor-with-default-headers": {
        "endpoint": "http://localhost:4088/api/v1/interceptor/handle",
        "defaultHeaders": {
            "x-dial-custom-header": "foo-bar"
        }
    }
}
```

## Categories of Interceptors

### Global interceptors

Global interceptors apply to any deployment in DIAL and tend to have the most strict rules, because they receive original input first and examine the response last. You can specify them in the DIAL Core dynamic settings for the `globalInterceptors` parameter.

Configuration example: 

```json
{
  "globalInterceptors": ["interceptor-id", "interceptor-id2"]
}
```

### Application type interceptors

Application Type interceptors apply to [schema-rich applications](https://docs.dialx.ai/platform/core/apps#schema-rich-applications). 

To enable application type interceptors:

1. Add the interceptor definitions to the main meta-schema via `"dial:applicationTypeInterceptors"` parameter:

    ```json
    {
      "$schema": "http://json-schema.org/draft-07/schema#",
      "$id": "https://dial.epam.com/application_type_schemas/schema#",
      "title": "Core meta-schema defining DIAL custom application schemas",
      "allOf": [
        {
          "$ref": "#/definitions/topLevelSchema"
        },
        {
          "$ref": "#/definitions/dialRootSchema"
        }
      ],
      "definitions": {
        "dialRootSchema": {
          "properties": {
            "dial:applicationTypeInterceptors": {
              "type": "array",
              "items": {
                "type": "string"
              },
              "description": "List of application type interceptors"
            }
          }
        }
      }
    }
    ```
2. In the JSON schema for each application type, include a `"dial:applicationTypeInterceptors"` property containing a list of interceptors.
3. Provide this JSON schema as the value for the `"applicationTypeSchemas"` parameter in DIAL Core dynamic settings.

    ```json
    {
    "applicationTypeSchemas": [
        {
            "$schema": "https://dial.epam.com/application_type_schemas/schema#",
            "$id": "https://mydial.somewhere.com/custom_application_schemas/specific_application_type",
            "dial:applicationTypeEditorUrl": "https://mydial.somewhere.com/custom_application_schemas/schema",
            "dial:applicationTypeViewerUrl": "https://mydial.somewhere.com/custom_application_schemas/viewer",
            "dial:applicationTypeDisplayName": "Specific Application Type",
            "dial:applicationTypeCompletionEndpoint": "http://specific_application_service/openai/v1/completion",
            "dial:applicationTypeInterceptors": [
                "interceptor1",
                "interceptor2"
            ]
        }
    ]
    }
    ```

### Local interceptors

Local interceptors are configured and applied to a specific instance of an application. Local interceptors can be set by [DIAL admin](https://docs.dialx.ai/tutorials/admin/entities-interceptors) when an application is published or modified or by the application author when creating application via [API](https://dialx.ai/dial_api#tag/Applications/operation/saveCustomApplication). 

> Refer to [Applications](/applications.md) to learn more and see examples.

Configuration example: 

```json
{
"applications": {
        "app": {
            "endpoint": "http://localhost:7001/openai/deployments/10k/chat/completions",
            "displayName": "App",
            "iconUrl": "https://host/app.svg",
            "interceptors": ["interceptor3"]
        }
    }
}
```

### Execution Logic

When all categories of interceptors are configured, they are triggered in the following sequences:

* Chat completion request: `global interceptor -> application type interceptor -> local interceptor`
* Response for the chat completion request: `local interceptor -> application type interceptor -> global interceptor`

In other words, **global interceptors** have the most strict rules. They receive original input first and examine the response last.

A guard goes in front of any interceptor of the same chain that calls a [router](routers.md): the deployment the router chooses skips the calling interceptor's whole chain, so a guard after it does not run there.


## Configuration Example

> Refer to [DIAL Interceptors SDK](https://github.com/epam/ai-dial-interceptors-sdk/blob/development/README.md#dial-core-configuration) for more DIAL Core configuration examples.

In this example, we define available interceptors in the `interceptors` section and then use them as local interceptors for the `app` application.

```json
{
  "interceptors": {
    "interceptor1": {
      "endpoint": "http://localhost:4088/api/v1/interceptor/handle",
      "features": {
        "configurationEndpoint": "http://localhost:4088/configuration"
      },
      "defaults": {
        "custom_fields": {
          "interceptor_configuration": {
            "foo1": "bar1"
          }
        }
      }
    },
    "interceptor2": {
      "endpoint": "http://localhost:4089/api/v1/interceptor/handle",
      "features": {
        "configurationEndpoint": "http://localhost:4089/configuration"
      },
      "defaults": {
        "custom_fields": {
          "interceptor_configuration": {
            "foo2": "bar2"
          }
        }
      }
    },
    "interceptor3": {
      "endpoint": "http://localhost:4090/api/v1/interceptor/handle",
      "features": {
        "configurationEndpoint": "http://localhost:4090/configuration"
      },
      "defaults": {
        "custom_fields": {
          "interceptor_configuration": {
            "foo3": "bar3"
          }
        }
      }
    }
  },
  "applications": {
    "app": {
      "interceptors": ["interceptor1", "interceptor2", "interceptor3"]
    }
  }
}
```
