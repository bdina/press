#!/usr/bin/env bash
set -euo pipefail

MEMORY="${MEMORY:-4gb}"
GIT_PROJECT="${PWD##*/}"
IMAGE="${IMAGE:-graalvm-dev}"
TAG="${TAG:-latest}"
PRESS_HTTP_PORT="${PRESS_HTTP_PORT:-8082}"
mkdir -p "${PWD}/.gradle-docker" "${PWD}/.gradle-project-docker"
GRADLE_USER_HOME_IN_CONTAINER="${GRADLE_USER_HOME_IN_CONTAINER:-/git/${GIT_PROJECT}/.gradle-docker}"
GRADLE_PROJECT_CACHE_IN_CONTAINER="${GRADLE_PROJECT_CACHE_IN_CONTAINER:-/git/${GIT_PROJECT}/.gradle-project-docker}"
DOCKER_GRADLE_OPTS="-Dorg.gradle.projectcachedir=${GRADLE_PROJECT_CACHE_IN_CONTAINER}"

docker run \
  -e JAVA_TOOL_OPTIONS="--sun-misc-unsafe-memory-access=allow --enable-native-access=ALL-UNNAMED" \
  -e NPM_CONFIG_UPDATE_NOTIFIER=false \
  -e GRADLE_USER_HOME="${GRADLE_USER_HOME_IN_CONTAINER}" \
  -e GRADLE_OPTS="${DOCKER_GRADLE_OPTS}" \
  -p "127.0.0.1:${PRESS_HTTP_PORT}:8082" \
  -i --rm \
  -v "${PWD}:/git/${GIT_PROJECT}/" \
  -w "/git/${GIT_PROJECT}" \
  --memory="${MEMORY}" \
  "${IMAGE}:${TAG}" \
  bash -lc '
set -euo pipefail
echo "=== Gradle :backend:test ==="
gradle :backend:test --no-daemon --warning-mode all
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
echo "GET /rest/server/get OK"
echo "=== docker-smoke: all checks passed ==="
'
