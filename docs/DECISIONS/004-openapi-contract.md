# ADR 004: OpenAPI as API source of truth

## Status

Accepted

## Context

Small implementation models need a single contract; CommaFeed exposes Swagger UI from annotated JAX-RS.

## Decision

- Maintain **[openapi/press-api.yaml](../openapi/press-api.yaml)** as the authoritative REST contract.
- Implementation PRs must update the spec when behavior or shapes change.

## Consequences

- Optional: generate Redoc static site or bundle Swagger UI under `/api-documentation` (CommaFeed path) for parity.
- Add CI check (openapi-diff or spectral) when tooling is available.
