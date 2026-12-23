#!/usr/bin/env bash
set -euo pipefail

PORT="${PRESS_HTTP_PORT:-18086}"
DB_DIR="$(mktemp -d)"
LOG="$(mktemp)"

cleanup() {
  if [ -n "${PID:-}" ]; then
    kill "$PID" 2>/dev/null || true
    wait "$PID" 2>/dev/null || true
  fi
  rm -rf "$DB_DIR"
  rm -f "$LOG"
}
trap cleanup EXIT

http_get() {
  local url="$1"
  if command -v curl >/dev/null 2>&1; then
    curl -fsS "$url"
  else
    wget -qO- "$url"
  fi
}

./backend/build/backend \
  "-Dpress.jdbc.url=jdbc:h2:${DB_DIR}/press" \
  "-Dpress.http.host=127.0.0.1" \
  "-Dpress.http.port=${PORT}" >"$LOG" 2>&1 &
PID=$!

for i in $(seq 1 60); do
  if http_get "http://127.0.0.1:${PORT}/rest/server/get" >/dev/null 2>&1; then
    echo "native ready after ${i}s"
    break
  fi
  sleep 1
  if [ "$i" -eq 60 ]; then
    echo "native binary failed to start"
    cat "$LOG"
    exit 1
  fi
done

http_get "http://127.0.0.1:${PORT}/rest/server/get" | grep -q "initialSetupRequired"
http_get "http://127.0.0.1:${PORT}/" | grep -q "<!DOCTYPE html"
http_get "http://127.0.0.1:${PORT}/assets/favicon.svg" | grep -q "<svg"
http_get "http://127.0.0.1:${PORT}/favicon.ico" >/dev/null
http_get "http://127.0.0.1:${PORT}/assets/press-frontend.js" >/dev/null
./backend/build/backend -XX:MinHeapSize=4m -XX:MaxHeapSize=16m -XX:MaxNewSize=8m "-Dpress.http.port=${PORT}" --healthcheck
echo "native smoke: OK"
