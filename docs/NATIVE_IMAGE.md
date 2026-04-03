# GraalVM native image

Native binaries follow the same pattern as [tablo2hdhomerun](https://github.com/bdina/tablo2hdhomerun): **shadow JAR**
then **`nativeImage`** Gradle task from `buildSrc` (`compiler.native-image` plugin).

## Goals

- Single executable for Linux x86_64/aarch64 with fast startup for self-hosters.
- Same entry class as JVM mode: `press.backend.Main` (name TBD when scaffolded).

## Build flow

1. `./gradlew shadowJar` — fat jar with service descriptors merged.
2. `./gradlew nativeImage` — invokes `native-image` with options from `NativeImageTask`. Default is **dynamic glibc**
   (no `--static` / musl) so H2 and JNI behave reliably. For static musl (tablo2hdhomerun-style), run
   `./gradlew nativeImage -Ppress.native.staticMusl=true` once you have validated it in your environment.

Bundled Graal metadata: `backend/src/main/resources/META-INF/native-image/press.backend/` (`native-image.properties`,
`reflect-config.json` for H2). Extend if the tracing agent reports missing reflection.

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

If build fails with missing reflection:

```text
./gradlew nativeImage -Pagent
# exercise critical paths, then rebuild with generated config
```

(Exact flag names depend on `buildSrc` plugin — align with tablo2hdhomerun when copying `buildSrc`.)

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
