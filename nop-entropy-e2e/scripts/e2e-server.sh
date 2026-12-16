#!/usr/bin/env bash
# E2E backend lifecycle for nop-entropy-e2e (flux-test runner does NOT start servers).
#
# Startup strategy (roadmap ai-dev/backlog/flux-test-e2e-migration-roadmap.md, hard
# constraint 6): prefer the nop-ib dev launcher (ib-run-dev) — dev-mode yaml edits
# take effect immediately, no repackaging. Fall back to `java -jar` fast-jar when
# nop-ib is unavailable. Modeled on nop-app-erp scripts/start-e2e-server.sh.
#
# Usage:
#   scripts/e2e-server.sh <auth|code|job|web> start|stop|restart|status
#   PORT=8181 scripts/e2e-server.sh auth start     # override port
set -euo pipefail

E2E_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
REPO="$(cd "$E2E_ROOT/.." && pwd)"
IBRUN_DEV="$HOME/nop-ib/bin/ib-run-dev"

BACKENDS=(
  "auth:nop-auth/nop-auth-app:8080"
  "code:nop-code/nop-code-app:8081"
  "job:nop-job/nop-job-app:8082"
  "web:nop-demo/nop-quarkus-demo:8083"
)

resolve() {
  local key="$1"
  for row in "${BACKENDS[@]}"; do
    IFS=':' read -r k module defport <<<"$row"
    if [[ "$k" == "$key" ]]; then
      MODULE="$module"
      MODULE_DIR="$REPO/$module"
      PORT="${PORT:-$defport}"
      return 0
    fi
  done
  echo "unknown backend '$key' (expected: auth|code|job|web)" >&2
  exit 3
}

use_nopib() { [[ -x "$IBRUN_DEV" ]]; }

jvm_options() {
  # flux render mode is mandatory for all e2e backends; port/profile are supplied
  # by ib-run-dev itself.
  echo "-Dnop.web.render-mode=flux"
}

wait_ready() {
  for _ in $(seq 1 120); do
    local code
    code="$(curl -s -o /dev/null -w '%{http_code}' --max-time 2 "http://127.0.0.1:$PORT/" || true)"
    case "$code" in 200|302|401|403) return 0;; esac
    sleep 1
  done
  echo "server did not become ready on $PORT — tail of $LOG:" >&2
  tail -30 "$LOG" >&2 2>/dev/null || true
  return 1
}

# ib-run-dev --stop can return while the old JVM is still shutting down.
wait_down() {
  for _ in $(seq 1 60); do
    local code
    code="$(curl -s -o /dev/null -w '%{http_code}' --max-time 1 "http://127.0.0.1:$PORT/" || true)"
    case "$code" in 200|302|401|403) sleep 0.5;; *) return 0;; esac
  done
  echo "server did not stop on $PORT" >&2
  return 1
}

fast_jar() { echo "$MODULE_DIR/target/quarkus-app/quarkus-run.jar"; }

start() {
  local dev_dir="$REPO/_tmp/nop-ib/dev/$MODULE"
  local log_dir="$E2E_ROOT/_tmp/logs"
  LOG="$log_dir/$MODULE.log"
  mkdir -p "$log_dir"
  if use_nopib; then
    if [[ ! -f "$(fast_jar)" ]]; then
      echo "nop-ib launcher present but fast-jar missing; building baseline (skipTests)" >&2
      (cd "$REPO" && ./mvnw -ntp -q -pl "${MODULE_DIR#"$REPO"/}" clean package -DskipTests \
        -Dquarkus.package.type=fast-jar -Dquarkus.datasource.db-kind=h2)
    fi
    export JAVA_TOOL_OPTIONS="$(jvm_options)"
    cd "$REPO"
    "$IBRUN_DEV" "$MODULE" "" --framework quarkus --profile dev --port "$PORT" --start
    wait_ready
    cp "$dev_dir/app.log" "$LOG" 2>/dev/null || true
    echo "started (nop-ib): $MODULE port=$PORT log=$LOG"
  else
    echo "nop-ib launcher unavailable; falling back to java -jar fast-jar" >&2
    if [[ ! -f "$(fast_jar)" ]]; then
      (cd "$REPO" && ./mvnw -ntp -q -pl "${MODULE_DIR#"$REPO"/}" clean package -DskipTests \
        -Dquarkus.package.type=fast-jar -Dquarkus.datasource.db-kind=h2)
    fi
    nohup java $(jvm_options) \
      -Dquarkus.http.port="$PORT" -Dquarkus.profile=dev \
      -jar "$(fast_jar)" > "$LOG" 2>&1 &
    wait_ready
    echo "started (traditional): $MODULE port=$PORT log=$LOG"
  fi
}

stop() {
  cd "$REPO"
  if use_nopib; then
    "$IBRUN_DEV" "$MODULE" --stop 2>/dev/null || true
  fi
  local pid
  # Only the LISTEN socket owner is the server; ESTABLISHED client connections
  # (e.g. the test process's keep-alive) must not be killed.
  pid="$(lsof -nP -tiTCP:"$PORT" -sTCP:LISTEN 2>/dev/null || true)"
  if [[ -n "$pid" ]]; then
    kill "$pid" 2>/dev/null || true
    for _ in $(seq 1 20); do
      kill -0 "$pid" 2>/dev/null || break
      sleep 0.5
    done
    kill -9 "$pid" 2>/dev/null || true
  fi
  wait_down || true
  echo "stopped $MODULE"
}

status() {
  local pid
  pid="$(lsof -nP -tiTCP:"$PORT" -sTCP:LISTEN 2>/dev/null || true)"
  if [[ -n "$pid" ]]; then
    echo "running: $MODULE port=$PORT pid=$pid"
  else
    echo "stopped: $MODULE port=$PORT"
  fi
}

[[ $# -eq 2 ]] || { echo "usage: $0 <auth|code|job|web> {start|stop|restart|status}" >&2; exit 3; }
resolve "$1"
case "$2" in
  start) start;;
  stop) stop;;
  restart) stop; start;;
  status) status;;
  *) echo "usage: $0 <auth|code|job|web> {start|stop|restart|status}" >&2; exit 3;;
esac
