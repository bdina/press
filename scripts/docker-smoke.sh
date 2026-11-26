#!/usr/bin/env bash
set -euo pipefail

MEMORY="${MEMORY:-4gb}"
TMPFS_SIZE="${TMPFS_SIZE:-2g}"
GIT_PROJECT="${PWD##*/}"
IMAGE="${IMAGE:-graalvm-dev}"
TAG="${TAG:-latest}"
PRESS_HTTP_PORT="${PRESS_HTTP_PORT:-8082}"
PRESS_REQUIRE_CLEAN_VERSION="${PRESS_REQUIRE_CLEAN_VERSION:-0}"
PRESS_LOCAL_GRADLE_CACHE="${PRESS_LOCAL_GRADLE_CACHE:-0}"
GRADLE_CACHE_VOLUME="${GRADLE_CACHE_VOLUME:-${GIT_PROJECT}-gradle-cache}"
GRADLE_PROJECT_CACHE_VOLUME="${GRADLE_PROJECT_CACHE_VOLUME:-${GIT_PROJECT}-gradle-project-cache}"
DAEMON_CONTAINER="${PRESS_DAEMON_CONTAINER:-${GIT_PROJECT}-dev-daemon}"
M2_DIR="${M2_DIR-${HOME}/.m2}"

M2_FLAGS=()
if [ -n "${M2_DIR}" ] && [ -d "${M2_DIR}/repository" ]; then
  M2_FLAGS=(-v "${M2_DIR}:/root/.m2:ro")
fi

if [ "${PRESS_LOCAL_GRADLE_CACHE}" != "1" ] && docker ps --format '{{.Names}}' | grep -qx "${DAEMON_CONTAINER}"; then
  docker exec "${DAEMON_CONTAINER}" gradle --stop >/dev/null 2>&1 || true
fi

CACHE_FLAGS=()
if [ "${PRESS_LOCAL_GRADLE_CACHE}" = "1" ]; then
  mkdir -p "${PWD}/.gradle-docker" "${PWD}/.gradle-project-docker"
  GRADLE_USER_HOME_IN_CONTAINER="${GRADLE_USER_HOME_IN_CONTAINER:-/git/${GIT_PROJECT}/.gradle-docker}"
  GRADLE_PROJECT_CACHE_IN_CONTAINER="${GRADLE_PROJECT_CACHE_IN_CONTAINER:-/git/${GIT_PROJECT}/.gradle-project-docker}"
else
  GRADLE_USER_HOME_IN_CONTAINER="${GRADLE_USER_HOME_IN_CONTAINER:-/root/.gradle}"
  GRADLE_PROJECT_CACHE_IN_CONTAINER="${GRADLE_PROJECT_CACHE_IN_CONTAINER:-/var/cache/gradle-project}"
  CACHE_FLAGS=(
    -v "${GRADLE_CACHE_VOLUME}:${GRADLE_USER_HOME_IN_CONTAINER}"
    -v "${GRADLE_PROJECT_CACHE_VOLUME}:${GRADLE_PROJECT_CACHE_IN_CONTAINER}"
  )
fi
DOCKER_GRADLE_OPTS="-Dorg.gradle.projectcachedir=${GRADLE_PROJECT_CACHE_IN_CONTAINER} -Dorg.gradle.vfs.watch=false"

GITIGNORE_FLAGS=()
HOST_GITIGNORE=""
if command -v git >/dev/null 2>&1; then
  HOST_GITIGNORE=$(git config --path --get core.excludesfile 2>/dev/null || true)
fi
if [ -z "$HOST_GITIGNORE" ]; then
  HOST_GITIGNORE="${XDG_CONFIG_HOME:-${HOME}/.config}/git/ignore"
fi
if [ -n "$HOST_GITIGNORE" ] && [ -f "$HOST_GITIGNORE" ] && [ -r "$HOST_GITIGNORE" ]; then
  GITIGNORE_FLAGS=(-v "${HOST_GITIGNORE}:/root/.config/git/ignore:ro")
fi

docker run \
  -e JAVA_TOOL_OPTIONS="--sun-misc-unsafe-memory-access=allow --enable-native-access=ALL-UNNAMED" \
  -e NPM_CONFIG_UPDATE_NOTIFIER=false \
  -e TMPDIR=/tmp \
  -e GRADLE_USER_HOME="${GRADLE_USER_HOME_IN_CONTAINER}" \
  -e GRADLE_OPTS="${DOCKER_GRADLE_OPTS}" \
  -e PRESS_REQUIRE_CLEAN_VERSION="${PRESS_REQUIRE_CLEAN_VERSION}" \
  --tmpfs "/tmp:rw,exec,nosuid,nodev,size=${TMPFS_SIZE}" \
  -p "127.0.0.1:${PRESS_HTTP_PORT}:8082" \
  -i --rm \
  -v "${PWD}:/git/${GIT_PROJECT}/" \
  "${CACHE_FLAGS[@]}" \
  "${M2_FLAGS[@]}" \
  "${GITIGNORE_FLAGS[@]}" \
  -w "/git/${GIT_PROJECT}" \
  --memory="${MEMORY}" \
  "${IMAGE}:${TAG}" \
  bash -lc '
set -euo pipefail
echo "=== Gradle :backend:test ==="
gradle verifyDockerIgnore :backend:test --no-daemon --warning-mode all
if [ "${PRESS_REQUIRE_CLEAN_VERSION:-0}" = "1" ]; then
  gradle verifyCleanVersion --no-daemon --warning-mode all
fi
echo "=== Runtime smoke (installDist + HTTP) ==="
gradle :backend:installDist --no-daemon -q
BIN=$(find backend/build/install -type f -path "*/bin/*" ! -name "*.bat" | head -1)
"$BIN" &
PID=$!
cleanup() {
  kill "$PID" 2>/dev/null || true
  wait "$PID" 2>/dev/null || true
}
trap cleanup EXIT
for i in $(seq 1 90); do
  if wget -qO /tmp/press_root.html "http://127.0.0.1:8082/" 2>/dev/null; then
    echo "GET / OK (${i}s)"
    break
  fi
  sleep 1
  if [ "$i" -eq 90 ]; then
    echo "timeout waiting for HTTP (graalvm-dev has wget, not curl)"
    exit 1
  fi
done
grep -q "<!DOCTYPE html" /tmp/press_root.html
grep -q "press-frontend" /tmp/press_root.html
echo "index.html looks valid"
wget -qO /tmp/press_api.json "http://127.0.0.1:8082/rest/server/get"
API=$(cat /tmp/press_api.json)
echo "$API" | grep -q "initialSetupRequired"
if [ "${PRESS_REQUIRE_CLEAN_VERSION:-0}" = "1" ]; then
  if echo "$API" | grep -q "\.dirty"; then
    echo "Expected clean version in /rest/server/get, got: $API"
    exit 1
  fi
fi
echo "GET /rest/server/get OK"
echo "=== docker-smoke: all checks passed ==="
'
