# Architecture

## Goals

- Deliver a **core MVP** RSS reader: users and auth, categories, subscriptions, entries, read/star/tag, OPML import/export,
  server info.
- Match **CommaFeed REST paths and semantics** closely so tests and clients can port with minimal drift.
- Keep persistence behind **narrow repository traits** so **CrispDb CDB** can replace JDBC later without route changes.

## High-level diagram

```mermaid
flowchart LR
  ui[ScalaJsReact] --> http[PekkoHttpServer]
  http --> routes[RouteModules]
  routes --> auth[AuthDirective]
  routes --> svc[ApplicationServices]
  svc --> repo[JdbcRepositories]
  repo --> h2[H2]
  svc --> fetch[FeedFetchParse]
  fetch --> svc
  svc --> opml[OpmlImportExport]
  sched[RefreshScheduler] --> svc
```

## Package layout (backend)

Convention: root package `press`. Implementers mirror this tree so small models do not invent competing layouts.

```text
backend/src/main/scala/press/
  backend/
    Main.scala
    config/AppConfig.scala
    db/DbTx.scala
    db/SchemaMigrationRunner.scala
    auth/AuthDirectives.scala
    routes/
      AdminRoutes.scala
      CategoryRoutes.scala
      EntryRoutes.scala
      FeedRoutes.scala
      ServerRoutes.scala
      UserRoutes.scala
    service/
      CategoryService.scala
      EntryService.scala
      FeedFetchService.scala
      OpmlService.scala
      ServerInfoService.scala
      SubscriptionService.scala
      UserService.scala
    repository/
      FeedRepository.scala
      UserRepository.scala
      ... (one trait per aggregate)
    repository/jdbc/
      JdbcFeedRepository.scala
      JdbcUserRepository.scala
      ...
```

`shared/` (optional MVP): `press.shared.dto` for enums and case classes shared with Scala.js if cross-compilation is
enabled later.

`frontend/`: `press.frontend` with `components/`, `pages/`, `services/ApiClient.scala`, `Router.scala`.

## Configuration (Typesafe Config / HOCON)

- Primary file: `backend/src/main/resources/application.conf` merged with **`reference.conf`** fragments from Pekko JARs
  (via `mergeReferenceConf` in Gradle, same pattern as [tablo2hdhomerun](https://github.com/bdina/tablo2hdhomerun)).
- Override with environment variables or system properties where noted below.

Illustrative keys (names may be adjusted in code; document final keys in `AppConfig`):

```hocon
press {
  http.host = "0.0.0.0"
  http.port = 8082
  jdbc {
    url = "jdbc:h2:./data/press"
    user = "sa"
    password = ""
  }
  allow-registrations = false
  image-proxy-enabled = false
  demo-account-enabled = false
}
# Override examples:
# -Dpress.http.port=9090
# PRESS_JDBC_URL=jdbc:h2:./data/press
```

## Modules

### `shared`

- Case classes / opaque types for IDs where helpful.
- Enums: `ReadingMode` (`ALL` | `UNREAD`), `ReadingOrder` (`ASC` | `DESC`).
- No JVM-only dependencies unless the module is JVM-only for MVP (see IMPLEMENTATION_PLAN).

### `backend`

- **Entry point**: `Main` creates `ActorSystem`, loads `AppConfig`, runs `SchemaMigrationRunner`, starts `Http().bindAndHandle`.
- **Routes**: one file per resource in `routes.*`, delegating to a **pure** `service` trait (returns `Future` or `Either`).
- **Auth**:
  - **HTTP Basic** for API clients (CommaFeed OpenAPI `basicAuth`).
  - **Cookie session** optional for browser UI; document cookie name in `API_CONTRACT.md` once implemented.
  - **API key**: header `X-Press-Api-Key` matching `press_user.api_key`.
- **JSON**: **spray-json** via `pekko-http-spray-json`; codecs live next to DTOs or in `press.backend.json.Formats`.
- **Streams**:
  - **Feed refresh**: `org.apache.pekko.stream.scaladsl.Source` / `Flow` with per-host throttle (e.g. `Flow.throttle`).
  - **OPML import**: parse with **scala-xml**, emit subscription intents as a stream with bounded parallelism.
  - **Entry listing**: JDBC returns rows; map to DTOs in a `Flow` if sanitization grows.

### Feed parsing (RSS / Atom)

- Use **ROME** (`com.rometools:rome` and modules as needed) for RSS and Atom ingestion — same family as CommaFeed.
- Use **scala-xml** for **OPML** outlines (not for general feed parsing in MVP).

### `frontend`

- **scalajs-react**: router, fetch-based API client, local or small global state.
- Gradle Scala.js: use a maintained **Scala.js Gradle** setup (e.g. community `scalajs-gradle` / platform plugin); align
  versions with Scala 3 in Phase 0.

## Subscribe and first-fetch flow (CommaFeed-aligned)

MVP behavior matches CommaFeed: **`POST /rest/feed/subscribe` performs an initial fetch synchronously** before returning, so
the UI can list entries immediately afterward (tests assume this).

1. Authenticate user; validate body (`SubscribeRequest`).
2. Resolve or create `feed` row by canonical `rss_url` (after redirects).
3. **Fetch and parse** the feed URL with `FeedFetchService` (HTTP GET → ROME → list of items).
4. Upsert `feed_entry` / `feed_entry_content` rows keyed by `(feed_id, guid)`.
5. Create `feed_subscription` for this user; if new entries appeared, create **`feed_entry_status`** rows
   (`is_read = false` by default) for this user + subscription + each entry.
6. Return subscription id as JSON number.
7. Background **refresh scheduler** (Phase 5) repeats fetch on an interval for existing subscriptions.

If fetch fails during subscribe, return an error (e.g. 503) and do not leave orphan subscription rows (transaction boundary
around steps 2–5).

## Key services

| Service | Responsibility |
|---------|----------------|
| `UserService` | Registration, initial setup, PBKDF2 password hashing, API keys, roles. |
| `CategoryService` | Tree, collapse, unread counts aggregation. |
| `SubscriptionService` | Subscribe (with initial fetch), unsubscribe, modify, refresh triggers. |
| `EntryService` | List by feed/category/all/starred, mark read/unread, star, tags. |
| `FeedFetchService` | HTTP GET, ROME parse, normalize, dedupe by `(feed_id, guid)`. |
| `OpmlService` | Import/export; map outline to categories and subscriptions. |
| `ServerInfoService` | Build `ServerInfo` for `/rest/server/get`. |

## Illustrative patterns (small models)

### Repository trait + JDBC implementation

Shape only — method names and types will align with services.

```scala
// repository/FeedRepository.scala
trait FeedRepository:
  def findByRssUrl(conn: java.sql.Connection, rssUrl: String): Option[FeedRow]
  def insert(conn: java.sql.Connection, row: FeedRowInsert): Long

// repository/jdbc/JdbcFeedRepository.scala
final class JdbcFeedRepository extends FeedRepository:
  def findByRssUrl(conn: java.sql.Connection, rssUrl: String): Option[FeedRow] =
    val st = conn.prepareStatement("SELECT id, rss_url, title FROM feed WHERE rss_url = ?")
    try
      st.setString(1, rssUrl)
      val rs = st.executeQuery()
      try Option.when(rs.next())(FeedRow(rs.getLong("id"), rs.getString("rss_url"), rs.getString("title")))
      finally rs.close()
    finally st.close()
```

### Route delegating to service (spray-json)

Shape only — use `as[SubscribeRequest]` from `SprayJsonSupport` mixed into `Directives`.

```scala
// routes/FeedRoutes.scala (sketch)
path("rest" / "feed" / "subscribe"):
  post:
    authenticateBasicRealmAsync("press", authenticator):
      entity(as[SubscribeRequest]): req =>
        complete(subscriptionService.subscribe(userId, req).map(id => HttpEntity(`application/json`, id.toString)))
```

## Concurrency and transactions

- One **HikariCP** pool; JDBC work runs on **`blocking`** execution context or Pekko `blocking` dispatcher.
- **One transaction per command** for MVP: `DbTx.withTransaction(ds)(f)`.
- **Refresh scheduler**: single coordinator; avoid unbounded fan-out to DB.

## Security notes

- Store **PBKDF2** outputs only (see [DATA_MODEL.md](DATA_MODEL.md)); never log secrets.
- **Initial setup**: single-use when `press_user` count is zero; return 400 afterward (CommaFeed behavior).
- **Admin** routes require `ADMIN` role.

## Observability

- Structured logging (SLF4J) with optional `X-Request-Id`.
- `/rest/admin/metrics` may return a simple JSON snapshot for MVP.

## Related documents

- [DATA_MODEL.md](DATA_MODEL.md)
- [db/V001__init.sql](db/V001__init.sql)
- [API_CONTRACT.md](API_CONTRACT.md)
- [openapi/press-api.yaml](openapi/press-api.yaml)
- [NATIVE_IMAGE.md](NATIVE_IMAGE.md)
