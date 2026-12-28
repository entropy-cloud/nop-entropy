#!/usr/bin/env bash
# package-ib.sh — build nop-ib and install a self-contained distribution to
# ~/nop-ib (owner directive 2026-11-17).
#
# Layout produced:
#   ~/nop-ib/nop-ib.jar        the self-contained CLI/service jar (shaded)
#   ~/nop-ib/bin/ib            client CLI wrapper (any project, any cwd)
#   ~/nop-ib/bin/start.sh      start the HTTP service
#   ~/nop-ib/bin/stop.sh       stop the HTTP service
#   ~/nop-ib/bin/*.cmd         Windows cmd counterparts (ib/ib-run/start/stop)
#   ~/nop-ib/README.md         usage guide
#
# Usage: nop-tools/nop-ib/bin/package-ib.sh [target-dir]   (default ~/nop-ib)
set -euo pipefail
BIN_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MOD_DIR="$(cd "$BIN_DIR/.." && pwd)"
ROOT="$(cd "$MOD_DIR/../.." && pwd)"
DEST="${1:-$HOME/nop-ib}"

echo "== building nop-tools/nop-ib (skip tests) =="
# NOP_IB_SKIP_BUILD=1 skips the Maven build (jar already fresh) — lets the
# packaging step run where ./mvnw cannot (e.g. wrapper download unavailable;
# build with local Maven first: mvn -pl nop-tools/nop-ib -am -DskipTests package)
if [ "${NOP_IB_SKIP_BUILD:-0}" != "1" ]; then
    (cd "$ROOT" && ./mvnw -q -pl nop-tools/nop-ib -am -DskipTests package)
fi

echo "== staging $DEST =="
mkdir -p "$DEST/bin"
# shade produces the self-contained uber jar (owner 2026-11-18: lib/ dropped —
# the shaded nop-ib.jar needs no dependency dir; the plain versioned jar has NO
# main-class manifest, so prefer the shaded one explicitly)
if [ -f "$MOD_DIR/target/nop-ib.jar" ]; then
    cp "$MOD_DIR/target/nop-ib.jar" "$DEST/nop-ib.jar"
else
    echo "ERROR: shaded target/nop-ib.jar missing (shade plugin did not run)" >&2
    exit 1
fi

echo "== writing scripts =="
cat > "$DEST/bin/ib" <<'WRAPPER'
#!/usr/bin/env bash
# ib — nop-ib CLI client against the ~/nop-ib distribution.
# Works for ANY Maven project from ANY cwd (pass the project dir via CLI cwd
# or use the HTTP service with projectDir).
set -euo pipefail
DIST="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CP="$DIST/nop-ib.jar"
exec java -Xmx2g -cp "$CP" io.nop.ib.NopIbMain "$@"
WRAPPER

cat > "$DEST/bin/start.sh" <<'STARTER'
#!/usr/bin/env bash
# start.sh — start the nop-ib HTTP service (default port 8188, env NOP_IB_PORT).
# Idempotent: a healthy running instance is reported and left alone.
set -euo pipefail
DIST="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# 本机 Maven 路径配置（单一来源 = $DIST/nop-ib.conf，路径一律 /）
if [ -f "$DIST/nop-ib.conf" ]; then
    # shellcheck disable=SC1090
    . "$DIST/nop-ib.conf"
fi
JAVA_EXTRA=()
if [ -n "${NOP_IB_MAVEN:-}" ]; then
    JAVA_EXTRA+=("-Dnop.ib.maven=$NOP_IB_MAVEN")
fi
# Maven 委派超时（分钟；默认 10）——整 reactor 冷路径委派在大仓/慢机需调大
if [ -n "${NOP_IB_MAVEN_TIMEOUT:-}" ]; then
    JAVA_EXTRA+=("-Dnop.ib.maven.timeout=$NOP_IB_MAVEN_TIMEOUT")
fi
# IB-FIX-6：RUNNING 任务超过该毫秒数无任何输出即判死（默认 30 分钟，与 ib-run 超时对齐）
if [ -n "${NOP_IB_JOB_STALL_TIMEOUT_MS:-}" ]; then
    JAVA_EXTRA+=("-Dnop.ib.jobStallTimeoutMillis=$NOP_IB_JOB_STALL_TIMEOUT_MS")
fi
PORT="${NOP_IB_PORT:-8188}"
PIDFILE="$DIST/nop-ib.pid"
LOG="$DIST/nop-ib.log"
HEALTH="http://127.0.0.1:$PORT/v1/health"

# Idempotent by OBSERVED health, not by pidfile: a stale/missing pidfile with a
# healthy instance on the port used to spawn a second JVM and die on bind.
if curl -sf "$HEALTH" > /dev/null 2>&1; then
    if [ -f "$PIDFILE" ] && kill -0 "$(cat "$PIDFILE")" 2>/dev/null; then
        echo "nop-ib already running (pid $(cat "$PIDFILE"), port $PORT)"
    else
        echo "nop-ib already healthy on port $PORT (pidfile missing/stale; left running)"
    fi
    curl -s "$HEALTH"; echo
    exit 0
fi

# Rotate only when a NEW process is really going to start: rotating on an
# adoption call would move the log of the healthy running instance.
if [ -f "$LOG" ] && [ "$(wc -c < "$LOG" | tr -d ' ')" -gt 104857600 ]; then
    rm -f "$LOG.3"
    [ -f "$LOG.2" ] && mv "$LOG.2" "$LOG.3"
    [ -f "$LOG.1" ] && mv "$LOG.1" "$LOG.2"
    mv "$LOG" "$LOG.1"
fi
if [ -f "$DIST/logback-service.xml" ]; then
    JAVA_EXTRA+=("-Dlogback.configurationFile=$DIST/logback-service.xml")
fi
# plan 2698 (correction C-8): the logback template resolves its rolling file
# via the nop.ib.dist property — set it here so nop-ib.log lands in the dist
# dir regardless of the start.sh caller's cwd.
JAVA_EXTRA+=("-Dnop.ib.dist=$DIST")
ERRLOG="$DIST/nop-ib.err.log"
# plan 2698 (correction C-8, option b): raw System.err (watchdog kill lines +
# thread dumps) needs a bounded home separate from the logback-owned
# nop-ib.log: rotate err.log at startup once past 10MB.
if [ -f "$ERRLOG" ] && [ "$(wc -c < "$ERRLOG" | tr -d ' ')" -gt 10485760 ]; then
    rm -f "$ERRLOG.1"
    mv "$ERRLOG" "$ERRLOG.1"
fi
if (( ${#JAVA_EXTRA[@]} > 0 )); then
    nohup java -Xmx4g "${JAVA_EXTRA[@]}" -cp "$DIST/nop-ib.jar" \
        io.nop.ib.NopIbMain serve --http --port "$PORT" \
        >> /dev/null 2>> "$ERRLOG" &
else
    nohup java -Xmx4g -Dnop.ib.dist="$DIST" -cp "$DIST/nop-ib.jar" \
        io.nop.ib.NopIbMain serve --http --port "$PORT" \
        >> /dev/null 2>> "$ERRLOG" &
fi
PID=$!
echo "$PID" > "$PIDFILE"
for i in $(seq 1 30); do
    if curl -sf "$HEALTH" > /dev/null 2>&1; then
        echo "nop-ib started (pid $PID, port $PORT, log $LOG)"
        curl -s "$HEALTH"; echo
        exit 0
    fi
    if ! kill -0 "$PID" 2>/dev/null; then
        echo "nop-ib exited during startup (pid $PID, port $PORT) — last log lines:" >&2
        tail -n 20 "$LOG" >&2 2>/dev/null || true
        rm -f "$PIDFILE"
        exit 1
    fi
    sleep 0.5
done
echo "nop-ib failed to become healthy — see $LOG" >&2
exit 1
STARTER

# Service-only logging config (plan 2698): shipped as a REAL template file
# (bin/logback-service.xml in the module source tree), not an inline heredoc —
# TestServiceLogbackConfig parses it directly. Copied next to the jar; start.sh
# passes -Dlogback.configurationFile=$DIST/logback-service.xml.
cp "$BIN_DIR/logback-service.xml" "$DEST/logback-service.xml"

cat > "$DEST/bin/stop.sh" <<'STOPPER'
#!/usr/bin/env bash
# stop.sh — stop the nop-ib HTTP service started by start.sh.
set -euo pipefail
DIST="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PIDFILE="$DIST/nop-ib.pid"
if [ ! -f "$PIDFILE" ]; then
    echo "no pidfile — not started via start.sh?"; exit 0
fi
PID=$(cat "$PIDFILE")
if kill -0 "$PID" 2>/dev/null; then
    CMDLINE="$(ps -p "$PID" -o args= 2>/dev/null || true)"
    case "$CMDLINE" in
        *nop-ib*|*NopIbMain*)
            kill "$PID"
            for i in $(seq 1 20); do kill -0 "$PID" 2>/dev/null || break; sleep 0.5; done
            kill -0 "$PID" 2>/dev/null && kill -9 "$PID"
            echo "nop-ib stopped (pid $PID)"
            ;;
        *)
            echo "refusing to kill pid $PID (not a nop-ib process: $CMDLINE)" >&2
            rm -f "$PIDFILE"
            exit 1
            ;;
    esac
else
    echo "stale pidfile (pid $PID not running)"
fi
rm -f "$PIDFILE"
STOPPER

cat > "$DEST/bin/ib-run" <<'IBRUN'
#!/usr/bin/env bash
# ib-run — thin HTTP facade over the nop-ib serve service (port 8188).
#
# plan 2609 (V4/W4): the client logic lives in the shaded nop-ib jar
# (io.nop.ib.ibrun.Main) — this wrapper is pure sh: env passthrough, an
# optional test classpath injection (IB_CP), and a JDK pre-check. No
# python3/curl dependency anymore.
#
#   ib-run check --paths src/Foo.java --json
#   ib-run compile --paths nop-auth/...          # from any cwd inside the repo
#   ib-run --dir /path/to/repo test --plans X    # explicit project dir
#   ib-run model refresh
#   ib-run status
#   ib-run wait <jobId>                          # re-attach to a running job
#
# If the client-side wait times out the SERVER job keeps running — re-attach
# with `ib-run wait <jobId>` (the timeout message prints both).
set -euo pipefail

# java pre-check: explicit, actionable error instead of a cryptic failure
if ! command -v java >/dev/null 2>&1; then
  echo "ib-run requires a JDK 21+ 'java' on PATH (see AGENTS.md Java setup)" >&2
  exit 3
fi

DIST="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# IB_CP: test seam — run the client against a dev classpath instead of the
# shaded jar (TestBinScripts pins exercise the real sh wrapper this way)
CP="${IB_CP:-$DIST/nop-ib.jar}"
exec java -cp "$CP" io.nop.ib.ibrun.Main "$@"
IBRUN

cat > "$DEST/bin/ib-run-dev" <<'IBRUNDEV'
#!/usr/bin/env bash
# ib-run-dev — IDEA-like dev launch: application classes straight from the
# module classes output + dependency classpath (no app jar, no packaging).
# Spring: java @<argfile generated by ib classpath> <main> [args]
# Quarkus: java -jar the pre-existing fast-jar (augmentation is the only
#          allowed pre-packaging) after a read-only baseline preflight.
set -euo pipefail
DIST="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
IBRUN="$DIST/bin/ib-run"
usage() {
  echo "usage: ib-run-dev <module> <mainClass> [--scope main|test|runtime] [--debug-port N]" >&2
  echo "                  [--framework spring|quarkus] [--profile dev] [--port N]" >&2
  echo "                  [--args 'app args...'] [--start|--stop|--restart|--status]" >&2
}
MODULE=""; MAIN=""; SCOPE="runtime"; DEBUG_PORT=""; PROFILE="dev"; PORT=""
FRAMEWORK=""; ACTION="start"; APP_ARGS=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --scope) SCOPE="$2"; shift 2;;
    --debug-port) DEBUG_PORT="$2"; shift 2;;
    --framework) FRAMEWORK="$2"; shift 2;;
    --profile) PROFILE="$2"; shift 2;;
    --port) PORT="$2"; shift 2;;
    --args) APP_ARGS="$2"; shift 2;;
    --start|--stop|--restart|--status) ACTION="${1#--}"; shift;;
    -h|--help) usage; exit 0;;
    *) if [[ -z "$MODULE" ]]; then MODULE="$1"
       elif [[ -z "$MAIN" ]]; then MAIN="$1"
       else APP_ARGS="$APP_ARGS $1"; fi
       shift;;
  esac
done
[[ -n "$MODULE" ]] || { usage; exit 3; }
case "$MODULE" in
  /*|..|../*|*/..|*/../*)
    echo "usage error: invalid module path '$MODULE' (must stay inside repo)" >&2
    exit 3
    ;;
esac
REPO="$(git rev-parse --show-toplevel 2>/dev/null || pwd)"
STATE="$REPO/_tmp/nop-ib/dev/$MODULE"
mkdir -p "$STATE/cwd"
PIDFILE="$STATE/pid"; LOG="$STATE/app.log"; ARGSFILE="$STATE/classpath.args"; PORTFILE="$STATE/port"
[[ -z "$PORT" ]] && PORT="$(cat "$PORTFILE" 2>/dev/null || true)"
[[ -z "$PORT" ]] && PORT="8080"
if [[ -z "$FRAMEWORK" ]]; then
  case "$MODULE$MAIN" in *quarkus*) FRAMEWORK="quarkus";; *) FRAMEWORK="spring";; esac
fi
pid() { [[ -f "$PIDFILE" ]] && cat "$PIDFILE" || echo ""; }
alive() { local p; p="$(pid)"; [[ -n "$p" ]] && kill -0 "$p" 2>/dev/null; }
stop() {
  local p; p="$(pid)"
  if [[ -n "$p" ]] && kill -0 "$p" 2>/dev/null; then
    local cmdline
    cmdline="$(ps -p "$p" -o args= 2>/dev/null || true)"
    case "$cmdline" in
      *java*)
        pkill -TERM -P "$p" 2>/dev/null || true
        kill "$p" 2>/dev/null || true
        for _ in $(seq 1 20); do kill -0 "$p" 2>/dev/null || break; sleep 0.5; done
        kill -0 "$p" 2>/dev/null && kill -9 "$p" 2>/dev/null || true
        ;;
      *)
        echo "refusing to kill pid $p (not a java process: $cmdline)" >&2
        ;;
    esac
  fi
  rm -f "$PIDFILE"
  echo "stopped $MODULE"
}
health() {
  local code
  code="$(curl -s -o /dev/null -w '%{http_code}' --max-time 2 "http://127.0.0.1:$PORT/actuator/health" || true)"
  [[ "$code" == "000" || -z "$code" ]] && code="$(curl -s -o /dev/null -w '%{http_code}' --max-time 2 "http://127.0.0.1:$PORT/" || true)"
  echo "${code:-000}"
}
status() {
  local p; p="$(pid)"
  if [[ -n "$p" ]] && kill -0 "$p" 2>/dev/null; then
    echo "running: $MODULE pid=$p http=$(health)"
  else
    echo "stopped: $MODULE"
  fi
}
start() {
  alive && { echo "already running: $(pid)"; exit 0; }
  local -a CMD; local WD
  if [[ "$FRAMEWORK" == "spring" ]]; then
    [[ -n "$MAIN" ]] || { echo "--main required for spring" >&2; exit 3; }
    local OUT
    OUT="$("$IBRUN" --dir "$REPO" classpath --module "$MODULE" --scope "$SCOPE" \
        --format argfile --out "$ARGSFILE" --json --quiet)" || { echo "$OUT" >&2; exit 1; }
    local AFILE
    AFILE="$(printf '%s' "$OUT" | python3 - <<'PY'
import json, sys
d = json.loads(sys.stdin.read())
p = d.get("payload")
if isinstance(p, dict):
    print(p.get("argFile") or "")
else:
    lines = [l for l in str(p or "").splitlines() if l.strip()]
    print(lines[-1].strip() if lines else "")
PY
)"
    [[ -f "$AFILE" ]] || { echo "argfile missing: $AFILE" >&2; exit 1; }
    CMD=(java "@$AFILE" "-Dserver.port=$PORT")
    [[ -n "$DEBUG_PORT" ]] && CMD+=("-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=$DEBUG_PORT")
    CMD+=("$MAIN")
    [[ -n "$APP_ARGS" ]] && read -ra EXTRA <<< "$APP_ARGS" && CMD+=("${EXTRA[@]}")
    WD="$STATE/cwd"
  else
    APP="$REPO/$MODULE/target/quarkus-app"
    for f in quarkus-run.jar quarkus/generated-bytecode.jar quarkus/quarkus-application.dat; do
      [[ -f "$APP/$f" ]] || { echo "quarkus baseline incomplete: missing $f — rerun augmentation" >&2; exit 2; }
    done
    local NEWER
    NEWER="$(find "$REPO/$MODULE" -path '*/target' -prune -o \
        \( -name '*.java' -o -name 'pom.xml' -o -name '*.yaml' \) \
        -newer "$APP/quarkus/quarkus-application.dat" -print 2>/dev/null | head -3)"
    [[ -z "$NEWER" ]] || { echo "quarkus baseline stale (newer: $NEWER) — rerun augmentation" >&2; exit 2; }
    CMD=(java "-Dquarkus.profile=$PROFILE" "-Dquarkus.http.port=$PORT" -jar "$APP/quarkus-run.jar")
    # clean cwd as well: launching from the module dir makes Nop VFS scan
    # src/main/resources/_vfs as file resources and collide with the jar copy.
    WD="$STATE/cwd"
  fi
  (
    cd "$WD"
    nohup "${CMD[@]}" >> "$LOG" 2>&1 &
    echo $! > "$PIDFILE"
    echo "$PORT" > "$PORTFILE"
  )
  for _ in $(seq 1 120); do
    if [[ "$(health)" != "000" ]]; then
      echo "started: $MODULE pid=$(pid) framework=$FRAMEWORK http=$(health) log=$LOG"
      exit 0
    fi
    sleep 1
  done
  echo "not healthy within 120s — see $LOG" >&2
  exit 1
}
case "$ACTION" in
  stop) stop;;
  status) status;;
  restart) stop; start;;
  start) start;;
  *) usage; exit 3;;
esac
IBRUNDEV

chmod +x "$DEST/bin/ib" "$DEST/bin/ib-run" "$DEST/bin/ib-run-dev" "$DEST/bin/start.sh" "$DEST/bin/stop.sh"

echo "== writing Windows cmd scripts =="
# Windows counterparts of the sh wrappers (owner 2026-12-25: the packaged
# distribution must carry BOTH cmd and sh entry points). ib-run-dev stays
# sh-only — its process/argfile plumbing is deeply POSIX (nohup, pkill, ps -o).
cat > "$DEST/bin/ib.cmd" <<'IB_CMD'
@echo off
rem ib - nop-ib CLI client (Windows counterpart of bin/ib)
setlocal
set "DIST=%~dp0.."
java -Xmx2g -cp "%DIST%\nop-ib.jar" io.nop.ib.NopIbMain %*
exit /b %errorlevel%
IB_CMD

cat > "$DEST/bin/ib-run.cmd" <<'IBRUN_CMD'
@echo off
rem ib-run - thin HTTP facade over the nop-ib serve service (Windows
rem counterpart of bin/ib-run; same client logic in the shaded jar).
rem IB_CP overrides the classpath (test seam), IB_PORT the service port.
setlocal
where java >nul 2>&1
if errorlevel 1 (
  echo ib-run requires a JDK 21+ 'java' on PATH (see AGENTS.md Java setup) 1>&2
  exit /b 3
)
set "DIST=%~dp0.."
set "CP=%DIST%\nop-ib.jar"
if defined IB_CP set "CP=%IB_CP%"
java -cp "%CP%" io.nop.ib.ibrun.Main %*
exit /b %errorlevel%
IBRUN_CMD

cat > "$DEST/bin/start.cmd" <<'START_CMD'
@echo off
rem start.cmd - start the nop-ib HTTP service (Windows counterpart of start.sh;
rem default port 8188, env NOP_IB_PORT overrides; idempotent by health probe).
setlocal EnableDelayedExpansion
set "DIST=%~dp0.."
if "%NOP_IB_PORT%"=="" (set "PORT=8188") else (set "PORT=%NOP_IB_PORT%")
set "HEALTH=http://127.0.0.1:!PORT!/v1/health"
curl -sf "!HEALTH!" >nul 2>&1
if not errorlevel 1 (
  echo nop-ib already healthy on port !PORT!
  curl -s "!HEALTH!"
  exit /b 0
)
set "JAVAARGS=-Xmx4g"
if defined NOP_IB_MAVEN set "JAVAARGS=!JAVAARGS! -Dnop.ib.maven=%NOP_IB_MAVEN%"
if defined NOP_IB_MAVEN_TIMEOUT set "JAVAARGS=!JAVAARGS! -Dnop.ib.maven.timeout=%NOP_IB_MAVEN_TIMEOUT%"
if defined NOP_IB_JOB_STALL_TIMEOUT_MS set "JAVAARGS=!JAVAARGS! -Dnop.ib.jobStallTimeoutMillis=%NOP_IB_JOB_STALL_TIMEOUT_MS%"
if exist "%DIST%\logback-service.xml" set "JAVAARGS=!JAVAARGS! -Dlogback.configurationFile=%DIST%\logback-service.xml -Dnop.ib.dist=%DIST%"
rem plan 2698 divergence note: Windows keeps >>nop-ib.log 2>&1 (no separate
rem err.log, no shell rotation); logback rolling still bounds the main log.
start "nop-ib" /min cmd /c "java !JAVAARGS! -cp "%DIST%\nop-ib.jar" io.nop.ib.NopIbMain serve --http --port !PORT! >>"%DIST%\nop-ib.log" 2>&1"
for /l %%i in (1,1,60) do (
  timeout /t 1 /nobreak >nul
  curl -sf "!HEALTH!" >nul 2>&1
  if not errorlevel 1 (
    rem pid discovery: the java process listening on the service port
    for /f "tokens=5" %%p in ('netstat -a -n -o ^| findstr ":!PORT! .*LISTENING"') do echo nop-ib started (pid %%p, port !PORT!, log %DIST%\nop-ib.log^)
    curl -s "!HEALTH!"
    exit /b 0
  )
)
echo nop-ib failed to become healthy - see %DIST%\nop-ib.log 1>&2
exit /b 1
START_CMD

cat > "$DEST/bin/stop.cmd" <<'STOP_CMD'
@echo off
rem stop.cmd - stop the nop-ib HTTP service (Windows counterpart of stop.sh).
setlocal EnableDelayedExpansion
set "DIST=%~dp0.."
if "%NOP_IB_PORT%"=="" (set "PORT=8188") else (set "PORT=%NOP_IB_PORT%")
set "PID="
if exist "%DIST%\nop-ib.pid" set /p PID=<"%DIST%\nop-ib.pid"
if defined PID (
  tasklist /FI "PID eq !PID!" 2>nul | find /i "java.exe" >nul
  if not errorlevel 1 (
    taskkill /PID !PID! >nul 2>&1
    echo nop-ib stopped (pid !PID!^)
  ) else (
    echo stale pidfile (pid !PID! not running^)
  )
  del "%DIST%\nop-ib.pid" >nul 2>&1
  exit /b 0
)
rem pidfile missing: fall back to the listener on the service port
for /f "tokens=5" %%p in ('netstat -a -n -o ^| findstr ":!PORT! .*LISTENING"') do (
  taskkill /PID %%p >nul 2>&1
  echo nop-ib stopped (pid %%p on port !PORT!^)
)
exit /b 0
STOP_CMD

cp "$BIN_DIR/README.md" "$DEST/README.md"
echo "== done: $DEST =="
