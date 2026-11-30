# Proposal

## Why

An alias can set headers on the calls it forwards: `defaultHeaders`. They fill a gap only: a value the client sent
wins, as for any deployment. That is right for a default, and it is not enough when the header tells the target what
the alias stands for. An alias in front of a router is the case: several aliases share one router and each tells it,
in a header, which group of deployments to choose from. A caller who may call one alias can send the header value of
another alias, and the router then chooses from that other group. What the caller pays with still follows the alias
that was called: a budget whose package names that alias covers the call.

So an admin needs a way to say "this header is the alias's, not the client's".

## What Changes

- An alias of type `model`, `application` or `router` may declare `overrideHeaders`: headers the alias pass sets on
  the request it forwards to the target, in place of a value the client sent and of a `defaultHeaders` value of the
  same name. The target pass reads them as headers the client sent, as it does `defaultHeaders`. They are set on the
  requests on which `defaultHeaders` are set: chat and legacy completions, embeddings, Responses and Messages, token
  count included. A deployment feature request (rate, tokenize, truncate prompt, configuration) and an MCP call take none.
- A listing entry of an alias shows no override headers, as it shows no default headers.
- A stored alias (`/v1/aliases/public/`, `/v1/aliases/platform/`) keeps `overrideHeaders`. An alias of type `toolset`
  has none, as for `defaultHeaders`: the config file ignores them, and a `PUT` with them answers `400`.
- Unchanged: `defaultHeaders` of an alias and of every deployment (a client's value wins), a direct call of the
  target, which headers Core forwards to an origin.

Out of scope:

- `overrideHeaders` on a deployment that is not an alias.
- Dropping or renaming client headers, and rules on which header names an alias may set: Core checks no name, as for
  `defaultHeaders`.
- Putting the request's headers back between the candidates of a router. The headers of a candidate that is an alias
  stay on the request after the candidate fails, as its `defaultHeaders` do today (design.md, Risks).
- The copy of `X-CONVERSATION-ID` and `X-JOB-TITLE` that Core keeps in the per-request key: it is taken before the
  alias sets its headers, so it holds the client's value (design.md, Risks).

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `deployment-aliases`: ADDED "Override headers of an alias"; MODIFIED "Alias in the config" and "Alias in public
  storage" (the field joins the ones an alias has and a stored alias keeps), "Default headers of an alias" (a default
  is not set under a name an override declares), "Stored alias validated on write" (refused on a toolset alias) and
  "Content of an alias entry" (not shown in a listing).

## Impact

- Code: `config` module (the alias entity) and `server` module (the alias pass, the stored alias codec, the
  enhancement step that applies default headers). One new config field, `overrideHeaders`; no setting.
- Records: a stored alias blob may hold `overrideHeaders`. The analytics row of an alias pass shows the override's
  value among its request headers, not the value the client sent.
- Motivation: alias-router-target decision 5 made an alias's headers work as a deployment's defaults, so that a
  client's value wins, and left the other behaviour for when it is needed. Packages matched along the call chain
  (issue #2366) make it needed: the alias in the chain decides which budget covers the call, while the header the
  client may replace decides what the router chooses. No issue asks for this field yet. Of that mismatch this change
  covers the header; it changes nothing in how a budget is matched.
- Dependencies: none. Related: router-candidate-grant, a separate change, lets a router grant the deployments it
  chooses; with it, a header that bounds the router's choice also bounds what a caller can reach.
