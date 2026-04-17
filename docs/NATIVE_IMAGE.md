# GraalVM native image

Native binaries follow the same pattern as [tablo2hdhomerun](https://github.com/bdina/tablo2hdhomerun): **shadow JAR**
then **`nativeImage`** Gradle task from `buildSrc` (`compiler.native-image` plugin).

## Goals

- Single executable for Linux x86_64/aarch64 with fast startup for self-hosters.
- Same entry class as JVM mode: `press.backend.Main` (name TBD when scaffolded).

## Build flow

1. `gradle :backend:shadowJar` — fat jar with service descriptors merged.
2. `gradle :backend:nativeImage` — invokes `native-image` with options from `NativeImageTask`. Default is **dynamic glibc**
   (no `--static` / musl) so H2 and JNI behave reliably. For static musl (tablo2hdhomerun-style), run
   `gradle :backend:nativeImage -Ppress.native.staticMusl=true` once you have validated it in your environment.

Bundled Graal metadata is source-controlled in `backend/src/main/resources/META-INF/native-image/press.backend/`.
Generated tracing output is temporary under `backend/build/native-agent/`.

## Known risk areas

| Area | Risk | Mitigation |
|------|------|------------|
| H2 JDBC driver | Reflection / resources | Run with agent if needed; add `resource-config.json` for H2 |
| spray-json | Mostly static codecs; low reflection | Prefer explicit `jsonFormat`; agent trace if a rare edge case
  appears |
| Pekko | `reference.conf` merging | Keep `mergeReferenceConf` task; include generated resources |
| DNS / HTTP client | URL connection providers | Native-image metadata from pekko-http client stack |
| javax.xml / OPML | StAX parsers | Include JAXP service files; `mergeServiceFiles()` in shadow |

## Agent workflow

Use GraalVM tracing agent metadata from both tests and a runtime API exerciser:

```bash
./scripts/docker-build gradle :backend:refreshNativeMetadata
./scripts/docker-build gradle :backend:nativeImage
```

What `refreshNativeMetadata` runs:

- `:backend:nativeAgentTest` — backend test suite under `-agentlib:native-image-agent=...`.
- `:backend:nativeAgentRuntimeExercise` — runs a JVM exerciser entrypoint (`press.backend.NativeAgentExercise`) that
  starts the backend and calls representative REST + GReader routes (including success and error paths).
- Merges output from tests and runtime exerciser via `config-merge-dir` and writes canonicalized metadata files back to
  source control (`reflect-config.json`, `resource-config.json`, `proxy-config.json`, `jni-config.json`,
  `serialization-config.json`).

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

`scripts/native-start` defaults (runtime image entrypoint):

- Binary: `/app/press` when present, otherwise `./backend/build/backend` (override with `PRESS_NATIVE_BINARY`)
- JDBC: `jdbc:h2:/app/data/press` for `/app/press`, otherwise `jdbc:h2:./backend/data/press` (override with `PRESS_JDBC_URL`)
- HTTP host/port: `0.0.0.0:8082` (override with `PRESS_HTTP_HOST` / `PRESS_HTTP_PORT`)

## CI suggestion

- **PR**: JVM tests only (`.github/workflows/ci.yml` `test` job).
- **Main / master push**: `native-image` job with `graalvm/setup-graalvm` (JDK 25 + `native-image` component); uploads
  the `backend` executable from `backend/build/` (and JDK-produced `lib*.so` peers when using the default dynamic link).

## Docker

Optional `Dockerfile.native` and `Dockerfile.jvm` mirroring tablo2hdhomerun; document image size and libc choice
(glibc vs musl) once H2 validates.

## CommaFeed note

CommaFeed sets Quarkus native `additional-build-args` (e.g. page size). Track similar issues in PRESS issue list when
first native binary fails at runtime.
