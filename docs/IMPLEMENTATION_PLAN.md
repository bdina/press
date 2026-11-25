# Implementation plan (phased)

Work is ordered so each phase produces a vertical slice or a hard boundary testable on its own. Small models should
take **one phase** or a **single work item** within a phase.

## JDK and build toolchain

- **Java / JDK: 25** (`JAVA_HOME` and Gradle must run on JDK 25; matches GraalVM 25i6 / GraalVM CE 25.6.5.1 in the
  local `graalvm-dev:latest` image and Dockerfiles; `98307f4`).
- **Gradle**: `9.9.2` (matches `graalvm-dev:latest` and Dockerfiles; pure-Java `com.palantir.git-version` `1.0.0` with
  JGit/Guava CVE constraints per `dbcd348`).

### Running Gradle / Scala without a local JDK (Docker)

When the host has no JDK on `PATH` (common in CI sandboxes or minimal agents), run Gradle inside the
**`graalvm-dev:latest`** image using **`./scripts/docker-build`** from the repository root (`PWD` must be this repo).

1. **Wrapper script** (always invoke from the repo root):

   ```bash
   ./scripts/docker-build gradle clean test --warning-mode all
   ```

   Defaults: `IMAGE=graalvm-dev`, `TAG=latest`, `MEMORY=8gb`. One-shot invocations do not publish `8082` unless
   `PRESS_PUBLISH_HTTP_PORT=1`. Override with `IMAGE=... TAG=... MEMORY=...` in the environment if needed.

2. **Equivalent `docker run`** (matches a **one-shot** `./scripts/docker-build` invocation: **no** `-p` by default,
   avoiding collisions on `8082`. Add `-p "127.0.0.1:${PRESS_HTTP_PORT:-8082}:8082"` when you need host access to HTTP,
   or use interactive `./scripts/docker-build` / `PRESS_PUBLISH_HTTP_PORT=1`; see `README.md`.)

   ```bash
   GIT_PROJECT="${PWD##*/}"
   mkdir -p "${PWD}/.gradle-docker" "${PWD}/.gradle-project-docker"
   docker run --name "${GIT_PROJECT}-build-$(date +%s)" \
     -e JAVA_TOOL_OPTIONS="--sun-misc-unsafe-memory-access=allow" \
     -e GRADLE_USER_HOME="/git/${GIT_PROJECT}/.gradle-docker" \
     -e GRADLE_OPTS="-Dorg.gradle.projectcachedir=/git/${GIT_PROJECT}/.gradle-project-docker" \
     -i --rm \
     -v "$PWD:/git/${GIT_PROJECT}/" \
     -w "/git/${GIT_PROJECT}" \
     --memory="${MEMORY:-8gb}" \
     graalvm-dev:latest \
     bash -lc 'gradle clean compileScala compileTestScala test --warning-mode all'
   ```

Use **`-i`** (not `-it`) when passing a non-interactive command so stdin is not a TTY. The image supplies JDK 25,
Gradle (if not, the wrapper downloads it on first run), and Scala via Gradle’s Scala plugin.

**Agents**: use `./scripts/docker-build` from the repo root for compile/test tasks instead of asking the user to
install Java or relying on a personal `~/bin/docker-build` copy; document any new JVM flags or image name changes here.

## Phase 0 — Gradle multi-module skeleton

- [x] Root `settings.gradle` with `press`, `shared`, `backend`, `frontend`.
- [x] Apply patterns from [tablo2hdhomerun](https://github.com/bdina/tablo2hdhomerun): Scala 3 compiler flags,
  `shadowJar`, `nativeImage` convention plugin in `buildSrc`, test logging.
- [x] `git-version` (or equivalent) for artifact version from git; `application.conf` `app-version` is substituted from
  `project.version` at resource processing time.
- [x] `shared`: cross `jvm-js` if DTOs are shared; otherwise JVM-only `shared` for MVP with hand-maintained parity to
  OpenAPI.
- [x] `backend`: `application` plugin, main class, `mergeReferenceConf` task for Pekko if needed.
- [x] `frontend`: Scala.js plugin (community Gradle plugin suitable for Scala 3), scalajs-react deps, fastLink JS for dev.

**Pinned dependency coordinates** (bump only intentionally; mirror tablo2hdhomerun `build.gradle` ext block; updated in `470f945`, `7e75ad8`, `d2a9f0b`):

| Artifact | Version |
|----------|---------|
| Scala 3 (`scala3-library_3`) | 3.10.1 |
| Pekko Core (`pekko-actor_3`, `pekko-stream_3`) | 2.0.0 |
| Pekko HTTP (`pekko-http_3`, `pekko-http-spray-json_3`, testkits) | 2.0.0 |
| ScalaTest (`scalatest_3`) | 3.2.20 |
| Logback classic | 1.6.8 |
| Typesafe Config | 1.4.10 |
| H2 (JDBC) | 2.5.252 |
| HikariCP | 7.1.0 |
| ROME (`com.rometools:rome`) | 2.1.0 |
| scala-xml | 2.5.0 (Scala 3) |
| OkHttp MockWebServer (test) | 5.5.1 |
| Gradle Shadow plugin (`com.gradleup.shadow`) | 9.6.1 |
| Scala.js Gradle plugin (`org.podval.tools.scalajs`) | 2.3.1 |
| Scala.js (`scalajs-library`, linker) | 1.23.0 |
| scalajs-react (`core_sjs1_3`, `facade_sjs1_3`) | 4.1.0 |
| React / ReactDOM (`index.html` ESM importmap & `frontend/package.json`) | 19.3.1 |

**Exit**: `./gradlew test` runs on **JDK 25** (empty or smoke), `backend` starts with health stub.

## Phase 1 — Data and migrations

- [x] H2 JDBC URL default `jdbc:h2:./data/press` (document `MODE=PostgreSQL` only if you enable it for SQL portability).
- [x] Copy [db/V001__init.sql](db/V001__init.sql) to `backend/src/main/resources/db/migration/V001__init.sql` (same content).
- [x] Implement `SchemaMigrationRunner` plus `Jdbc*` repositories behind traits in `backend`.

**Exit**: integration test creates schema, inserts fixture user in `press_user`, queries back.

## Phase 2 — Auth and user lifecycle

- [x] `POST /rest/user/initialSetup` when DB has zero users.
- [x] Basic auth + optional API key verification directive.
- [x] `GET/POST /rest/user/settings`, `GET/POST /rest/user/profile`, registration if enabled.
- [x] Admin user management per OpenAPI (minimal subset).

**Exit**: scripted login and settings round-trip test.

## Phase 3 — Categories and subscription tree

- [x] `GET /rest/category/get`, unread counts, collapse, add/delete/modify.
- [x] `GET /rest/category/entries` with `all`, numeric id, `starred`, paging, keywords, tag.
- [x] `POST /rest/category/mark`.

**Exit**: parity tests mirroring `CategoryIT` patterns from CommaFeed (see [TEST_STRATEGY.md](TEST_STRATEGY.md)).

## Phase 4 — Feeds and entries

- [x] `POST /rest/feed/fetch`, subscribe (**synchronous initial fetch** before response; see [ARCHITECTURE.md](ARCHITECTURE.md)),
  unsubscribe, get, entries (`readType` **ALL** / **UNREAD**), mark, refreshAll, modify (MVP fields only).
- [x] `GET/POST` entry mark, star, tags.
- [x] OPML import/export.
- [x] RSS proxy endpoints `entriesAsFeed` / `category/entriesAsFeed` if in OpenAPI.

**Exit**: `FeedIT`-style integration with MockWebServer feeding static `rss.xml`.

## Phase 5 — Feed refresh engine

- [x] Scheduler: periodic refresh with backoff on errors (`FeedRefreshScheduler`, `press.refresh` in
  `application.conf`).
- [x] Streamed or batched fetch with per-host rate limits using Pekko Streams (`groupBy` host + `throttle` per
  substream, `mapAsyncUnordered` parallelism).
- [x] Persist `last_refresh`, `error_count`, last error message on `feed` (failures now bump `last_refresh` so backoff
  uses time since last attempt).

**Exit**: integration test waits for new items after mock feed body swap (`FeedRefreshSchedulerSpec`, ScalaTest
`eventually`).

## Phase 6 — Scala.js frontend MVP

Minimum UX for MVP: multi-feed subscribe, list posts, mark read, toggle all vs unread.

- [x] **Routing** (e.g. `/#/login`, `/#/reader`, `/#/settings`): `Router.scala` + path definitions; `hashchange` sync in
  `AppRoot`.
- [x] **ApiClient**: `fetch` with Basic auth header from stored credentials; base URL from config.
- [x] **Pages / components** (illustrative split):
  - `LoginPage` → `initialSetup` or stored session; persists user + password for Basic (or token later).
  - `ReaderLayout` — sidebar `SubscriptionTree` (`GET /rest/category/get`) + main `EntryList`.
  - `EntryList` — calls `GET /rest/category/entries?id=all&readType=...` or per-feed `GET /rest/feed/entries`;
    toggle `readType` **ALL** / **UNREAD** from UI (matches query param + user settings); initial filter from
    `GET /rest/user/settings` `readingMode`.
  - `EntryRow` / `EntryDetail` — `POST /rest/entry/mark` with `read: true/false`.
  - `AddFeedForm` — fetch then `POST /rest/feed/subscribe` with title + url.
  - `SettingsPage` — `GET`/`POST /rest/user/settings` for default **readingMode** (ALL / UNREAD).
- [x] **State**: start with React `useState` / props; add small global store only if drill props become painful.

**Exit**: manual smoke: add two feeds, see items, mark one read, switch unread-only view.

## Phase 7 — Native image and hardening

- [x] Follow [NATIVE_IMAGE.md](NATIVE_IMAGE.md); shadow JAR + native binary CI on `main`/`master` pushes.
- [ ] Contract test: OpenAPI examples validated against running server (optional schemathesis or Dredd).

**Exit**: documented build command and known limitations.

## Phase 8 — Admin user management (UI)

- [x] Hash route `#/admin/users`; `Session` + profile persist `admin` for nav gating.
- [x] `AdminUsersPage`: `GET /rest/admin/user/getAll`, row → `GET /rest/admin/user/get/{id}`, `POST /rest/admin/user/save`
  (optional password = reset), delete via `POST /rest/admin/user/delete`.
- [x] Top nav (`LoggedInNav`): Reader \| Subscriptions \| Settings \| Users (admin only).

**Exit**: admin can reset a standard user password from the UI; integration test covers reset + auth (`AdminUserRoutesSpec`).

## Phase 9 — Subscriptions management UI

- [x] Hash route `#/subscriptions`; flat feed list from `GET /rest/category/get` via
  [CategoryTreeParse.scala](../frontend/src/main/scala/press/frontend/CategoryTreeParse.scala).
- [x] Reuse `AddFeedForm`; edit folder/title via `POST /rest/feed/modify`; remove via `POST /rest/feed/unsubscribe`;
  OPML export/import; `GET /rest/feed/refreshAll`.
- [x] Reader sidebar: feed picker + link to subscriptions (add-feed moved off reader).

**Exit**: manual smoke — manage feeds on `#/subscriptions`, reader still lists entries.

## Phase 10 — Duplicate subscription to same feed URL (optional)

- [ ] Not implemented: schema still enforces `uq_feed_subscription_user_feed`. Enable only if product requires two
  subscription rows per canonical `feed_id`; see plan notes on `feed_entry_tag` scope.

**Exit**: N/A until required.

## Phase 11 — Regression tests

- [x] `AdminUserRoutesSpec`: admin password reset invalidates old Basic auth.
- [x] `FeedRoutesSpec`: `GET /rest/feed/get/{id}`, `POST /rest/feed/modify`, `POST /rest/feed/unsubscribe` happy path.
- [ ] Optional: Playwright smoke (login → subscriptions); contract test remains Phase 7 item.

**Exit**: `./gradlew :backend:test` green for new cases.

## Phase 12 — Subscription filters, reader pane, READ list mode

- [x] `V002__subscription_filter.sql`: `feed_subscription.filter`; incremental [SchemaMigrationRunner](backend/src/main/scala/press/backend/db/SchemaMigrationRunner.scala).
- [x] Persist and apply per-subscription keyword filter in [JdbcFeedEntryRepository.listEntries](backend/src/main/scala/press/backend/repository/jdbc/JdbcFeedEntryRepository.scala); same predicate on bulk [markScope](backend/src/main/scala/press/backend/repository/jdbc/JdbcFeedEntryRepository.scala).
- [x] `GET /rest/entry/get?id=…` full entry for reader pane; list APIs `includeContent` default false.
- [x] `readType=READ` for read-only listing; OpenAPI and [ReaderPage](frontend/src/main/scala/press/frontend/pages/ReaderPage.scala) toggle.
- [x] Subscriptions UI filter field; reader two-pane layout, 10s dwell + open-link mark read.

**Exit**: [FeedRoutesSpec](backend/src/test/scala/press/backend/FeedRoutesSpec.scala) filter/get/READ path; [MigrationSpec](backend/src/test/scala/press/backend/MigrationSpec.scala) V002.

## Traceability

| Phase | Primary doc |
|-------|--------------|
| 0–1 | [DATA_MODEL.md](DATA_MODEL.md), [db/V001__init.sql](db/V001__init.sql), [MIGRATIONS.md](MIGRATIONS.md) |
| 2–4 | [API_CONTRACT.md](API_CONTRACT.md), [openapi/press-api.yaml](openapi/press-api.yaml) |
| 5–7 | [ARCHITECTURE.md](ARCHITECTURE.md), [NATIVE_IMAGE.md](NATIVE_IMAGE.md), [TEST_STRATEGY.md](TEST_STRATEGY.md) |
| 8–11 | [TEST_STRATEGY.md](TEST_STRATEGY.md), [IMPLEMENTATION_PLAN.md](IMPLEMENTATION_PLAN.md) Phase 8–11 |
| 12 | [DATA_MODEL.md](DATA_MODEL.md), [openapi/press-api.yaml](openapi/press-api.yaml), Phase 12 above |
