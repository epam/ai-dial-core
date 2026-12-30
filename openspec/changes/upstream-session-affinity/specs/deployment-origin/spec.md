## MODIFIED Requirements

### Requirement: Upstream choice and the attempt bound
Core SHALL choose the upstream for each attempt from the model's `upstreams` through the tiered, weighted balancer,
unless a pin decides it (`X-UPSTREAM-ID`, a Responses reasoning item, the session pick, the cache entry; see
upstream-cache-affinity), and SHALL make at most `min(maxRetryAttempts, number of upstreams)` attempts per request
(`maxRetryAttempts` defaults to 1). A deployment without `upstreams` SHALL get one synthetic upstream whose endpoint
and id are its serving endpoint.

#### Scenario: Default is one attempt
- **WHEN** a model has two upstreams and no `maxRetryAttempts`, and the first upstream answers 503
- **THEN** Core makes no second attempt and the client gets `502` with the message `No route`

#### Scenario: Retry within the bound
- **WHEN** the same model has `maxRetryAttempts: 2` and the first upstream answers 503 and the second 200
- **THEN** the origin receives two requests and the client gets the 200 with `X-UPSTREAM-ATTEMPTS: 2`
