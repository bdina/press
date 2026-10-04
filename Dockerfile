# syntax=docker/dockerfile:1

ARG GRAAL_VERSION=25.3.4.1
ARG JAVA_VERSION=25i3-25.0.4.1
ARG GRADLE_VERSION=9.3.1
ARG MUSL_VERSION=11.2.1
ARG ZLIB_VERSION=1.3.2
ARG PRESS_NATIVE_STATIC_MUSL=false

FROM node:24-bookworm-slim AS nodetools

# Multi-stage image: build environment using GraalVM Community Edition on Ubuntu 24.04
FROM ubuntu:24.04 AS build-base

ARG GRAAL_VERSION
ARG JAVA_VERSION
ARG GRADLE_VERSION
ARG MUSL_VERSION
ARG ZLIB_VERSION

RUN apt-get update -y \
 && apt-get upgrade -y \
 && apt-get install -y --no-install-recommends \
      wget curl unzip ca-certificates build-essential zlib1g-dev \
 && apt-get autoremove --purge -y \
 && rm -rf /var/lib/apt/lists/* \
 && wget -q "https://github.com/graalvm/graalvm-ce-builds/releases/download/graal-${GRAAL_VERSION}/graalvm-community-jdk-${JAVA_VERSION}_linux-x64_bin.tar.gz" -P /tmp \
 && mkdir -p "/opt/graalvm-community-jdk-${JAVA_VERSION}" \
 && tar zxvf "/tmp/graalvm-community-jdk-${JAVA_VERSION}_linux-x64_bin.tar.gz" -C "/opt/graalvm-community-jdk-${JAVA_VERSION}" --strip-components 1 \
 && rm "/tmp/graalvm-community-jdk-${JAVA_VERSION}_linux-x64_bin.tar.gz" \
 && wget -q "https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip" -P /tmp \
 && unzip -q -d /opt "/tmp/gradle-${GRADLE_VERSION}-bin.zip" \
 && rm "/tmp/gradle-${GRADLE_VERSION}-bin.zip"

RUN wget -q "http://more.musl.cc/${MUSL_VERSION}/x86_64-linux-musl/x86_64-linux-musl-native.tgz" -P /tmp \
 && mkdir -p "/opt/musl-${MUSL_VERSION}" \
 && tar -zxvf "/tmp/x86_64-linux-musl-native.tgz" -C "/opt/musl-${MUSL_VERSION}/" \
 && rm "/tmp/x86_64-linux-musl-native.tgz" \
 && wget -q "https://zlib.net/zlib-${ZLIB_VERSION}.tar.gz" -P /tmp \
 && tar -zxvf "/tmp/zlib-${ZLIB_VERSION}.tar.gz" -C /tmp \
 && rm "/tmp/zlib-${ZLIB_VERSION}.tar.gz" \
 && cd "/tmp/zlib-${ZLIB_VERSION}" \
 && CC="/opt/musl-${MUSL_VERSION}/x86_64-linux-musl-native/bin/gcc" ./configure --prefix="/opt/musl-${MUSL_VERSION}/x86_64-linux-musl-native" --static \
 && make \
 && make install \
 && rm -rf "/tmp/zlib-${ZLIB_VERSION}"

COPY --from=nodetools /usr/local /usr/local
ENV TOOLCHAIN_DIR="/opt/musl-${MUSL_VERSION}/x86_64-linux-musl-native"
ENV GRADLE_HOME="/opt/gradle-${GRADLE_VERSION}"
ENV JAVA_HOME="/opt/graalvm-community-jdk-${JAVA_VERSION}"
ENV GRAALVM_HOME="/opt/graalvm-community-jdk-${JAVA_VERSION}"
ENV PATH="${JAVA_HOME}/bin:${GRADLE_HOME}/bin:/usr/local/bin:${PATH}:${TOOLCHAIN_DIR}/bin"
RUN ln -sf "${TOOLCHAIN_DIR}/lib/ld-musl-x86_64.so.1" /lib/ld-musl-x86_64.so.1
ENV NPM_CONFIG_UPDATE_NOTIFIER=false
ENV JAVA_TOOL_OPTIONS="--sun-misc-unsafe-memory-access=allow --enable-native-access=ALL-UNNAMED"

WORKDIR /build

COPY gradlew settings.gradle build.gradle gradle.properties ./
COPY gradle gradle
COPY buildSrc buildSrc
COPY shared shared
COPY frontend frontend
COPY backend backend

FROM build-base AS build-jvm
ENV GRADLE_OPTS="-Dorg.gradle.daemon=false -Dorg.gradle.jvmargs=-Xmx3g"
RUN chmod +x gradlew \
 && ./gradlew :backend:shadowJar --no-daemon --warning-mode all

FROM eclipse-temurin:25-jre-alpine AS press-jvm
RUN apk add --no-cache curl \
 && adduser -u 10001 -D -s /sbin/nologin press
WORKDIR /app
COPY --from=build-jvm /build/backend/build/libs/press.jar /app/press.jar
RUN mkdir -p /app/data && chown -R press:press /app
USER press
VOLUME /app/data
EXPOSE 8082
ENV JAVA_TOOL_OPTIONS="--sun-misc-unsafe-memory-access=allow --enable-native-access=ALL-UNNAMED"
CMD ["java", \
  "-Dpress.jdbc.url=jdbc:h2:/app/data/press;COMPRESS=DEFLATE;WRITE_DELAY=10000;TRACE_LEVEL_FILE=0;CACHE_SIZE=65536", \
  "-Dpress.http.port=8082", \
  "-jar", "/app/press.jar"]
HEALTHCHECK --interval=30s --timeout=5s --start-period=90s --retries=3 \
  CMD curl -fsS http://127.0.0.1:8082/rest/server/get >/dev/null || exit 1

FROM build-base AS build-native
ARG PRESS_NATIVE_STATIC_MUSL
ENV GRADLE_OPTS="-Dorg.gradle.daemon=false -Dorg.gradle.jvmargs=-Xmx8g"
RUN chmod +x gradlew \
 && if [ "${PRESS_NATIVE_STATIC_MUSL}" = "true" ]; then \
      CC="${TOOLCHAIN_DIR}/bin/gcc" ./gradlew :backend:shadowJar :backend:nativeImage -Ppress.native.staticMusl=true --no-daemon --warning-mode all; \
    else \
      ./gradlew :backend:shadowJar :backend:nativeImage --no-daemon --warning-mode all; \
    fi
RUN mkdir -p /artifacts \
 && cp backend/build/backend /artifacts/press \
 && cd backend/build \
 && for f in lib*.so; do \
      if [ -f "$f" ]; then cp "$f" /artifacts/; fi; \
    done

FROM debian:bookworm-slim AS press-native
RUN apt-get update \
 && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends curl ca-certificates \
 && rm -rf /var/lib/apt/lists/*
RUN useradd -u 10001 -s /usr/sbin/nologin press
WORKDIR /app
ENV LD_LIBRARY_PATH=/app
COPY --from=build-native /artifacts/ /app/
COPY scripts/native-start /usr/local/bin/native-start
RUN mkdir -p /app/data && chown -R press:press /app \
 && chmod +x /app/press /usr/local/bin/native-start
USER press
VOLUME /app/data
EXPOSE 8082
HEALTHCHECK --interval=30s --timeout=5s --start-period=120s --retries=3 \
  CMD curl -fsS http://127.0.0.1:8082/rest/server/get >/dev/null || exit 1
ENTRYPOINT ["/usr/local/bin/native-start"]
CMD []
