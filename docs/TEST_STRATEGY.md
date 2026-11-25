# Test strategy

Tests mirror **CommaFeed** layers: fast unit tests, Quarkus-free **integration** tests against a real H2 instance and
HTTP server, and optional **E2E** for API docs UI (Playwright). PRESS uses **ScalaTest** + **Pekko HTTP TestKit** where
applicable, following [tablo2hdhomerun](https://github.com/bdina/tablo2hdhomerun) JUnit/ScalaTest wiring.

## Layers

| Layer | Scope | Tools |
|-------|--------|--------|
| Unit | Pure parsing, OPML import, keyword tokenization, date helpers | ScalaTest |
| Integration | Full HTTP app with MockWebServer for feeds, H2 file or mem | ScalaTest, RestAssured or sttp |
| Contract | OpenAPI paths vs [ROUTE_INVENTORY.md](ROUTE_INVENTORY.md) | `OpenApiRouteInventorySpec` |
| E2E | Browser against `/api-docs` or Redoc | Playwright (optional) |

## Fixtures

- Static RSS: two files `rss.xml` and `rss_2.xml` (second wave of items) under `backend/src/test/resources/feed/`,
  copied from CommaFeed test resources conceptually.
- OPML samples under `backend/src/test/resources/opml/` (`opml_v2.0.xml`, etc.).

## Integration test matrix (MVP)

Map to CommaFeed `commafeed-server` tests:

| CommaFeed reference | PRESS target |
|---------------------|--------------|
| `integration/rest/FeedIT` | Subscribe, fetch, entries, mark, OPML, refresh cooldown |
| `integration/rest/CategoryIT` | Tree, entries for `all` / id / `starred`, mark category |
| `integration/rest/UserIT` | initialSetup, settings, profile |
| `integration/rest/AdminIT` | user save/list/delete |
| `integration/rest/ServerIT` | server info, proxy optional |
| `e2e/DocumentationIT` | Served OpenAPI UI or static spec page |

## Auth in tests

- After `initialSetup`, use **HTTP Basic** with admin credentials on all secured routes.
- If cookie session is added, provide a test helper that performs login once and reuses cookies.

## CI gates

- `./gradlew test` must pass on each push (or equivalent inside Docker, see below).
- **Native image** build may run nightly or on release tags (slower); see [NATIVE_IMAGE.md](NATIVE_IMAGE.md).

## Docker validation (preferred)

Build the toolchain image once if needed (`docker build -t graalvm-dev:latest -f docker/press-ci-toolchain.Dockerfile .`), then:

- Full JVM test suite: `./scripts/docker-build gradle test --no-daemon --warning-mode all`
- Backend only: `./scripts/docker-build gradle :backend:test --no-daemon --warning-mode all`
- Frontend only: `./scripts/docker-build gradle :frontend:test --no-daemon --warning-mode all`
- Native metadata / image / smoke (after Graal-sensitive changes): see [README.md](../README.md) and [NATIVE_IMAGE.md](NATIVE_IMAGE.md)

Regression-focused backend areas: dedicated blocking dispatcher for JDBC/feed work, scheduler overlap guard,
bounded RSS/image HTTP reads, listing indexes (V009), `--healthcheck` probe and `AppConfig` version/env resolution
(`MainHealthcheckSpec`, `AppConfigSpec`), React 19 importmap & ES module asset assertions (`PressUiRoutesSpec`), and
OpenAPI/inventory parity (`OpenApiRouteInventorySpec`).

## Flaky tests

- **Awaitility**-style waits (max 15s) for background feed refresh after subscribe or mock feed swap.
- Mock feed server binds ephemeral port; base URL injected into tests.

## Coverage targets (soft)

- All paths in [openapi/press-api.yaml](openapi/press-api.yaml) have at least one **integration** happy-path test
  before MVP release; each `/rest/...` path must appear in [ROUTE_INVENTORY.md](ROUTE_INVENTORY.md)
  (enforced by `OpenApiRouteInventorySpec`).
- Error paths: 400/403/404/429 for feed/category/user flows that CommaFeed asserts.
