# Dynamic Setting for API Keys

In dynamic settings you can define API keys with their settings that will be available in DIAL. 

> * Refer to [DIAL Documentation](https://docs.dialx.ai/platform/core/access-control-intro) to learn more about API keys and access control.
> * Refer to [DIAL Admin](https://docs.dialx.ai/tutorials/admin/access-management-keys) to learn how to manage API keys in DIAL Admin UI.

## keys

A list of defined API keys and their [parameters](#keysparameters).

* `<core_key>`: A unique API key name.

### keys.<core_key>

An object containing properties an each [API key](#keys).

* `project`: Project name assigned to this key. **Required** 
* `owner`: Optional contact information for this key, such as a name or email address.
* `role`: A role assigned to a specific key. **Note**: At least one of `role`, `roles` must be provided. **Required**
* `roles`: A list of roles assigned to a specific key. **Note**: At least one of `role`, `roles` must be provided. **Required**
* `secured`: A boolean flag that indicates if the key is a secured key. If it's set to `true`, user request and deployment response won't be saved to the prompt log storage; the rows still keep which MCP tools were called and their outcome, see [Tool trace](analytics.md#tool-trace). Refer to [Secured Keys](https://docs.dialx.ai/platform/core/privacy#applications-audit-logs) for more details. To do the same for JWT users, picked by role, email or claim, use the [`analytics.securedSubject`](analytics.md#analyticssecuredsubject) dynamic setting; to do it for the calls of a deployment, whoever the caller, set its `analyticsSecured` (see [Secured deployments](analytics.md#secured-deployments)).
* `allowedIpAddressRanges`: A list of IP address ranges to a specific key. If the list is set to `null` or undefined then any client can have access. If the list is empty then noone have access. Otherwise, only clients with IP address within the given ranges may have access. IP address could be IPv4 or IPv6.
* `id`: The key's canonical id, `keys/platform/<name>`, with a name of letters, digits and `._:@[]()-`. Optional. Budgets name a key by its id, so a key without one cannot be bound to a budget. No two file keys may share an id, and a key managed through the API (`PUT /v1/keys/platform/<name>`) cannot take an id a file key declares (409). The id is never returned by key reads; the analytics log carries it as `api_key.id`, and for a key managed through the API also `api_key.uid`, which changes when the key is deleted and created again (see [tracing](../tracing.md#api-key-in-analytics)).
* `budget`: The one budget that pays the key's calls: `{"policy": "<policy path>", "costObject": "<cost object>"}`. Requires `id`. See [Budget of a key](#budget-of-a-key).

## Keys of a service account

An admin can store a key record in the space of a [service account](service-accounts.md#the-space-of-a-service-account)
with `PUT /v1/keys/<sa-id>/<name>`. Its canonical id is `keys/<sa-id>/<name>`, where a platform key's is
`keys/platform/<name>`. Such a key is only stored for now: it does not authenticate a request.

## Budget of a key

An API key is bound to exactly one budget by its `budget` field. Core derives the key's assignment from it: the
budget instance `<costObject>/key:<name>` of the policy, whose subject is the key alone. That instance pays every
call of the key and of the applications it calls, as an indicated budget pays a user's call: no other budget pays,
not even one whose `roles` rule matches the key.

```json
"keys": {
    "imfAppSecret": {
        "id": "keys/platform/imf-app",
        "project": "platform-team",
        "role": "apps",
        "budget": { "policy": "IMF/apps", "costObject": "IMF" }
    }
}
```

* The policy must exist, be a `cost` budget, pin no `subject`, and pin no cost object other than the binding's; a
  project policy must be in the binding's cost object. Otherwise the key write gets 422.
* A key's calls are charged to the binding's cost object, and the analytics row's `cost_object` has `source` `key`.
* `budget` is required on a key write when `spendingLimits.mode` is `shadow` or `enforce` (400 without it), and
  optional in `off`, where a binding is still checked and stored but charges nothing.
* In `shadow`, each config rebuild logs the keys bound to no budget. In `enforce`, Core does not start, and does not
  take a reloaded config, while any key is unbound; a settings write that turns `enforce` on then gets 409.
* Deleting or changing the policy so that it can no longer be bound withdraws the budget: the key's calls get 403
  `no_budget`, and the key is kept.
* An `X-DIAL-BUDGET` on the key's call must name the key's own instance (`IMF/key:imf-app`) or be left out;
  anything else gets 400 `budget_mismatch`. `X-DIAL-COST-OBJECT` is ignored.
* In `enforce`, the role `costLimit` is not read for keys, and the spend caps of the Messages and Responses routes
  come from the bound budget. Token and request limits still apply.

A policy or assignment cannot name a key in its subject (422): only the key's `budget` binds it. The derived
assignment does not appear among `/v1/policy_assignments`, and is gone when the key is deleted.

### Moving a key to its budget

`PUT /v1/keys/platform/<name>?copyCounters=true` with a `budget` copies the current day and month spend of the key's
role cost records into the key's rows of the bound budget, per model, so this period's spend stays counted. It raises
each row to the copied amount and never adds to it, so repeating the write counts nothing twice. It needs a budget
kept per user or as a pool (400 for a `per` with `object`). The role cost records are kept per project, so every key
of a project gets the whole project's spend; copy for one key per project.

### Migration of file keys

`POST /v1/admin/config/file/migrate` names the blob of a file key after its `id` (`keys/platform/imf-app` becomes
`imf-app`) and keeps its `budget`. A file key without an id keeps the name derived from its project and secret.
A migration moves a key as it is, so an unbound key is migrated in every mode.


## Configuration Example

```json
//Example extract from aidial.config.json
"keys": {
    "proxyKey1": { //API key
        "project": "Project1",
        "role": "basic" // the name of the role
        "allowedIpAddressRanges": ["198.51.100.14/24", "2002::1234:abcd:ffff:c0a8:101/64"]
    }
},
"models": {
    "chat-gpt-35-turbo": {
        "userRoles": [
            "basic"
            ]
    }
},
"roles": {
    "basic": { // the name of the role
        "limits": {
            "chat-gpt-35-turbo": {
            "minute": "100000", //number of tokens per minute
            "day": "10000000", //number of tokens per day
            "week": "10000000", //number of tokens per week
            "month": "10000000", //number of tokens per month
            },
        "share": {
            "APPLICATION": {
                "invitation_ttl": "24",
                "max_accepted_users": "10"
                },
            "FILE": {
                "invitation_ttl": "24",
                "max_accepted_users": "10"
                }
            }
        }
    }
}
```
