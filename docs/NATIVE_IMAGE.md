# GraalVM native image

Native binaries follow the same pattern as [tablo2hdhomerun](https://github.com/bdina/tablo2hdhomerun): **shadow JAR**
then **`nativeImage`** Gradle task from `buildSrc` (`compiler.native-image` plugin).

## Goals

- Single executable for Linux x86_64/aarch64 with fast startup for self-hosters.
- Same entry class as JVM mode: `press.backend.Main` (name TBD when scaffolded).

## Build flow

1. `./gradlew shadowJar` — fat jar with service descriptors merged.
2. `./gradlew nativeImage` — invokes `native-image` with options from `NativeImageTask` (static/musl/cpu flags as in
   tablo2hdhomerun **unless** PRESS needs dynamic libc for H2/JNI — validate on first green build).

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

- **PR**: JVM tests only.
- **Main / tag**: optional job `nativeImage` with GraalVM for **JDK 25** (same major as the project toolchain; e.g.
  GraalVM build matching `graalvm-dev`).

## Docker

Optional `Dockerfile.native` and `Dockerfile.jvm` mirroring tablo2hdhomerun; document image size and libc choice
(glibc vs musl) once H2 validates.

## CommaFeed note

CommaFeed sets Quarkus native `additional-build-args` (e.g. page size). Track similar issues in PRESS issue list when
first native binary fails at runtime.
