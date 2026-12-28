# syntax=docker/dockerfile:1

ARG GRAAL_VERSION=25.6.5.1
ARG JAVA_VERSION=25i6-25.0.5.1
ARG GRADLE_VERSION=9.9.2
ARG MUSL_VERSION=1.2.6
ARG ZLIB_VERSION=1.4

FROM ubuntu:26.04 AS build-base

ARG GRAAL_VERSION
ARG JAVA_VERSION
ARG GRADLE_VERSION
ARG MUSL_VERSION
ARG ZLIB_VERSION

RUN DEBIAN_FRONTEND=noninteractive apt-get update \
 && DEBIAN_FRONTEND=noninteractive apt-get upgrade -y \
 && DEBIAN_FRONTEND=noninteractive TZ=America/New_York apt-get install -y --no-install-recommends \
      build-essential \
      ca-certificates \
      tzdata \
      unzip \
      wget \
      zlib1g-dev \
 && DEBIAN_FRONTEND=noninteractive apt-get autoremove --purge -y \
 && rm -rf /var/lib/apt/lists/*

RUN wget -q "https://github.com/graalvm/graalvm-ce-builds/releases/download/graal-${GRAAL_VERSION}/graalvm-community-jdk-${JAVA_VERSION}_linux-x64_bin.tar.gz" -P /tmp \
 && wget -q "https://github.com/graalvm/graalvm-ce-builds/releases/download/graal-${GRAAL_VERSION}/graalvm-community-jdk-${JAVA_VERSION}_linux-x64_bin.tar.gz.sha256" -P /tmp \
 && (cd /tmp && printf '%s  %s\n' "$(cat "graalvm-community-jdk-${JAVA_VERSION}_linux-x64_bin.tar.gz.sha256")" "graalvm-community-jdk-${JAVA_VERSION}_linux-x64_bin.tar.gz" | sha256sum -c -) \
 && mkdir -p "/opt/graalvm-community-jdk-${JAVA_VERSION}" \
 && tar -zxf "/tmp/graalvm-community-jdk-${JAVA_VERSION}_linux-x64_bin.tar.gz" -C "/opt/graalvm-community-jdk-${JAVA_VERSION}" --strip-components 1 \
 && wget -q "https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip" -P /tmp \
 && wget -q "https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip.sha256" -P /tmp \
 && (cd /tmp && printf '%s  %s\n' "$(cat "gradle-${GRADLE_VERSION}-bin.zip.sha256")" "gradle-${GRADLE_VERSION}-bin.zip" | sha256sum -c -) \
 && unzip -q -d /opt "/tmp/gradle-${GRADLE_VERSION}-bin.zip" \
 && rm -rf /tmp/*

ENV MUSL_HOME="/opt/musl-toolchain"

RUN (wget -q --timeout=15 --tries=2 -O "/tmp/musl-${MUSL_VERSION}.tar.gz" "https://musl.libc.org/releases/musl-${MUSL_VERSION}.tar.gz" \
      || wget -q -O "/tmp/musl-${MUSL_VERSION}.tar.gz" "https://sources.buildroot.net/musl/musl-${MUSL_VERSION}.tar.gz") \
 && tar -zxf "/tmp/musl-${MUSL_VERSION}.tar.gz" -C /tmp \
 && (cd "/tmp/musl-${MUSL_VERSION}" \
      && ./configure --prefix="${MUSL_HOME}" \
      && make -j"$(nproc)" \
      && make install) \
 && ln -s "${MUSL_HOME}/bin/musl-gcc" "${MUSL_HOME}/bin/x86_64-linux-musl-gcc" \
 && wget -q "https://zlib.net/fossils/zlib-${ZLIB_VERSION}.tar.gz" -P /tmp \
 && tar -zxf "/tmp/zlib-${ZLIB_VERSION}.tar.gz" -C /tmp \
 && (cd "/tmp/zlib-${ZLIB_VERSION}" \
      && PATH="${MUSL_HOME}/bin:${PATH}" CC="${MUSL_HOME}/bin/musl-gcc" ./configure --prefix="${MUSL_HOME}" --static \
      && PATH="${MUSL_HOME}/bin:${PATH}" make -j"$(nproc)" \
      && PATH="${MUSL_HOME}/bin:${PATH}" make install) \
 && rm -rf /tmp/*

ENV GRADLE_HOME="/opt/gradle-${GRADLE_VERSION}"
ENV JAVA_HOME="/opt/graalvm-community-jdk-${JAVA_VERSION}"
ENV GRAALVM_HOME="/opt/graalvm-community-jdk-${JAVA_VERSION}"
ENV PATH="${JAVA_HOME}/bin:${GRADLE_HOME}/bin:${PATH}:${MUSL_HOME}/bin"
ENV NPM_CONFIG_UPDATE_NOTIFIER=false
ENV JAVA_TOOL_OPTIONS="--sun-misc-unsafe-memory-access=allow --enable-native-access=ALL-UNNAMED"

WORKDIR /build

COPY .m2-local /root/.m2/repository
COPY gradle.properties settings.gradle build.gradle ./
COPY buildSrc ./buildSrc
COPY backend/build.gradle ./backend/
COPY frontend/build.gradle frontend/gradle.properties frontend/package.json ./frontend/
RUN test -d /root/.m2/repository/com/scalarometer || { echo "ERROR: .m2-local/com/scalarometer missing — run ./docker-build-image.sh first" >&2; exit 1; } \
 && ${GRADLE_HOME}/bin/gradle --no-daemon --no-build-cache -Dorg.gradle.vfs.watch=false resolveDependencies

COPY . /build

FROM build-base AS build-jvm
ENV GRADLE_OPTS="-Dorg.gradle.daemon=false -Dorg.gradle.vfs.watch=false -Dorg.gradle.jvmargs=-Xmx2g"
RUN ${GRADLE_HOME}/bin/gradle :backend:shadowJar --no-daemon --no-build-cache --warning-mode all

FROM eclipse-temurin:25-jre-alpine AS press-jvm
RUN adduser -u 10001 -D -s /sbin/nologin press
ENV PRESS_DATA_DIR=/app/data
ENV PRESS_LOG_DIR=/app/logs
ENV PRESS_HTTP_HOST=0.0.0.0
ENV PRESS_HTTP_PORT=8082
WORKDIR /app
COPY --from=build-jvm /build/backend/build/libs/press.jar /app/press.jar
RUN java --sun-misc-unsafe-memory-access=allow \
         --enable-native-access=ALL-UNNAMED \
         -XX:+UseCompactObjectHeaders \
         -XX:+UseSerialGC \
         -XX:ArchiveClassesAtExit=app-cds.jsa \
         -Dpress.http.port=18099 \
         -jar /app/press.jar --healthcheck ; \
    test -f /app/app-cds.jsa
RUN mkdir -p /app/data /app/logs && chown -R press:press /app
USER press
VOLUME /app/data
EXPOSE 8082
LABEL org.opencontainers.image.title="press" \
      org.opencontainers.image.description="Self-hosted RSS news aggregator and reader (JVM)"
STOPSIGNAL SIGTERM
HEALTHCHECK --interval=30s --timeout=5s --start-period=15s --retries=3 \
  CMD ["java", "--sun-misc-unsafe-memory-access=allow", "--enable-native-access=ALL-UNNAMED", "-XX:+UseCompactObjectHeaders", "-XX:+UseSerialGC", "-XX:SharedArchiveFile=/app/app-cds.jsa", "-Xshare:auto", "-Xms4m", "-Xmx16m", "-XX:MaxNewSize=8m", "-jar", "/app/press.jar", "--healthcheck"]
ENTRYPOINT ["java"]
CMD ["--sun-misc-unsafe-memory-access=allow", "--enable-native-access=ALL-UNNAMED", "-XX:+UseCompactObjectHeaders", "-XX:+UseSerialGC", "-XX:SharedArchiveFile=/app/app-cds.jsa", "-Xshare:auto", "-Xms64m", "-Xmx512m", "-XX:MaxNewSize=128m", "-Xss256k", "-XX:+ExitOnOutOfMemoryError", "-jar", "/app/press.jar"]

FROM build-base AS build-native
ENV GRADLE_OPTS="-Dorg.gradle.daemon=false -Dorg.gradle.vfs.watch=false -Dorg.gradle.jvmargs=-Xmx3g"
RUN ${GRADLE_HOME}/bin/gradle :backend:nativeImage --no-daemon --no-build-cache --warning-mode all \
 && mkdir -p /rootfs/app/data /rootfs/app/logs /rootfs/tmp \
 && cp backend/build/backend /rootfs/app/press \
 && chmod 755 /rootfs/app/press \
 && chmod 1777 /rootfs/tmp \
 && chown -R 10001:10001 /rootfs/app

FROM scratch AS press-native
LABEL org.opencontainers.image.title="press" \
      org.opencontainers.image.description="Self-hosted RSS news aggregator and reader (native)"
ENV APP_HOME=/app
ENV PATH=${APP_HOME}:${PATH}
ENV SSL_CERT_FILE=/etc/ssl/certs/ca-certificates.crt
ENV PRESS_DATA_DIR=/app/data
ENV PRESS_LOG_DIR=/app/logs
ENV PRESS_HTTP_HOST=0.0.0.0
ENV PRESS_HTTP_PORT=8082
WORKDIR ${APP_HOME}
COPY --from=build-native /etc/ssl/certs/ca-certificates.crt /etc/ssl/certs/ca-certificates.crt
COPY --from=build-native /usr/share/zoneinfo /usr/share/zoneinfo
COPY --from=build-native /rootfs/ /
USER 10001:10001
VOLUME /app/data
EXPOSE 8082
STOPSIGNAL SIGTERM
HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
  CMD ["/app/press", "-XX:MinHeapSize=4m", "-XX:MaxHeapSize=16m", "-XX:MaxNewSize=8m", "--healthcheck"]
ENTRYPOINT ["/app/press"]
CMD []

FROM build-base AS build-native-glibc
ENV GRADLE_OPTS="-Dorg.gradle.daemon=false -Dorg.gradle.vfs.watch=false -Dorg.gradle.jvmargs=-Xmx3g"
RUN ${GRADLE_HOME}/bin/gradle :backend:nativeImage -Ppress.native.staticMusl=false --no-daemon --no-build-cache --warning-mode all \
 && mkdir -p /artifacts \
 && cp backend/build/backend /artifacts/press \
 && cd backend/build \
 && for f in lib*.so; do if [ -f "$f" ]; then cp "$f" /artifacts/; fi; done

FROM debian:bookworm-slim AS press-native-glibc
RUN apt-get update \
 && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends ca-certificates \
 && rm -rf /var/lib/apt/lists/* \
 && useradd -u 10001 -s /usr/sbin/nologin press
ENV APP_HOME=/app
ENV LD_LIBRARY_PATH=/app
ENV PRESS_DATA_DIR=/app/data
ENV PRESS_LOG_DIR=/app/logs
ENV PRESS_HTTP_HOST=0.0.0.0
ENV PRESS_HTTP_PORT=8082
WORKDIR ${APP_HOME}
COPY --from=build-native-glibc /artifacts/ ${APP_HOME}/
RUN mkdir -p /app/data /app/logs \
 && chown -R press:press /app \
 && chmod +x /app/press
USER press
VOLUME /app/data
EXPOSE 8082
LABEL org.opencontainers.image.title="press" \
      org.opencontainers.image.description="Self-hosted RSS news aggregator and reader (native glibc)"
STOPSIGNAL SIGTERM
HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
  CMD ["/app/press", "-XX:MinHeapSize=4m", "-XX:MaxHeapSize=16m", "-XX:MaxNewSize=8m", "--healthcheck"]
ENTRYPOINT ["/app/press"]
CMD []
