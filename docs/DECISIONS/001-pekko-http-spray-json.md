# ADR 001: Pekko HTTP and spray-json

## Status

Accepted (supersedes json4s decision; aligns with [tablo2hdhomerun](https://github.com/bdina/tablo2hdhomerun))

## Context

PRESS needs a Scala-first HTTP server with backpressure-friendly streaming for feed refresh and ingestion. Native-image
and simplicity favor minimal reflection on the JSON path.

## Decision

- Use **Pekko HTTP** for routing and **Pekko Streams** for batching/throttling.
- Use **`pekko-http-spray-json`** (spray-json codecs) for JSON request and response bodies on the JVM.

## Consequences

- Define `RootJsonFormat` (or equivalent) for every DTO aligned with [openapi/press-api.yaml](../openapi/press-api.yaml).
- spray-json is largely **reflection-free**, which helps GraalVM native-image versus Jackson/json4s stacks.
- Matches the reference Gradle project dependency set (`pekko-http-spray-json_3`).
