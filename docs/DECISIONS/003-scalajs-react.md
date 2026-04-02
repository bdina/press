# ADR 003: Scala.js frontend with scalajs-react

## Status

Accepted

## Context

UI should stay in the Scala ecosystem alongside the backend MVP.

## Decision

- Use **Scala.js** with **scalajs-react** for components and routing.

## Consequences

- Facades for DOM and possibly a small CSS solution (e.g. inline styles or Slinky alternative) TBD at implementation.
- OpenAPI remains contract for hand-written fetch clients unless codegen is added later.
