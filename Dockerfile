# syntax=docker/dockerfile:1

ARG GRAAL_TAG=25
ARG PRESS_NATIVE_STATIC_MUSL=false

FROM node:20-bookworm-slim AS nodetools

FROM ghcr.io/graalvm/jdk-community:${GRAAL_TAG} AS build-jvm
RUN microdnf install -y libatomic \
  && microdnf clean all
COPY --from=nodetools /usr/local /usr/local
ENV PATH="/usr/local/bin:${PATH}"
WORKDIR /build
ENV JAVA_TOOL_OPTIONS="--sun-misc-unsafe-memory-access=allow"
ENV GRADLE_OPTS="-Dorg.gradle.daemon=false -Dorg.gradle.jvmargs=-Xmx3g"
COPY gradlew settings.gradle build.gradle gradle.properties ./
COPY gradle gradle
COPY buildSrc buildSrc
COPY shared shared
COPY frontend frontend
COPY backend backend
RUN chmod +x gradlew \
  && ./gradlew :backend:shadowJar --no-daemon --warning-mode all

FROM ghcr.io/graalvm/jdk-community:${GRAAL_TAG} AS press-jvm
RUN microdnf install -y curl-minimal \
  && microdnf clean all
RUN useradd -u 10001 -r -s /sbin/nologin press
WORKDIR /app
VOLUME /app/data
COPY --from=build-jvm /build/backend/build/libs/press.jar /app/press.jar
RUN chown press:press /app/press.jar
USER press
EXPOSE 8082
ENV JAVA_TOOL_OPTIONS="--sun-misc-unsafe-memory-access=allow"
CMD ["java", \
  "-Dpress.jdbc.url=jdbc:h2:/app/data/press", \
  "-Dpress.http.port=8082", \
  "-jar", "/app/press.jar"]
HEALTHCHECK --interval=30s --timeout=5s --start-period=90s --retries=3 \
  CMD curl -fsS http://127.0.0.1:8082/rest/server/get >/dev/null || exit 1

FROM ghcr.io/graalvm/native-image-community:${GRAAL_TAG} AS build-native
ARG PRESS_NATIVE_STATIC_MUSL
RUN microdnf install -y libatomic \
  && microdnf clean all
COPY --from=nodetools /usr/local /usr/local
ENV PATH="/usr/local/bin:${PATH}"
WORKDIR /build
ENV JAVA_TOOL_OPTIONS="--sun-misc-unsafe-memory-access=allow"
ENV GRADLE_OPTS="-Dorg.gradle.daemon=false -Dorg.gradle.jvmargs=-Xmx8g"
COPY gradlew settings.gradle build.gradle gradle.properties ./
COPY gradle gradle
COPY buildSrc buildSrc
COPY shared shared
COPY frontend frontend
COPY backend backend
RUN chmod +x gradlew \
  && if [ "${PRESS_NATIVE_STATIC_MUSL}" = "true" ]; then \
       ./gradlew :backend:shadowJar :backend:nativeImage -Ppress.native.staticMusl=true --no-daemon --warning-mode all; \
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
  && apt-get install -y --no-install-recommends curl ca-certificates \
  && rm -rf /var/lib/apt/lists/*
RUN useradd -u 10001 -r -s /usr/sbin/nologin press
WORKDIR /app
VOLUME /app/data
ENV LD_LIBRARY_PATH=/app
COPY --from=build-native /artifacts/ /app/
COPY scripts/native-start /usr/local/bin/native-start
RUN chown -R press:press /app \
  && chmod +x /app/press /usr/local/bin/native-start
USER press
EXPOSE 8082
HEALTHCHECK --interval=30s --timeout=5s --start-period=120s --retries=3 \
  CMD curl -fsS http://127.0.0.1:8082/rest/server/get >/dev/null || exit 1
ENTRYPOINT ["/usr/local/bin/native-start"]
CMD []
