# GraalVM native image

Native binaries follow the same pattern as [tablo2hdhomerun](https://github.com/bdina/tablo2hdhomerun): **shadow JAR**
then **`nativeImage`** Gradle task from `buildSrc` (`compiler.native-image` plugin).

## Goals

- Single executable for Linux x86_64/aarch64 with fast startup for self-hosters.
- Same entry class as JVM mode: `press.backend.Main` (name TBD when scaffolded).

## Build flow

1. `gradle :backend:shadowJar` — fat jar with service descriptors merged (`META-INF/services/**` `DuplicatesStrategy.INCLUDE`), `**/*.tasty` and `*.map` excluded by default (`-Ppress.frontend.sourceMaps=true` to include), `scala3-compiler` separated into `replCompiler`, and `mergeReferenceConf` decoupled from `writeVersionProperties` so Pekko `reference.conf` stays `UP-TO-DATE` across commits (`dbcd348`, `a6003b3`).
2. `gradle :backend:nativeImage` — invokes `native-image` with options from `NativeImageTask`. Default is **static `musl`** (`--static --libc=musl -march=native`, heap `64m`/`256m`/`64m`; `fbe39eb`), matching `tablo2hdhomerun` and validated end-to-end with H2, ROME, Logback, and outbound HTTPS TLS. Pass `-Ppress.native.staticMusl=false` for dynamic glibc, `-Ppress.native.quickBuild=true` (`-Ob`) for faster local dev builds, or `-Ppress.native.parallelism=N` to control build threads (`a6003b3`).

Bundled GraalVM 25 unified metadata is source-controlled under `backend/src/main/resources/META-INF/native-image/`
(`press.backend/reachability-metadata.json`, `press.backend/native-image.properties`, and
`org.scala-lang/scala-lang/native-image.properties`; `fbe39eb`) and auto-discovered from `press.jar`.
Generated tracing output is temporary under `backend/build/native-agent/`.

## Known risk areas

| Area | Risk | Mitigation |
|------|------|------------|
| H2 JDBC driver | Reflection / resources | Traced in unified `reachability-metadata.json` (`org/h2/util/data.zip` + H2 classes) |
| spray-json | Mostly static codecs; low reflection | Prefer explicit `jsonFormat`; agent trace if a rare edge case appears |
| Pekko 2.0 | `reference.conf` merging & reflection | Keep Gradle 9 cached `mergeReferenceConf` task (`dbcd348`); trace Pekko 2.0 classes in `reachability-metadata.json` |
| TLS / HTTP client | Outbound HTTPS RSS feed fetching on `scratch` | Copy `/etc/ssl/certs/ca-certificates.crt` + set `SSL_CERT_FILE` (`98307f4`); crypto providers in `reachability-metadata.json` |
| javax.xml / OPML / ROME | Reflection / StAX parsers | Include ROME reflection metadata and `rome.properties` in `reachability-metadata.json`; `mergeServiceFiles()` in shadow |
| Logback | Production `RollingFileAppender` vs `logback-test.xml` | `nativeAgentRuntimeExercise` forces `-Dlogback.configurationFile=logback.xml` (`fbe39eb`) |

## Agent workflow

Use GraalVM tracing agent metadata from both tests and a runtime API exerciser:

```bash
./scripts/docker-build gradle :backend:refreshNativeMetadata
./scripts/docker-build gradle :backend:nativeImage
```

What `refreshNativeMetadata` runs:

- `:backend:nativeAgentTest` — backend test suite under `-agentlib:native-image-agent=...`.
- `:backend:nativeAgentRuntimeExercise` — runs a JVM exerciser entrypoint (`press.backend.NativeAgentExercise`) with
  production `logback.xml` that starts the backend, runs `Main.checkHealth`, and calls representative REST, GReader, and
  ROME RSS/Atom paths.
- Merges output from tests and runtime exerciser via `config-merge-dir`, filters excluded test classes via
  `backend/src/main/native-agent/access-filter.json` (plus test-only resources/bundles), preserves positional list order
  for `parameterTypes` and `proxy` arrays, and writes canonicalized `reachability-metadata.json` back to source control
  (`fbe39eb`).

Temporary agent output path:

- `backend/build/native-agent/merged`

Smoke test helper:

```bash
./scripts/docker-build bash scripts/native-smoke.sh
./scripts/docker-build bash scripts/cross-runtime-smoke.sh
```

## Docker-build validation flow

Run the full native workflow inside the development container:

```bash
./scripts/docker-build gradle :backend:refreshNativeMetadata
./scripts/docker-build gradle :backend:nativeImage
./scripts/docker-build bash scripts/native-smoke.sh
./scripts/docker-build bash scripts/cross-runtime-smoke.sh
```

Manual native startup in the docker-build container (uses repo-local `./backend/data/press.mv.db` by default):

```bash
./scripts/docker-build
# then inside the container shell:
gradle :backend:shadowJar
gradle :backend:nativeImage
./scripts/press-run native
# stop it, then switch to JVM against the same database:
./scripts/press-run jvm
```

`scripts/press-run` modes:

- `./scripts/press-run native` starts `backend/build/backend`
- `./scripts/press-run jvm` starts `backend/build/libs/press.jar`
- both default to `jdbc:h2:./data/press` unless `PRESS_JDBC_URL` is set

Container runtime entrypoint (`98307f4`): `Dockerfile.native` runs `/app/press` directly on `FROM scratch` as UID
`10001` with `PRESS_DATA_DIR=/app/data`, `PRESS_LOG_DIR=/app/logs`, `SSL_CERT_FILE=/etc/ssl/certs/ca-certificates.crt`,
`STOPSIGNAL SIGTERM`, and built-in `--healthcheck` (`-XX:MinHeapSize=4m -XX:MaxHeapSize=16m -XX:MaxNewSize=8m`).
For repo-local binaries use `./scripts/press-run native`.

## CI

Workflow [`.github/workflows/ci.yml`](../.github/workflows/ci.yml) builds `docker/press-ci-toolchain.Dockerfile` as
`graalvm-dev:latest` (Ubuntu 26.04 + GraalVM CE 25.6.5.1 / `25i6` + Gradle 9.9.2 + musl 11.2.1 + static zlib 1.4), then
runs the same commands as local validation:

- **PR / push**: `./scripts/docker-build gradle verifyDockerIgnore verifyCleanVersion test ...`
- **Push to main/master only**: `./scripts/docker-build gradle verifyCleanVersion :backend:nativeImage`, smoke scripts, artifact upload (`backend/build/backend`).

This matches the recommended `./scripts/docker-build gradle …` workflow from the README; no host `java`/`gradle` install
required on the runner beyond Docker.

## Docker

`Dockerfile.native` (74.8 MB static `musl` on `FROM scratch`) and `Dockerfile.jvm` (295 MB Temurin 25 Alpine with
build-time AppCDS `app-cds.jsa` and `--healthcheck`) mirror `tablo2hdhomerun` (`98307f4`). All three Dockerfiles stage local `~/.m2` dependencies (such as `com.scalarometer:scalarometer_3`) via `.m2-local/`
(synced by `./docker-build-image.sh`; `bbb345c`) and use a 2-step `resolveDependencies` prefetch layer before `COPY .`
and disable ephemeral Gradle build-cache / VFS watching (`--no-build-cache -Dorg.gradle.vfs.watch=false`) so source-only
rebuilds skip dependency downloads and redundant disk writes (`2ceea6f`). Root `Dockerfile` also retains an opt-in
`press-native-glibc` target (`-Ppress.native.staticMusl=false`) on `debian:bookworm-slim`.

## CommaFeed note

CommaFeed sets Quarkus native `additional-build-args` (e.g. page size). Track similar issues in PRESS issue list when
first native binary fails at runtime.
