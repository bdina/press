# PRESS

**Poor-man's RSS Easy Syndication Stack** — self-hosted RSS reader (CommaFeed-inspired). See [docs/README.md](docs/README.md).

## Requirements

- **Recommended:** locally built image `graalvm-dev:latest` (for example from `~/git/graalvm-dev`, **JDK 25**) and
  `./scripts/docker-build` (keep `~/bin/docker-build` in sync with it). If the base is `native-image-community`, set
  `ENTRYPOINT []` in the Dockerfile so `./scripts/docker-build` can run `bash -lc 'gradle …'` (see
  `docker/press-ci-toolchain.Dockerfile`). **Interactive** `./scripts/docker-build`
  (no arguments) publishes **`127.0.0.1:8082→8082`** so **Docker Desktop (Windows/Mac)** can open the UI; **one-shot**
  commands (for example `./scripts/docker-build gradle test`) skip port publishing to avoid `8082` conflicts—set
  `PRESS_PUBLISH_HTTP_PORT=1` when you need the mapped port (for example `./scripts/docker-build gradle :backend:run`). Linux‑style
  `--network host` is not used. Optional `--device=/dev/dri` only when `/dev/dri` exists on the host. Override the host
  port with `PRESS_HTTP_PORT`.
- Or **JDK 25** on the host (see [docs/IMPLEMENTATION_PLAN.md](docs/IMPLEMENTATION_PLAN.md); Gradle version must support that JDK).
- Network (Gradle downloads dependencies on first run)

## Build

Interactive shell in the image (same layout as local `docker-build`):

```bash
./scripts/docker-build
# then e.g. gradle :backend:test
```

One-shot commands without an interactive TTY:

```bash
./scripts/docker-build gradle :backend:compileScala
./scripts/docker-build gradle :backend:test
./scripts/docker-build gradle :backend:run
```

Docker runs store `GRADLE_USER_HOME` and `org.gradle.projectcachedir` in Docker named volumes (`press-gradle-cache` and
`press-gradle-project-cache`; set `PRESS_LOCAL_GRADLE_CACHE=1` to fall back to repo-local `.gradle-docker/` and
`.gradle-project-docker/`), mount `/tmp` on a RAM-backed `tmpfs` (`TMPFS_SIZE=2g`) to minimize disk writes, mount host
`${M2_DIR:-${HOME}/.m2}` read-only at `/root/.m2` for locally published dependencies (`com.scalarometer:scalarometer_3`;
`bbb345c`), and mount the host's global gitignore (`core.excludesfile` / `~/.config/git/ignore`) read-only into
`/root/.config/git/ignore` so `com.palantir.git-version` resolves clean commit versions without `.dirty` (`1d5107e`,
`aa9b543`).

For fast iterative local builds without the container/JVM cold-start tax, start or opt into the persistent dev container
(`aa9b543`):

```bash
./scripts/docker-build --start          # or pass PRESS_DAEMON=1 on any command
./scripts/docker-build gradle :backend:shadowJar   # automatically reuses running press-dev-daemon
./scripts/docker-build --stop           # stops Gradle daemon and removes press-dev-daemon
```

Useful Gradle optimization flags (`a6003b3`):
- `org.gradle.parallel=true` and `org.gradle.caching=false` by default (relying on incremental `UP-TO-DATE` checks to avoid duplicate cache writes; pass `--build-cache` if needed).
- Parallel `:backend:test` forks (`-Ppress.test.maxParallelForks=N`); HTML test reports are opt-in (`-Ppress.test.htmlReport=true`).
- Frontend `main.js.map` is excluded from `press.jar` / native resources by default (`-Ppress.frontend.sourceMaps=true` to include).
- Run `./scripts/docker-build gradle verifyDockerIgnore verifyCleanVersion` to verify `.dockerignore` does not strip tracked files and that the resolved build version is clean.

Local JVM (if `java` is on your PATH):

```bash
./gradlew :backend:compileScala
./gradlew :backend:test
./gradlew :backend:run
```

Default HTTP in the container: `0.0.0.0:8082`. From the laptop browser after
`PRESS_PUBLISH_HTTP_PORT=1 ./scripts/docker-build gradle :backend:run` (or an interactive shell then `:backend:run`):
`http://127.0.0.1:8082/` (or `http://localhost:8082/`). H2 data file: `./data/press` (from `press.jdbc.url`).

## Runnable images (Docker Compose)

These build and run **Press** itself (fat JAR on GraalVM JDK 25, or a GraalVM native binary), unlike
[`scripts/docker-build`](scripts/docker-build), which only provides a **development** container for Gradle.

Use [Docker BuildKit](https://docs.docker.com/build/buildkit/) (default on current Docker Desktop / recent Engine) so
`docker build --target press-jvm` does not compile the native image.

**JVM (GraalVM JDK, `press.jar`):**

```bash
docker compose --profile jvm build
docker compose --profile jvm up
```

Open `http://127.0.0.1:8082/`. By default H2 files use the Compose named volume `press-data` (mounted at `/app/data`).

**JVM with a bind mount (host directory instead of `press-data`):** use
[`docker-compose.bind-data.yml`](docker-compose.bind-data.yml). The host path defaults to **`./.press-data`**; set
**`PRESS_DATA_DIR`** to use another directory (for example a copy of dev files from `backend/data/`). The process user is
UID **10001** — the host directory must be writable by that uid:

```bash
mkdir -p .press-data
sudo chown -R 10001:10001 .press-data
# optional: copy a dev database (stop :backend:run first)
# cp backend/data/press.mv.db backend/data/press.trace.db .press-data/ 2>/dev/null || true
docker compose -f docker-compose.yml -f docker-compose.bind-data.yml --profile jvm build
docker compose -f docker-compose.yml -f docker-compose.bind-data.yml --profile jvm up
```

With Docker Compose v1 (no `docker compose` plugin), use the same `-f` flags with **`docker-compose`**.

**Native image (static `musl` on `scratch`, ~75 MB runtime):**

```bash
docker compose --profile native build
docker compose --profile native up
```

The native stage builds with GraalVM Community Edition (CE) 25.6.5.1 (`25i6-25.0.5.1`), Gradle 9.9.2, musl 11.2.1, and
static zlib 1.4 on Ubuntu 26.04 (see root [`Dockerfile`](Dockerfile) modeled after `tablo2hdhomerun`, plus
[`Dockerfile.native`](Dockerfile.native) and [`Dockerfile.jvm`](Dockerfile.jvm); `98307f4`) and needs substantial RAM
(for example 8GB+ Docker memory limit). By default (`fbe39eb`), `:backend:nativeImage` produces a fully static `musl`
executable packaged onto `FROM scratch` with `/etc/ssl/certs/ca-certificates.crt` (`SSL_CERT_FILE`),
`/usr/share/zoneinfo`, non-root UID `10001`, `STOPSIGNAL SIGTERM`, and a built-in `--healthcheck` probe (`9bbca48`) —
no shell or `curl` required. An opt-in dynamic glibc target (`press-native-glibc`, `-Ppress.native.staticMusl=false`)
remains available in [`Dockerfile`](Dockerfile). `Dockerfile.jvm` builds a Temurin 25 Alpine runtime image with
build-time AppCDS (`app-cds.jsa`), `-XX:+UseCompactObjectHeaders`, `STOPSIGNAL SIGTERM`, and the same built-in
`--healthcheck` probe. For day-to-day development, prefer `./scripts/docker-build gradle :backend:nativeImage` with the
`graalvm-dev:latest` toolchain image (see [`.github/workflows/ci.yml`](.github/workflows/ci.yml) for how CI builds
`docker/press-ci-toolchain.Dockerfile` as `graalvm-dev:latest`).

**Runtime switching (same H2 DB, one runtime at a time):**

```bash
./scripts/docker-build gradle :backend:shadowJar
./scripts/docker-build gradle :backend:nativeImage
./scripts/press-run jvm
# stop JVM process before switching
./scripts/press-run native
```

Both `scripts/press-run` modes default to `jdbc:h2:./data/press`, so JVM and native can read the same database files
when started one at a time.

Refresh tracing metadata and validate native startup inside the docker-build environment:

```bash
./scripts/docker-build gradle :backend:refreshNativeMetadata
./scripts/docker-build gradle :backend:nativeImage
./scripts/docker-build bash scripts/native-smoke.sh
./scripts/docker-build bash scripts/cross-runtime-smoke.sh
```

Manual native run helper:

```bash
./scripts/docker-build
# inside container:
gradle :backend:nativeImage
./scripts/press-run native
```

In the `press-native` (`FROM scratch`) and `press-jvm` runtime images, `/app/press` (or `press.jar`) executes directly
without a shell wrapper and honors `PRESS_DATA_DIR` (default `/app/data`), `PRESS_JDBC_URL`, `PRESS_LOG_DIR`,
`PRESS_HTTP_HOST`, `PRESS_HTTP_PORT`, and `PRESS_ROOT_LOG_LEVEL` via HOCON environment overrides (`9bbca48`), with
`-Dpress.*` system properties taking highest precedence. Shutdown uses Pekko `CoordinatedShutdown` on `SIGTERM` to
unbind HTTP, stop scheduled refreshes, and close HikariCP/H2 cleanly. For local runs against `backend/build/backend`,
use `./scripts/press-run native` (same defaults as `PRESS_DATA_DIR`/`press` under `./data`).

**Direct `docker build` targets:** `press-jvm`, `press-native` (static `musl` on `scratch`), and `press-native-glibc`
(see [`Dockerfile`](Dockerfile)). Because `com.scalarometer:scalarometer_3` is consumed from local `~/.m2`, use
[`docker-build-image.sh`](docker-build-image.sh) (`bbb345c`) to diff-sync `~/.m2/repository/com/scalarometer` into
gitignored `.m2-local/` (preserving Docker layer caches) before building:

```bash
./docker-build-image.sh jvm --tag press:jvm
./docker-build-image.sh native --tag press:latest
# Or sync once before docker compose / plain docker build:
./docker-build-image.sh --sync-only && docker compose --profile native build
```

**Telemetry (`scalarometer`):** Press embeds `com.scalarometer:scalarometer_3` (`c496c22`, `8ea415f`, `824402f`) for HTTP/auth,
LRU cache, feed refresh (including actual `refresh.entries.{inserted,updated,upserted}` counts), SSE, HikariCP pool, and
runtime metrics. Query `GET /rest/admin/metrics` (admin-only; supports `?format=json|logfmt` and `?reset=true`). Periodic
idle-gated `[press:metrics]` summaries log to `STDOUT` only (`press.backend.metrics` logger, avoiding extra writes to
`press.log`) every `5m` by default when real user requests, actual feed entry updates, or refresh failures occurred
(healthchecks, zero-due ticks, and `304`/`UnchangedHash`-only refresh ticks do not trigger logs). Configure via
`PRESS_METRICS_ENABLED`, `PRESS_METRICS_LOG_INTERVAL` (`0s` disables), `PRESS_METRICS_LOG_FORMAT`,
`PRESS_METRICS_LOG_RESET`, `PRESS_METRICS_LOG_LEVEL`, and `PRESS_METRICS_JMX_ENABLED`.

**Bind-mounting a host directory for data:** the app user in the image is UID `10001`. The host directory must be
writable by that user (for example `sudo chown -R 10001:10001 ./my-data` before `-v ./my-data:/app/data`), or use the
named volume above. For JVM Compose, prefer **`docker-compose.bind-data.yml`** and `PRESS_DATA_DIR` instead of ad hoc
`-v` flags.

## Implemented (MVP)

- Gradle multi-module: `backend`, `frontend` (see [settings.gradle](settings.gradle))
- H2 migrations `V001`–`V009`, JDBC repositories, feed refresh scheduler, SSE unread/tree hints (`/rest/ui/events`)
- CommaFeed-style REST under `/rest/…` (categories, feeds, entries, OPML, admin users, image proxy when enabled); contract in [docs/openapi/press-api.yaml](docs/openapi/press-api.yaml)
- HTTP Basic and `X-Press-Api-Key` for authenticated routes; optional `POST /rest/user/profile/deleteAccount` (blocks last admin / configured demo user)
- Google Reader–compatible API at `/api/greader.php` for NetNewsWire (FreshRSS account type); see [docs/API_CONTRACT.md](docs/API_CONTRACT.md)
- Scala.js UI (`frontend`) bundled into the backend JAR; Graal `nativeImage` after `:backend:shadowJar` ([docs/NATIVE_IMAGE.md](docs/NATIVE_IMAGE.md))

## Frontend

Scala.js + scalajs-react UI lives in the `frontend` Gradle module (Phase 6 in [docs/IMPLEMENTATION_PLAN.md](docs/IMPLEMENTATION_PLAN.md)). Link output is copied into the backend JAR as `public/assets/press-frontend.js`, alongside the NetNewsWire-inspired stylesheet (`public/assets/press.css`) and pre-paint theme initializer (`public/assets/theme-init.js`) supporting `System` (OS `prefers-color-scheme`), `Light`, and `Dark` appearance modes. Open `http://<host>:<port>/` after `./scripts/docker-build gradle :backend:run` (or `:backend:shadowJar`). Build the bundle with `./scripts/docker-build gradle :frontend:link` (Node is available in the `graalvm-dev` / CI toolchain image; the Scala.js plugin can also provision Node on the host).

## NetNewsWire

Add a **FreshRSS** self-hosted account in NetNewsWire. API URL: `https://<your-host>/api/greader.php`. In Press **Settings**, **Generate** or **Regenerate** a system-generated **Reader API password** (shown once); use that password and your Press username in the app. See [docs/API_CONTRACT.md](docs/API_CONTRACT.md#netnewswire-google-readercompatible--freshrss-account).
