# CI and optional local use: GraalVM CE native-image + Gradle + musl static toolchain (matches graalvm-dev:latest).
# Build: docker build -t graalvm-dev:latest -f docker/press-ci-toolchain.Dockerfile .
FROM ubuntu:26.04

ARG GRAAL_VERSION=25.6.5.1
ARG JAVA_VERSION=25i6-25.0.5.1
ARG GRADLE_VERSION=9.9.2
ARG MUSL_VERSION=11.2.1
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

ENV TOOLCHAIN_DIR=/opt/musl-${MUSL_VERSION}/x86_64-linux-musl-native

RUN wget -q "https://more.musl.cc/${MUSL_VERSION}/x86_64-linux-musl/x86_64-linux-musl-native.tgz" -P /tmp \
 && wget -q "https://more.musl.cc/${MUSL_VERSION}/x86_64-linux-musl/SHA512SUMS" -P /tmp \
 && (cd /tmp && grep -E '  x86_64-linux-musl-native\.tgz$' SHA512SUMS | sha512sum -c -) \
 && mkdir -p "/opt/musl-${MUSL_VERSION}" \
 && tar -zxf /tmp/x86_64-linux-musl-native.tgz -C "/opt/musl-${MUSL_VERSION}/" \
 && wget -q "https://zlib.net/zlib-${ZLIB_VERSION}.tar.gz" -P /tmp \
 && tar -zxf "/tmp/zlib-${ZLIB_VERSION}.tar.gz" -C /tmp \
 && (cd "/tmp/zlib-${ZLIB_VERSION}" \
      && PATH="${TOOLCHAIN_DIR}/bin:${PATH}" CC="${TOOLCHAIN_DIR}/bin/gcc" ./configure --prefix="${TOOLCHAIN_DIR}" --static \
      && PATH="${TOOLCHAIN_DIR}/bin:${PATH}" make -j"$(nproc)" \
      && PATH="${TOOLCHAIN_DIR}/bin:${PATH}" make install) \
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
ENV PATH=${JAVA_HOME}/bin:${GRADLE_HOME}/bin:${PATH}:${TOOLCHAIN_DIR}/bin
ENV JAVA_TOOL_OPTIONS="--sun-misc-unsafe-memory-access=allow --enable-native-access=ALL-UNNAMED"
ENV NPM_CONFIG_UPDATE_NOTIFIER=false
WORKDIR /workspace
ENTRYPOINT []
