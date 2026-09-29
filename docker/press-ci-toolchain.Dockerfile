# CI and optional local use: GraalVM native-image + Gradle + Node (matches ./scripts/docker-build + `gradle` workflow).
# Build: docker build -t graalvm-dev:latest -f docker/press-ci-toolchain.Dockerfile .
FROM ghcr.io/graalvm/native-image-community:25i3
RUN microdnf install -y curl-minimal findutils gzip tar unzip which \
  && microdnf clean all
ENV JAVA_TOOL_OPTIONS="--sun-misc-unsafe-memory-access=allow --enable-native-access=ALL-UNNAMED"
ARG GRADLE_VERSION=9.6.1
RUN curl -fsSL "https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip" -o /tmp/gradle.zip \
  && unzip -q /tmp/gradle.zip -d /opt \
  && rm /tmp/gradle.zip \
  && ln -sf "/opt/gradle-${GRADLE_VERSION}/bin/gradle" /usr/local/bin/gradle
COPY --from=node:24-bookworm-slim /usr/local /usr/local
ENV PATH="/usr/local/bin:${PATH}"
ENV NPM_CONFIG_UPDATE_NOTIFIER=false
WORKDIR /workspace
# Base image sets ENTRYPOINT to native-image; clear it so `docker run … bash -lc 'gradle …'` matches ./scripts/docker-build.
ENTRYPOINT []
