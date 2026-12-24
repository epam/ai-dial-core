# Proposal

## Why

Responses cache writes with different lifetimes are charged at one rate, and new Anthropic lifetimes are ignored.

## What Changes

- Extract every TTL bucket from the documented Anthropic Messages and OpenAI Responses usage shapes, including translated and streamed answers. Keep the raw label and order buckets by duration.
- Price each retained bucket at its own rate and write the same split and effective cache-write total to model analytics, including terminal background Responses jobs.

## Capabilities

### Modified Capabilities

- `app-to-model-accounting`: extends the cache-write analytics and pricing split to more usage shapes and background jobs.

## Impact

- Covers usage extraction, duration ordering, pricing and analytics in [issue #2542](https://github.com/epam/ai-dial-core/issues/2542), including its proposed choice to keep raw labels. It does not cover the issue's proposed validation of `ttl` condition values.
- Out of scope: changing the existing no-charge behavior of background jobs without parsed usage, TTL config validation, Chat Completions native TTL splits, other provider formats, normalizing labels, provider-specific TTL allowlists, and request-side cache controls.
- Existing configurations remain accepted. Pricing, spending counters and analytics can change for newly recognized buckets; the analytics cache-write total follows the total pricing uses, even when translated and parsed usage disagree.
- Supersedes: analytics-cache-ttl-key-router-pick D1 (the native cache-write counter no longer gates discovery).
