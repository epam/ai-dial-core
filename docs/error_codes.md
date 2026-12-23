## HTTP error codes with descriptions 

#### 400 BAD REQUEST

DIAL Core server cannot or will not process the request due to something that is perceived to be a client error e.g.:
 - Resource URL is malformed
 - Both API key and Authorization headers are provided
 - Folder can't be downloaded
 - The body of `POST /v1/ops/resource/list-dependencies` is missing or empty, has a field other than `resources`, holds more than 100 items, or is not a valid selection of Applications, Models, Interceptors, Routers, Aliases or ToolSets, which for an administrator includes a selected resource outside `public/`, `platform/` and the buckets they may read, or in a location that does not hold its type, or whose walk reaches more resources than `dependencyList.maxResources` allows (1000 by default) or holds more references than `dependencyList.maxReferences` allows (50000 by default) (see [Dependency list](dependency-list.md))
 - A resource consent (`POST /v1/consent/{id}` with `resourceConsent`) with no entries or an entry with no rights, naming an entry the application does not declare, asking for more rights than declared, or whose record path would exceed the storage limit
 - A user's request to a deployment with a malformed budget header, in every `spendingLimits.mode`: `code` `invalid_budget_indication` for an `X-DIAL-BUDGET` that is not `<costObject>/<id>`, `invalid_cost_object` for an `X-DIAL-COST-OBJECT` that is not one name. `cost_object_mismatch` when the indicated budget is on another cost object than the call's, where the identity provider sets `costObjectPath`; `budget_indication_required` when `spendingLimits.budgetMandatory` is on and the request indicates no budget. `budget_mismatch` when an API key bound to a budget sends an `X-DIAL-BUDGET` that names another budget, in every mode. These come with the DIAL error body on every route
 - A key write (`PUT /v1/keys/...`, or a `Key` manifest) without `budget` while `spendingLimits.mode` is `shadow` or `enforce`, with a malformed `budget`, or with `copyCounters=true` and no binding or a budget kept per object
 - With `spendingLimits.mode: enforce`, no budget covers the model on the Responses routes (`/openai/v1/responses`, `/openai/responses`): the client's own request gets the message as `text/plain`, with `x-should-retry: false`, because Codex CLI shows the message of a 400 and hides that of a 429. This holds directly and through an alias, but not for a background request through an alias, which gets the 429 below, as a call made with a per-request key does. With an interceptor in front of the model, global interceptors included, the refusal is made on the interceptor's call, and the client gets what the interceptor answers.

#### 401 UNAUTHORIZED

User credentials are not valid:
 - Bad Authorization header
 - Unknown API key

#### 402 PAYMENT REQUIRED

With `spendingLimits.mode: enforce`, no budget covers the model on the Anthropic Messages route (`/anthropic/v1/messages`): the client's own request gets the Anthropic error body of type `billing_error` with a message that names the model and the cost object, `x-should-retry: false` and no `retry-after`, streaming or not, directly and through an alias. Claude Code prints the message of a 402 at once; it calls a 429 of this kind a temporary server limit when it runs against a gateway. A call made with a per-request key gets the 429 below.

#### 403 FORBIDDEN

User is authenticated by Core but doesn't have insufficient permissions to a resource or action such that:
- lack of privileges for access to model, application
- admin can approve publications only
- access to attached files in chat completion request
- a required resource dependency of the application is not accessible to the user or not approved by an administrator
- `resource_consent_required`: the user's own call, with their token, of an application whose `required` star, or the `required` star of an application it declares in `dependencies`, no administrator's approval or consent of the user covers, and a consent of the user would fix it. Core answers before the application starts, with `Content-Type: application/json`. On the OpenAI routes (chat completions on both paths, Responses) and on MCP the body is `{"error": {"message", "type": "permission_error", "code": "resource_consent_required", "applications": [...]}}`; on the Messages route it is the Anthropic body `{"type": "error", "error": {"type": "permission_error", "message", "code", "applications"}}` with the same fields. `applications` lists the ids the call reached each application by (the alias the user called, the id declared in `dependencies`); each is one `POST /v1/consent/{id}` accepts. A call with an API key, a call an application makes, and a refusal that a consent would not fix get the plain-text answer of the bullet above; see [Asking before the start](./dynamic-settings/applications.md#asking-before-the-start). The same code and body (OpenAI shape, `applications` with the application's id, or the alias it was called through) also answer an application's per request API key on the Resource API, when the key reads, writes or lists one resource it is refused and the user's consent to the star would allow it; see [Asking during the call](./dynamic-settings/applications.md#asking-during-the-call)
- only administrators can manage an application's admin consent, and only for an application they can read in the config, the public or review bucket, or their own bucket
- an application, authenticated with its per-request key, calls `POST /v1/ops/resource/list-dependencies`, or a user selects there a root they may not read or one in `platform/`, which is where every Model, Interceptor and Router lies, and every platform Alias
- a resource consent, its list or its revocation is sent with a project API key, a per request API key or a token without a user id (`Only a user can consent to resources`); a resource consent from a user who may not call the application (`Forbidden deployment: <id>`)
- with `spendingLimits.mode: enforce`, no budget of the caller's cost object covers the model, on any route but the Messages and Responses ones (see 402, and 429 below): the error body has `code` `no_budget` and a `message` that names the model and the cost object, and no `retry-after`. Only an admin adding a budget makes the call pass. `no_budget` is also the code when the budget a request indicates with `X-DIAL-BUDGET` is not one the caller holds, when nothing is indicated or defaulted and `spendingLimits.autoBudgetSelection` is off, and when the budget an API key is bound to has been withdrawn (its policy deleted, or changed so it can no longer be bound); the key keeps working for everything else
- with `spendingLimits.mode: enforce`, the declared payer does not cover the call: `code` `budget_not_applicable` for the budget indicated with `X-DIAL-BUDGET` or the budget an API key is bound to, `default_budget_not_applicable` for the user's default budget. The Messages and Responses routes answer these as they answer `no_budget`

#### 404 NOT FOUND

The user request has been authenticated and authorized but DIAL Core server can't find requested resource such that:
- application, model
- file
- conversation, prompt
- a resource selected in `POST /v1/ops/resource/list-dependencies`

#### 405 METHOD NOT ALLOWED

DIAL Core server supports HTTP methods:
- GET
- DELETE
- POST
- PUT
- HEAD
- OPTIONS

#### 409 CONFLICT

The status code indicates a request conflict with the current state of the target resource:

 - Application must be stopped before moving to a different location
 - Application must be stopped before deployment
 - Application must be started before undeployment
 - Application must be stopped before deleting
 - The application's resource dependencies changed since the administrator reviewed them
 - A key write takes an id (`keys/platform/<name>`) that a key of the file config declares
 - A settings write turns `spendingLimits.mode` to `enforce` while some API key is bound to no budget; the message names the keys

#### 412 PRECONDITION FAILED

The status code indicates that access to the target resource was denied. This happens with conditional requests on methods other than GET or HEAD when the condition defined by the If-Unmodified-Since or If-Match headers is not fulfilled.
In that case, the request (usually an upload or a modification of a resource) cannot be made and this error response is sent back.

- Concurrent resource modification

#### 413 CONTENT TOO LARGE

The status code indicates that the request entity was larger than limits defined by server:
- `maxUploadedFileSize` defined in storage settings if content type is `multipart/form-data`. The default value is 512 Mb.
- `maxSize` defined in resource settings. The default value is 67 Mb. It does not apply to the archive sent to `POST /v1/admin/system-import`.
- 409600 bytes for the body of `POST /v1/ops/resource/list-dependencies`, which is not configurable (see [Dependency list](dependency-list.md)).

#### 415 UNSUPPORTED_MEDIA_TYPE

The status code indicates that the server refused to accept the request because the message content format is not supported.
Supported content type is `application/json` for chat completion requests only.

#### 422 UNPROCESSABLE ENTITY

The server failed to receive request body.

A key write whose `budget` names a policy that does not exist or cannot pay for a key (it pins a subject, pins another cost object, is a project policy of another cost object, or is not a cost budget), and a policy or assignment write whose `subject` has a rule on `key` or whose assignment id starts with `key:`, are refused with 422.

#### 429 TOO MANY REQUESTS

The status code indicates the client has sent too many requests in a given amount of time. This mechanism of asking the client to slow down the rate of requests is commonly called "rate limiting".
A Retry-After header may be included to this response to indicate how long a client should wait before making the request again.

That usually happens on chat completion or router requests indicating that user exceeds limits on tokens, requests per specific interval such minute, hour or day.

On the Anthropic-compatible routes (`/anthropic/*`) the response body has the Anthropic error shape and a reached spend cap carries `anthropic-ratelimit-unified-*` headers; see [Claude Code spend limits](anthropic-spend-limits.md).

On the Responses routes (`/openai/v1/responses`, `/openai/responses`) a reached day, week or month spend cap gives an error of type `usage_limit_reached` with `resets_at` and `limit_window_minutes` and `x-codex-primary-*` headers, which Codex CLI shows as a usage-limit message; see [Codex spend limits](codex-spend-limits.md).

With `spendingLimits.mode: enforce`, a caller signed in with a JWT, or an API key, gets these spend-cap answers on both routes when the budgets that cover the model (for a key, its bound budget) are used up. Where the answer has the DIAL error body instead (every other route, and a used-up budget whose cap is not reported), its `code` is `budget_exhausted` and `retry-after` says when the budget can pay again. A used-up standalone cap gives `code` `cap_exhausted` with `retry-after` of the time until every used-up window of the caps has reset, on every route before any budget is looked at; an attached cap that is used up makes its budget used up, so it gives `budget_exhausted`. Neither message names the cap. On the Messages and Responses routes both are answered in the formats above. When no budget covers the model, a call made with a per-request key gets a 429 with the DIAL error body, `code` `no_budget`, a message that names the model and the cost object, `x-should-retry: false` and no `retry-after`. A client's own request gets the 402 above on the Anthropic routes, and the 400 above on the Responses routes. On every other route a call that no budget covers gets 403 with `code` `no_budget`; see 403 above.

#### 500 INTERNAL SERVER ERROR

The status code indicates that the server encountered an unexpected condition that prevented it from fulfilling the request. This error is a generic "catch-all" response to server issues, indicating that the server cannot find a more appropriate 5XX error to respond with.

#### 502 BAD GATEWAY
The status code indicates that a server was acting as a gateway or proxy and that it received an invalid response from the upstream server.

 - Upstream server is not available on chat completion request
 - Upstream server is not available behind a route
 - The max number of retry attempts are exceeded to fulfill chat completion request

#### 503 SERVICE UNAVAILABLE
The status code indicates that the server is not ready to handle the request.

Common causes are that a server is down for maintenance or overloaded. During maintenance, server administrators may temporarily route all traffic to a 503 page, or this may happen automatically during software updates.
In overload cases, some server-side applications will reject requests with a 503 status when resource thresholds like memory, CPU, or connection pool limits are met.

- All retries to upstream servers are returned with 429 error
- The application controller is not available
- Code interpreter is not available

#### 504 GATEWAY TIMEOUT

The status code indicates that the server, while acting as a gateway or proxy, did not get a response in time from the upstream server in order to complete the request.

- Upstream server didn't respond in time on chat completion request

#### 505 HTTP VERSION NOT SUPPORTED

DIAL Core supports HTTP 1.1 version only.
