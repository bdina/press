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
  http --> routes[PressRoutesPlusGReader]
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

Convention: root package `press`. The MVP keeps **HTTP wiring** in two route objects; services and JDBC types follow the
tree below.

```text
backend/src/main/scala/press/
  backend/
    Main.scala
    config/AppConfig.scala
    db/SchemaMigrationRunner.scala
    api/
      PressRoutes.scala          # /rest/..., static assets, index.html
      GReaderRoutes.scala        # /api/greader.php/...
      AuthDirectives.scala
      JsonFormats.scala
      dto/Dtos.scala
    service/
      CategoryService.scala
      EntryService.scala
      FeedService.scala
      OpmlService.scala
      UserProfileService.scala
      ...
    repository/jdbc/
      EntryRef.scala
      JdbcFeedRepository.scala
      JdbcUserRepository.scala
      ...
    greader/
    feed/
    refresh/FeedRefreshScheduler.scala
    realtime/UiUpdateNotifier.scala
```

`frontend/`: `press.frontend` with `components/`, `pages/`, `ApiClient.scala`, `Router.scala` (the unused `:shared` module was retired in `b5059c2`).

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
  # demo-account-name = "demo"   # optional; blocks self-delete for that user when demo mode is on
  cache {
    entry-content-max = 2000
    entry-guid-max = 10000
    user-settings-max = 500
    category-tree-max = 500
    auth-cache-max = 500
    auth-cache-ttl = 5m
  }
}
# Override examples:
# -Dpress.http.port=9090
# PRESS_JDBC_URL=jdbc:h2:./data/press
```

## Modules

### `backend`

- **Entry point**: `Main` supports `--healthcheck` (lightweight loopback HTTP probe against `/rest/server/get` for Docker
  `HEALTHCHECK` and JVM AppCDS training; `9bbca48`), loads `AppConfig` (honoring `PRESS_*` environment overrides and
  `version.properties` / manifest version fallback; `dbcd348`, `9bbca48`), runs `SchemaMigrationRunner`, starts
  `Http().newServerAt(...).bind(route)` (with `pekko.http.server.enable-http2 = off` under Pekko HTTP 2.0.0; `7e75ad8`),
  and wires Pekko `CoordinatedShutdown` (`PhaseServiceUnbind` -> HTTP unbind, `PhaseServiceRequestsDone` -> stop
  `FeedRefreshScheduler`, `PhaseActorSystemTerminate` -> close `HikariDataSource`/H2 cleanly on `SIGTERM`).
- **Routes**: REST endpoints in `press.backend.api.PressRoutes` and Google Reader endpoints in
  `press.backend.api.GReaderRoutes` (`3fc65d2`), delegating to service objects.
- **Auth**:
  - **HTTP Basic** for API clients (CommaFeed OpenAPI `basicAuth`).
  - **Cookie session** optional for browser UI; document cookie name in `API_CONTRACT.md` once implemented.
  - **API key**: header `X-Press-Api-Key` matching `press_user.api_key`.
- **JSON**: **spray-json** via `pekko-http-spray-json`; DTOs live in `press.backend.api.dto` and reflection-free codecs
  in `press.backend.api.JsonFormats` (`2430308`; unused `:shared` module retired in `b5059c2`).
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
2. Resolve or create `feed` row by canonical `rss_url` (after redirects and HTML feed auto-discovery via `FeedDiscovery`).
3. **Fetch and parse** the feed URL with `RssHttpFetch` and `RssParser` (HTTP GET → HTML auto-discovery if webpage → ROME → list of items, extracting Dublin Core `<dc:creator>` authors when present).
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

## In-memory caching architecture

To optimize read latencies and bypass expensive operations (such as repeated PBKDF2 hashing or recursive category tree aggregation), Press provides a native-image-friendly in-memory caching subsystem in `press.backend.cache`.

### Design principles

- **Zero-reflection & Native-Image Compatible**: Built on top of `java.util.LinkedHashMap` with `accessOrder = true` inside a thread-safe wrapper (`LruCache[K, V]`). Avoids heavy caching frameworks (e.g., Caffeine) that require runtime bytecode generation or reflection.
- **Configurable capacities & TTL**: All cache sizes and time-to-live expiration are tuned via `press.cache` in `application.conf`.
- **Targeted invalidation**: Mutations in services immediately invalidate corresponding cache entries or matching subsets via predicate (`invalidateIf`).

### Cached tiers

#### 1. Immutable Data (Never Changes)
- **`entryContent`**: Caches parsed article content and title keyed by `entryId: Long`. Populated on feed refresh upserts and read-through on single-article detail lookups (`findEntryForUser`, `c77f550`). Once an entry is written, its body and title are static (updated in-place if upstream content upgrades).
- **`entryGuid`**: Caches `(feedId: Long, guid: String) -> entryId: Long` lookups. High-frequency feed refresh polling checks existing GUIDs against this cache to avoid duplicate inserts.

#### 2. Slow-Moving Data (Rarely Changes)
- **`userSettings`**: Caches decoded `UserSettings` keyed by `userId: Long`. Read on almost every UI page load; invalidated immediately when the user saves preferences in `UserSettingsService`.
- **`categoryTree`**: Caches `CategoryTree` structures keyed by `userId: Long` via `PressCache.categoriesForUser` (`ac3f709`). Invalidated on any category creation, rename, move, deletion, collapse toggle, or subscription feed assignment (both REST and GReader routes). Subtree resolution (`subtreeIdsInMemory`) runs in memory against cached rows rather than issuing per-folder recursive queries (`9e8f9d3`).
- **`unreadStats`**: Caches per-subscription unread counts and newest unread timestamps keyed by `(userId: Long, subscriptionId: Long)` (`press.cache.unread-stats-max`, default `5000`, with a `5m` safety TTL `press.cache.unread-stats-ttl`) (`9e8f9d3`, `0e297c6`, `6d58da9`). Uses version-guarded cache-aside (`unreadStatsForSubscriptions`) to prevent stale-read races during concurrent mutations, invalidates only the affected `(userId, subscriptionId)` entries on single-entry/feed marks, subscription edits, and shared-feed updates (leaving sibling feeds warm), and splits filtered vs. unfiltered SQL queries so a single filtered subscription never pulls unfiltered feeds into `feed_entry_content`.
- **`userAuthBasic`**: Caches authenticated `AuthUser` tuples keyed by `(username, rawPassword)` with a bounded 5-minute TTL. Shields the server from repeated 310,000-iteration PBKDF2 computations on Basic Auth clients while invalidating immediately upon password changes, profile edits, or user deletions.
- **`userAuthApiKey`**: Caches `AuthUser` keyed by API key string; invalidated on user edits, API key regeneration, or account deletion. After initial HTTP Basic sign-in, the Scala.js web UI caches the user's `apiKey` from `/rest/user/profile` and prefers `X-Press-Api-Key` on subsequent API calls (`5b27579`; with explicit Basic Auth on sign-in and single-retry Basic fallback + profile refresh if a key rotates), avoiding repeated PBKDF2 work on idle SSE reconnects and normal browsing.
- **`feedHttpState`**: Caches HTTP conditional header state (`etag` and `lastModified`) along with SHA-256 response body hash (`contentHash`) keyed by `feedId: Long`. Used during periodic feed refresh to send `If-None-Match` and `If-Modified-Since` headers (yielding `304 Not Modified`), and to identify identical unchanged bodies on `200 OK` responses from servers lacking conditional header support, bypassing XML parsing and database entry updates completely.

### Realtime SSE Updates (`UiUpdateNotifier`)
- `FeedService.refreshSingleFeedDetailed` publishes user-scoped `feed.refresh` SSE notifications (`treeChanged = true`, `entriesChanged = true`) after committing entry changes and invalidating `unreadStats` (`f624b9f`), keeping open Reader tabs synchronized with scheduled and manual refreshes while staying silent on `304 Not Modified`, `UnchangedHash`, and zero-change parses.
- Short-lived `/rest/ui/events` tokens (`expiresInSeconds = 300`) are pruned lazily on token issuance, validation, and `sse.tokens.active` gauge reads so idle gauges drop cleanly to `0` after expiration, and are revoked immediately on password changes, API-key rotation, admin user updates, or account deletion (`432c4e6`).

### Database Query & Write Optimization (H2 MVStore)
To avoid unnecessary CLOB scans and prevent write amplification on flash/SSD media:
- **PK-first single-entry detail lookup (`c77f550`):** `JdbcFeedEntryRepository.findEntryForUser` resolves numeric `statusId` requests starting `FROM feed_entry_status` via primary key (`WHERE fes.id = ? AND fes.user_id = ?`) and reads `title`/`content` through `PressCache.entryContent` after verifying ownership, eliminating full `feed_entry`/`feed_entry_content` scans.
- **Index-driven starred & read queries (`717139e`):** `listEntries` (`EntryScope.Starred`, `readType = READ`) and `greaderListItemCandidates` (`onlyStarred = true`) use `INNER JOIN` on `feed_entry_status` (driving starred queries directly from `idx_fes_user_starred (user_id, starred)`) instead of `LEFT JOIN` over `feed_entry`.
- **Batched GReader status row creation (`f7103e8`):** `GReaderService.streamItemsIdsJson` creates missing `feed_entry_status` rows in a single transaction via `JdbcFeedEntryRepository.ensureEntryStatusRows` reusing prepared statements rather than per-row auto-commit writes.
- **Deferred `feed_entry_content` joins (`9e8f9d3`, `0e297c6`):** Unfiltered unread aggregations (`unreadStatsBySubscriptions`, split cleanly between unfiltered and filtered subscriptions), entry pagination (`listEntries`), GReader ID listings (`greaderListItemCandidates`), and bulk mark operations (`markScope`) check whether scoped subscriptions define a text filter first; when unfiltered and without keyword search, queries skip or defer joining `feed_entry_content` until after `LIMIT`/`OFFSET` pagination (derived-table fast path).
- **Deferred `feed.last_refresh` persistence (`b2ffa9c`):** Healthy feeds (`error_count == 0`) returning `304 Not Modified` or `UnchangedHash` keep their latest `last_refresh` timestamp in memory and only persist to H2 at most once per `press.refresh.timestamp-persist-interval` (default `1h`, `0s` disables) or on graceful `CoordinatedShutdown` (`PhaseBeforeActorSystemTerminate`), while content updates, failures, error recoveries, and manual refreshes write through immediately.
- **`COMPRESS=TRUE`**: Page/chunk compression in MVStore reduces physical write footprint by ~60-70%.
- **`WRITE_DELAY=10000`**: MVStore dirty chunk flushes are coalesced into 10-second batches instead of the default 500ms sync frequency.
- **`TRACE_LEVEL_FILE=0`**: Disables `.trace.db` transaction logging to avoid unnecessary file I/O.
- **`CACHE_SIZE=65536`**: Retains 64MB of data pages in memory, reducing eviction and page churn.
- **`DataSourceBuilder.tuneH2Url`**: Automatically enforces these tuning parameters across all file-based H2 connections, even when external runtime arguments or container scripts pass an unparameterized JDBC path.

## Concurrency and transactions

- One **HikariCP** pool (`maximumPoolSize = 8`); interactive JDBC route work runs on **`press-blocking-dispatcher`** (`fixed-pool-size = 8`, `allow-core-timeout = off`), while background outbound RSS polling runs on an isolated **`press-refresh-dispatcher`** (`fixed-pool-size = 4`, `allow-core-timeout = off`) (`824402f`). All Pekko thread-pool dispatchers (`default-dispatcher`, `internal-dispatcher`, `press-blocking-dispatcher`, `press-refresh-dispatcher`) set `allow-core-timeout = off` to eliminate idle OS thread teardown/respawn churn.
- **One transaction per command** for MVP: `DbTx.withTransaction(ds)(f)`.
- **Refresh scheduler**: single non-blocking coordinator (`FeedRefreshScheduler` tracks in-flight ticks asynchronously via `Future.onComplete` without parking a thread in `Await.result`; `824402f`).

## Security notes

- Store **PBKDF2** outputs only (see [DATA_MODEL.md](DATA_MODEL.md)); never log secrets.
- **Initial setup**: single-use when `press_user` count is zero; return 400 afterward (CommaFeed behavior).
- **Admin** routes require `ADMIN` role.
- **Request ID hygiene (`b2ffa9c`):** Incoming `X-Request-ID` headers are validated (`<= 64` `[A-Za-z0-9._-]` characters, otherwise replaced with a fresh UUID) and strictly scoped via `try`/`finally` across `RequestLoggingDirectives` and `RouteBlocking.run` to prevent log injection and cross-request MDC leakage.

## Observability

- Structured logging (SLF4J + Logback) with sanitized `X-Request-Id` propagated across async boundaries (`b2ffa9c`). Routine healthy `/rest/server/get` healthcheck access logs, `authSuccess` logs (`b2ffa9c`), and zero-change/zero-error `feedRefreshTick` summaries (`824402f`) log at `DEBUG` to keep `press.log` quiet while idle (failures and `5xx` responses remain `WARN`/`ERROR`).
- **Scalarometer telemetry (`press.backend.metrics.PressMetrics`; `bbb345c`, `c496c22`, `8ea415f`, `824402f`):**
  - Embeds zero-dependency `com.scalarometer:scalarometer_3` (Scala 3 LTS, GraalVM Native Image safe with zero reflection config) tracking:
    - **Fixed lifetime counters:** HTTP requests (`total`, `2xx`–`5xx`, `errors`, `healthcheck`, `greader`), authentication (`basic`, `api_key`, `failure`, `greader` auth & ClientLogin), feed refresh ticks & per-feed outcomes (`ok`, `not_modified`, `unchanged_hash`, `updated`, `fetch_failed`, `parse_failed`, `db_failed`, `entries.inserted`, `entries.updated`, and `entries.upserted` reflecting actual DB mutations `inserted + updated` rather than raw RSS item counts), SSE events (`published`, `dropped`), and all 8 in-memory LRU caches (`hits`, `misses`, `evictions`, `ttl_expired`).
    - **Resettable interval distributions:** bounded-snapshot `Histogram`s (`http.latency.ms`, `refresh.tick.duration.ms`, `refresh.feed.duration.ms`, default 128 snapshots) and O(1) `AggregateCounter`s (`refresh.ticks.due`, `refresh.feed.bytes`). Healthcheck probes (`/rest/server/get`) and long-lived SSE streams (`/rest/ui/events`) are excluded from `http.latency.ms`.
    - **Live fixed gauges:** `http.inflight`, all 8 LRU cache `.size` gauges, `sse.subscribers.active`, `sse.tokens.active`, HikariCP pool gauges (`db.pool.{active,idle,total,waiting}`), and runtime memory/uptime gauges.
  - **Idle-gated periodic logging:** `PeriodicReporter` emits single-line `[press:metrics]` summaries (`logfmt` or `json`) every `5m` by default via dedicated `press.backend.metrics` Logback logger routed to `STDOUT` only (`additivity="false"`, preventing extra writes to `press.log`), and skips reporting entirely when no user/API requests, actual feed entry changes, auth/SSE events, or refresh failures occurred since the last emission (ignoring `/rest/server/get` healthchecks, zero-due ticks, and `304`/`UnchangedHash`-only refresh ticks; `824402f`). Flushes and closes cleanly in Pekko `CoordinatedShutdown`.
  - **Admin HTTP endpoint (`GET /rest/admin/metrics`):** Admin-only with `Cache-Control: no-store` and `X-Content-Type-Options: nosniff`; returns backward-compatible JSON (`{"users":...,"feeds":...,"metrics":{...}}`) or optional `?format=logfmt` and `?reset=true`. Optional JMX exposure (`press.metrics.jmx-enabled`) in JVM mode.

## Related documents

- [DATA_MODEL.md](DATA_MODEL.md)
- [db/V001__init.sql](db/V001__init.sql)
- [API_CONTRACT.md](API_CONTRACT.md)
- [openapi/press-api.yaml](openapi/press-api.yaml)
- [NATIVE_IMAGE.md](NATIVE_IMAGE.md)
