#!/usr/bin/env bash
set -euo pipefail

MEMORY="${MEMORY:-4gb}"
GIT_PROJECT="${PWD##*/}"
IMAGE="${IMAGE:-graalvm-dev}"
TAG="${TAG:-latest}"
PRESS_HTTP_PORT="${PRESS_HTTP_PORT:-8082}"

docker run \
  -e JAVA_TOOL_OPTIONS="--sun-misc-unsafe-memory-access=allow" \
  -p "127.0.0.1:${PRESS_HTTP_PORT}:8082" \
  -i --rm \
  -v "${PWD}:/git/${GIT_PROJECT}/" \
  -w "/git/${GIT_PROJECT}" \
  --memory="${MEMORY}" \
  "${IMAGE}:${TAG}" \
  bash -lc '
set -euo pipefail
echo "=== Gradle :backend:test ==="
./gradlew :backend:test --warning-mode all
echo "=== Runtime smoke (installDist + HTTP) ==="
./gradlew :backend:installDist -q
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
