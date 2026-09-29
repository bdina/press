# PRESS documentation

**PRESS** (*Poor-man's RSS Easy Syndication Stack*) is a self-hosted RSS reader MVP, CommaFeed-inspired,
implemented with Scala 3 (Pekko HTTP), Scala.js (scalajs-react), H2 via plain JDBC, and a GraalVM native-image
target. Design references: [CommaFeed](https://github.com/Athou/commafeed),
[tablo2hdhomerun Gradle/docs patterns](https://github.com/bdina/tablo2hdhomerun).

## Reading order for implementers

1. [ARCHITECTURE.md](ARCHITECTURE.md) — components, boundaries, streams, and auth.
2. [DATA_MODEL.md](DATA_MODEL.md) — entities, tables, indexes, repository seams for CrispDb later.
3. [db/](db/) — canonical versioned H2 DDL migrations (V001 through V009, mirrored with backend migration resources).
4. [MIGRATIONS.md](MIGRATIONS.md) — how schema versions are applied on startup.
5. [API_CONTRACT.md](API_CONTRACT.md) — REST catalog and behavioral notes vs CommaFeed.
6. [openapi/press-api.yaml](openapi/press-api.yaml) — **source of truth** for request/response shapes (OpenAPI 3.1).
7. [TEST_STRATEGY.md](TEST_STRATEGY.md) — unit, integration, and optional E2E mirrors of CommaFeed tests.
8. [NATIVE_IMAGE.md](NATIVE_IMAGE.md) — GraalVM constraints and CI/build expectations.
9. [IMPLEMENTATION_PLAN.md](IMPLEMENTATION_PLAN.md) — phased work breakdown for small models.
10. [DECISIONS/](DECISIONS/) — ADRs for locked-in choices.
11. [ROUTE_INVENTORY.md](ROUTE_INVENTORY.md) — implemented REST + Google Reader paths vs OpenAPI scope.
12. [DOC_IMPLEMENTATION_GAPS.md](DOC_IMPLEMENTATION_GAPS.md) — reconciled doc/code decisions (see register).

## Repository layout

| Path | Role |
|------|------|
| `shared/` | JVM DTOs and JSON codecs kept in sync with OpenAPI (MVP hand parity). |
| `backend/` | Pekko HTTP routes (`api/PressRoutes`, `api/GReaderRoutes`), services, JDBC, refresh scheduler, OPML. |
| `frontend/` | Scala.js + scalajs-react UI. |
| `docs/` | Architecture, OpenAPI contract, migrations mirror under `docs/db/`, ADRs. |

## Conventions

- **JDK 25** for Gradle, tests, and local JVM runs (see [IMPLEMENTATION_PLAN.md](IMPLEMENTATION_PLAN.md) toolchain section).
- API base path: `/rest/...` (CommaFeed-compatible layout).
- JSON via **spray-json** (`pekko-http-spray-json`); entity JSON must match `press-api.yaml`.
- Line length in authored docs and Scala: **120 characters** max where practical.
- Indent: **2 spaces**; spaces only, no tabs.
