## What shipped

- The early `413` logs one WARN line: method, raw path, checked `Content-Length`, limit and the trace id. On a path
  under `/anthropic/` its plain-text body is `prompt is too long: request body <length> bytes > <limit> maximum`;
  other routes keep `Request body is too large`. Both `413` branches go through `Proxy.rejectTooLarge`. No docs change.

## Verification

- `./gradlew checkstyleMain checkstyleTest` and `ProxyTest`: passed. `ResourceApiTest`: passed in CI.
- `validate explain-early-size-rejection --strict` before the archive, `validate --specs --strict` after: passed.

## Drift from design.md

None.

## Not done

- The `413` Core answers to an in-process call from a plugin (`VertxHostDelegate`) keeps the old body, without a log line.
