#!/usr/bin/env bash
set -euo pipefail

DB_DIR="$(mktemp -d)"
DB_DIR_ALT="$(mktemp -d)"
PORT_A=18087
PORT_B=18088
PID_A=""
PID_B=""

http_get() {
  local url="$1"
  if command -v curl >/dev/null 2>&1; then
    curl -fsS "$url"
  else
    wget -qO- "$url"
  fi
}

http_post_json() {
  local url="$1"
  local body="$2"
  if command -v curl >/dev/null 2>&1; then
    curl -fsS -X POST -H 'Content-Type: application/json' -d "$body" "$url"
  else
    wget --method=POST --header='Content-Type: application/json' --body-data="$body" -qO- "$url"
  fi
}

cleanup() {
  [ -n "$PID_A" ] && kill "$PID_A" 2>/dev/null || true
  [ -n "$PID_B" ] && kill "$PID_B" 2>/dev/null || true
  [ -n "$PID_A" ] && wait "$PID_A" 2>/dev/null || true
  [ -n "$PID_B" ] && wait "$PID_B" 2>/dev/null || true
  rm -rf "$DB_DIR"
  rm -rf "$DB_DIR_ALT"
}
trap cleanup EXIT

wait_for_ready() {
  local port="$1"
  for i in $(seq 1 60); do
    if http_get "http://127.0.0.1:${port}/rest/server/get" >/dev/null 2>&1; then
      return 0
    fi
    sleep 1
  done
  echo "timeout waiting for port ${port}" >&2
  return 1
}

check_ready() {
  local port="$1"
  local auth='Basic YWRtaW46c2VjcmV0MTI='
  http_get "http://127.0.0.1:${port}/rest/server/get" | grep -q '"initialSetupRequired":false'
  if command -v curl >/dev/null 2>&1; then
    curl -fsS -H "Authorization: ${auth}" "http://127.0.0.1:${port}/rest/user/profile" | grep -q '"name":"admin"'
  else
    wget --header="Authorization: ${auth}" -qO- "http://127.0.0.1:${port}/rest/user/profile" | grep -q '"name":"admin"'
  fi
}

echo "Phase 1: create DB with JVM"
java --sun-misc-unsafe-memory-access=allow \
  "-Dpress.jdbc.url=jdbc:h2:${DB_DIR}/press" \
  "-Dpress.http.host=127.0.0.1" \
  "-Dpress.http.port=${PORT_A}" \
  -jar backend/build/libs/press.jar &
PID_A=$!
wait_for_ready "$PORT_A"
http_post_json "http://127.0.0.1:${PORT_A}/rest/user/initialSetup" \
  '{"name":"admin","password":"secret12","email":"a@b.c"}' >/dev/null
check_ready "$PORT_A"
kill "$PID_A" 2>/dev/null || true
wait "$PID_A" 2>/dev/null || true
PID_A=""

echo "Phase 2: read DB with native"
./backend/build/backend \
  "-Dpress.jdbc.url=jdbc:h2:${DB_DIR}/press" \
  "-Dpress.http.host=127.0.0.1" \
  "-Dpress.http.port=${PORT_B}" &
PID_B=$!
wait_for_ready "$PORT_B"
check_ready "$PORT_B"
kill "$PID_B" 2>/dev/null || true
wait "$PID_B" 2>/dev/null || true
PID_B=""

echo "Phase 3: read DB again with JVM"
java --sun-misc-unsafe-memory-access=allow \
  "-Dpress.jdbc.url=jdbc:h2:${DB_DIR}/press" \
  "-Dpress.http.host=127.0.0.1" \
  "-Dpress.http.port=${PORT_A}" \
  -jar backend/build/libs/press.jar &
PID_A=$!
wait_for_ready "$PORT_A"
check_ready "$PORT_A"
kill "$PID_A" 2>/dev/null || true
wait "$PID_A" 2>/dev/null || true
PID_A=""

echo "Phase 4: create DB with native"
./backend/build/backend \
  "-Dpress.jdbc.url=jdbc:h2:${DB_DIR_ALT}/press" \
  "-Dpress.http.host=127.0.0.1" \
  "-Dpress.http.port=${PORT_B}" &
PID_B=$!
wait_for_ready "$PORT_B"
http_post_json "http://127.0.0.1:${PORT_B}/rest/user/initialSetup" \
  '{"name":"admin","password":"secret12","email":"a@b.c"}' >/dev/null
check_ready "$PORT_B"
kill "$PID_B" 2>/dev/null || true
wait "$PID_B" 2>/dev/null || true
PID_B=""

echo "Phase 5: read DB with JVM"
java --sun-misc-unsafe-memory-access=allow \
  "-Dpress.jdbc.url=jdbc:h2:${DB_DIR_ALT}/press" \
  "-Dpress.http.host=127.0.0.1" \
  "-Dpress.http.port=${PORT_A}" \
  -jar backend/build/libs/press.jar &
PID_A=$!
wait_for_ready "$PORT_A"
check_ready "$PORT_A"
kill "$PID_A" 2>/dev/null || true
wait "$PID_A" 2>/dev/null || true
PID_A=""

echo "Phase 6: read DB again with native"
./backend/build/backend \
  "-Dpress.jdbc.url=jdbc:h2:${DB_DIR_ALT}/press" \
  "-Dpress.http.host=127.0.0.1" \
  "-Dpress.http.port=${PORT_B}" &
PID_B=$!
wait_for_ready "$PORT_B"
check_ready "$PORT_B"
kill "$PID_B" 2>/dev/null || true
wait "$PID_B" 2>/dev/null || true
PID_B=""

echo "cross-runtime smoke: OK"
