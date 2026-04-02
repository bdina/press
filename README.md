# PRESS

**Poor-man's RSS Easy Syndication Stack** — self-hosted RSS reader (CommaFeed-inspired). See [docs/README.md](docs/README.md).

## Requirements

- **Recommended:** locally built image `graalvm-dev:latest` (for example from `~/git/graalvm-dev`, **JDK 25**) and
  `./scripts/docker-build`, which mirrors `~/bin/docker-build`: mount to `/git/<repo>/`, working directory
  `/git/<repo>`, `JAVA_TOOL_OPTIONS=--sun-misc-unsafe-memory-access=allow`, and optional `--device=/dev/dri`.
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

Local JVM (if `java` is on your PATH):

```bash
./gradlew :backend:compileScala
./gradlew :backend:test
./gradlew :backend:run
```

Default HTTP: `http://0.0.0.0:8082/`. H2 data file: `./data/press` (from `press.jdbc.url`).

## Implemented (MVP slice)

- Gradle multi-module: `shared`, `backend` (see [settings.gradle](settings.gradle))
- H2 schema migration `V001` and JDBC user + settings repositories
- `GET /rest/server/get`, `POST /rest/user/initialSetup`, `POST /rest/user/register` (when `press.allow-registrations`)
- HTTP Basic and `X-Press-Api-Key`: `GET`/`POST /rest/user/settings`, `GET`/`POST /rest/user/profile`
- Default `user_settings` row created on initial setup and registration
- Graal `nativeImage` task (requires GraalVM `native-image` on PATH) after `:backend:shadowJar`

## Frontend

Scala.js UI is planned (Phase 6 in [docs/IMPLEMENTATION_PLAN.md](docs/IMPLEMENTATION_PLAN.md)); not yet wired as a Gradle submodule. Use the REST API from any client for now.
