# CI and optional local use: GraalVM CE native-image + Gradle + musl static toolchain (matches graalvm-dev:latest).
# Build: docker build -t graalvm-dev:latest -f docker/press-ci-toolchain.Dockerfile .
FROM ubuntu:26.04

ARG GRAAL_VERSION=25.6.5.1
ARG JAVA_VERSION=25i6-25.0.5.1
ARG GRADLE_VERSION=9.9.2
ARG MUSL_VERSION=1.2.6
ARG ZLIB_VERSION=1.4

RUN DEBIAN_FRONTEND=noninteractive apt-get update \
 && DEBIAN_FRONTEND=noninteractive apt-get upgrade -y \
 && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends \
      build-essential \
      ca-certificates \
      curl \
      unzip \
      wget \
      zlib1g-dev \
 && DEBIAN_FRONTEND=noninteractive apt-get autoremove --purge -y \
 && rm -rf /var/lib/apt/lists/*

ENV MUSL_HOME=/opt/musl-toolchain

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

ENV GRADLE_HOME=/opt/gradle-${GRADLE_VERSION}
ENV JAVA_HOME=/opt/graalvm-community-jdk-${JAVA_VERSION}
ENV GRAALVM_HOME=/opt/graalvm-community-jdk-${JAVA_VERSION}
ENV PATH=${JAVA_HOME}/bin:${GRADLE_HOME}/bin:${PATH}:${MUSL_HOME}/bin
ENV JAVA_TOOL_OPTIONS="--sun-misc-unsafe-memory-access=allow --enable-native-access=ALL-UNNAMED"
ENV NPM_CONFIG_UPDATE_NOTIFIER=false
WORKDIR /workspace
ENTRYPOINT []
