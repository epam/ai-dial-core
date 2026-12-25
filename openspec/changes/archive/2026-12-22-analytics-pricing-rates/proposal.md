# Proposal

## Why

A model's `pricing` can choose its rates per call with a decision tree, for example higher prompt and completion rates
when `promptTokens` is above a threshold. The analytics row carries the resulting price and the token counts, but not
the rates Core applied. So a consumer cannot tell which branch priced a call, cannot split the price into its parts, and
cannot see when a config change moved calls to other rates.

## What Changes

- The row of a `Model` pass that Core priced per token gets `token_usage.rates`, right after `deployment_price`: the
  rate per token Core applied to each kind of token it priced. `prompt` is for the prompt tokens that were neither read
  from nor written to a cache, `completion` for the completion tokens and `cache_read` for the cached tokens.
  `cache_write` is for the cache-write tokens no TTL bucket covers. `cache_write_by_ttl` is an object of TTL to rate,
  one per TTL bucket.
- Each rate is the one in effect. A cache rate is the prompt rate when `cacheRead` or `cacheWrite` is unset, or when its
  decision tree ends at a branch left out.
- The rates are JSON numbers in plain notation (`0.0000025`, not `2.5E-6`). Each rate times the tokens it priced,
  summed, is `deployment_price`. Those tokens are the row's counts, unless the answer reports its cache counts only in
  `custom_fields.upstream_usage`.
- A background Responses job's row carries the rates of the job's call.

Out of scope:
- A name for a branch of a pricing tree, such as a `label` on a leaf. It is a config field, and a Core without it
  refuses a config that uses it. That is a separate change, if rates turn out not to be enough.
- Rates of a model priced per character (`unit: char_without_whitespace`). They multiply characters, which the row
  does not carry, and they cannot be a tree, so the config already states them.
- Rates on a row whose `deployment_price` is not Core's own price: an application, alias or router row (its `price`
  rolls up the calls below it), a model whose upstream reports the cost itself, and a call whose price is zero.
- `rates` in a client's `statistics.usage_per_model`.
- The service tier of a call. A pricing tree can test `serviceTier`, but recording it is a separate field.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `app-to-model-accounting`: adds "Rates in the analytics row".

## Impact

- No issue. An analytics consumer that reports cost by pricing branch (for example, the calls billed at a long-context
  rate) needs the rates. Today it can only compare `prompt_tokens` with a threshold copied from the config, which goes
  wrong whenever the config changes. This change covers the rates of every call Core prices per token. Branch names
  are left out (above).
- Code: the `server` module only: the cost calculation, the usage Core keeps for the row, and the row writer.
- Records: a new optional object in the analytics row. No config field changes, and no Redis or blob record changes.
- Dependency: a consumer that maps row fields to columns shows the rates only after it maps them. That work is outside
  this PR.
