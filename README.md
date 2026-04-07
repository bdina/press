# PRESS

**Poor-man's RSS Easy Syndication Stack** — self-hosted RSS reader (CommaFeed-inspired). See [docs/README.md](docs/README.md).

## Requirements

- **Recommended:** locally built image `graalvm-dev:latest` (for example from `~/git/graalvm-dev`, **JDK 25**) and
  `./scripts/docker-build` (keep `~/bin/docker-build` in sync with it). **Interactive** `./scripts/docker-build`
  (no arguments) publishes **`127.0.0.1:8082→8082`** so **Docker Desktop (Windows/Mac)** can open the UI; **one-shot**
  commands (for example `./scripts/docker-build ./gradlew test`) skip port publishing to avoid `8082` conflicts—set
  `PRESS_PUBLISH_HTTP_PORT=1` when you need the mapped port (for example `./gradlew :backend:run`). Linux‑style
  `--network host` is not used. Optional `--device=/dev/dri` only when `/dev/dri` exists on the host. Override the host
  port with `PRESS_HTTP_PORT`.
- Or **JDK 25** on the host (see [docs/IMPLEMENTATION_PLAN.md](docs/IMPLEMENTATION_PLAN.md); Gradle version must support that JDK).
- Network (Gradle downloads dependencies on first run)

## Build

Interactive shell in the image (same layout as local `docker-build`):

```bash
./scripts/docker-build
# then e.g. ./gradlew :backend:test
```

One-shot commands without an interactive TTY:

```bash
./scripts/docker-build ./gradlew :backend:compileScala
./scripts/docker-build ./gradlew :backend:test
./scripts/docker-build ./gradlew :backend:run
```

Docker runs set `GRADLE_USER_HOME` and `org.gradle.projectcachedir` under **`.gradle-docker/`** and
**`.gradle-project-docker/`** (gitignored) so a host Gradle daemon on the same tree does not fight for locks.

Local JVM (if `java` is on your PATH):

```bash
./gradlew :backend:compileScala
./gradlew :backend:test
./gradlew :backend:run
```

Default HTTP in the container: `0.0.0.0:8082`. From the laptop browser after
`PRESS_PUBLISH_HTTP_PORT=1 ./scripts/docker-build ./gradlew :backend:run` (or an interactive shell then `:backend:run`):
`http://127.0.0.1:8082/` (or `http://localhost:8082/`). H2 data file: `./data/press` (from `press.jdbc.url`).

## Implemented (MVP slice)

- Gradle multi-module: `shared`, `backend` (see [settings.gradle](settings.gradle))
- H2 schema migration `V001` and JDBC user + settings repositories
- `GET /rest/server/get`, `POST /rest/user/initialSetup`, `POST /rest/user/register` (when `press.allow-registrations`)
- HTTP Basic and `X-Press-Api-Key`: `GET`/`POST /rest/user/settings`, `GET`/`POST /rest/user/profile`
- Default `user_settings` row created on initial setup and registration
- Graal `nativeImage` task (requires GraalVM `native-image` on PATH) after `:backend:shadowJar`

## Frontend

Scala.js + scalajs-react UI lives in the `frontend` Gradle module (Phase 6 in [docs/IMPLEMENTATION_PLAN.md](docs/IMPLEMENTATION_PLAN.md)). Link output is copied into the backend JAR as `public/assets/press-frontend.js`; open `http://<host>:<port>/` after `./gradlew :backend:run` (or `:backend:shadowJar`). Build the bundle with `./gradlew :frontend:link` (Node is provisioned by the Scala.js Gradle plugin).

## NetNewsWire

Add a **FreshRSS** self-hosted account in NetNewsWire. API URL: `https://<your-host>/api/greader.php`. In Press **Settings**, **Generate** or **Regenerate** a system-generated **Reader API password** (shown once); use that password and your Press username in the app. See [docs/API_CONTRACT.md](docs/API_CONTRACT.md#netnewswire-google-readercompatible--freshrss-account).
