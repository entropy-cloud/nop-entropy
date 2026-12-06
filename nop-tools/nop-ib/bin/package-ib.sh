#!/usr/bin/env bash
# package-ib.sh — build nop-ib and install a self-contained distribution to
# ~/nop-ib (owner directive 2026-11-17).
#
# Layout produced:
#   ~/nop-ib/nop-ib.jar        the self-contained CLI/service jar (shaded)
#   ~/nop-ib/bin/ib            client CLI wrapper (any project, any cwd)
#   ~/nop-ib/bin/start.sh      start the HTTP service
#   ~/nop-ib/bin/stop.sh       stop the HTTP service
#   ~/nop-ib/README.md         usage guide
#
# Usage: nop-tools/nop-ib/bin/package-ib.sh [target-dir]   (default ~/nop-ib)
set -euo pipefail
BIN_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MOD_DIR="$(cd "$BIN_DIR/.." && pwd)"
ROOT="$(cd "$MOD_DIR/../.." && pwd)"
DEST="${1:-$HOME/nop-ib}"

echo "== building nop-tools/nop-ib (skip tests) =="
(cd "$ROOT" && ./mvnw -q -pl nop-tools/nop-ib -am -DskipTests package)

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

if [ -f "$PIDFILE" ] && kill -0 "$(cat "$PIDFILE")" 2>/dev/null; then
    echo "nop-ib already running (pid $(cat "$PIDFILE"))"
    curl -sf "http://127.0.0.1:$PORT/v1/health" && echo
    exit 0
fi
if (( ${#JAVA_EXTRA[@]} > 0 )); then
    nohup java -Xmx4g "${JAVA_EXTRA[@]}" -cp "$DIST/nop-ib.jar" \
        io.nop.ib.NopIbMain serve --http --port "$PORT" \
        >> "$LOG" 2>&1 &
else
    nohup java -Xmx4g -cp "$DIST/nop-ib.jar" \
        io.nop.ib.NopIbMain serve --http --port "$PORT" \
        >> "$LOG" 2>&1 &
fi
echo $! > "$PIDFILE"
for i in $(seq 1 30); do
    if curl -sf "http://127.0.0.1:$PORT/v1/health" > /dev/null 2>&1; then
        echo "nop-ib started (pid $(cat "$PIDFILE"), port $PORT, log $LOG)"
        curl -s "http://127.0.0.1:$PORT/v1/health"; echo
        exit 0
    fi
    sleep 0.5
done
echo "nop-ib failed to become healthy — see $LOG" >&2
exit 1
STARTER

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
# Why this exists: callers must go through the HTTP service (queueing +
# concurrency governance + Maven fallback), never the raw `ib` CLI.
# This wrapper keeps that guarantee while giving a CLI-shaped UX:
#
#   ib-run check --paths src/Foo.java --json
#   ib-run compile --paths nop-auth/...          # from any cwd inside the repo
#   ib-run --dir /path/to/repo test --plans X    # explicit project dir
#   ib-run model refresh
#   ib-run status
#   ib-run wait <jobId>                          # re-attach to a running job
#
# It infers projectDir from the enclosing git root, POSTs /v1/run, prints
# periodic progress (job id + phase + runMs), and propagates the build exit
# code. If the client-side wait times out the SERVER job keeps running —
# re-attach with `ib-run wait <jobId>` (the timeout message prints both).
set -euo pipefail

PORT="${IB_PORT:-8188}"
BASE="http://127.0.0.1:$PORT"

DIR_OVERRIDE=""
if [[ "${1:-}" == "--dir" ]]; then
  DIR_OVERRIDE="${2:?--dir requires a path}"
  shift 2
fi

if [[ $# -lt 1 ]]; then
  echo "usage: ib-run [--dir <projectDir>] <cmd> [args...]" >&2
  echo "  cmd: status|plan|compile|test|check|model|clean|mvn|classpath|wait <jobId>" >&2
  exit 3
fi

CMD="$1"; shift

# --quiet is an ib-run flag (suppress the stderr progress channel), never a
# build arg — strip it from the forwarded argument list
QUIET=0
FILTERED=()
for a in "$@"; do
  if [[ "$a" == "--quiet" ]]; then QUIET=1; else FILTERED+=("$a"); fi
done
# bash 3.2 (macOS) + set -u: expanding an EMPTY array as "${a[@]}" raises
# 'unbound variable' — guard the zero-arg case explicitly.
if (( ${#FILTERED[@]} > 0 )); then
  ARGS=("${FILTERED[@]}")
else
  ARGS=()
fi

if [[ -n "$DIR_OVERRIDE" ]]; then
  PROJECT_DIR="$(cd "$DIR_OVERRIDE" && pwd)"
else
  PROJECT_DIR="$(git rev-parse --show-toplevel 2>/dev/null || pwd)"
fi

# health check with start hint
if ! curl -sf "$BASE/v1/health" >/dev/null 2>&1; then
  echo "nop-ib service not reachable at $BASE — run: $(dirname "${BASH_SOURCE[0]}")/start.sh" >&2
  exit 75
fi

# IB-FIX-9 (2026-12-06): `ib-run wait <jobId>` re-attaches to a job that is
# already known to the server — the caller of a timed-out `ib-run test` (or
# any detached submit) resumes waiting WITHOUT resubmitting the build.
ATTACH_JID=""
if [[ "$CMD" == "wait" ]]; then
  ATTACH_JID="${ARGS[0]:-}"
  if [[ -z "$ATTACH_JID" ]]; then
    echo "usage: ib-run wait <jobId>   (job id is printed by timed-out runs and submit responses)" >&2
    exit 3
  fi
fi

WANT_JSON=0
if (( ${#ARGS[@]} > 0 )); then
  for a in "${ARGS[@]}"; do
    if [[ "$a" == "--json" ]]; then WANT_JSON=1; break; fi
  done
fi

RESP_FILE="$(mktemp "${TMPDIR:-/tmp}/ib-run-resp.XXXXXX")"
trap 'rm -f "$RESP_FILE"' EXIT

if [[ -z "$ATTACH_JID" ]]; then
  if (( ${#ARGS[@]} > 0 )); then
    PAYLOAD="$(CMD="$CMD" PROJECT_DIR="$PROJECT_DIR" python3 - "${ARGS[@]}" <<'PY'
import json, os, sys
print(json.dumps({
    "projectDir": os.environ["PROJECT_DIR"],
    "cmd": os.environ["CMD"],
    "args": sys.argv[1:],
    "wait": False,
}))
PY
)"
  else
    PAYLOAD="$(CMD="$CMD" PROJECT_DIR="$PROJECT_DIR" python3 - <<'PY'
import json, os
print(json.dumps({
    "projectDir": os.environ["PROJECT_DIR"],
    "cmd": os.environ["CMD"],
    "args": [],
    "wait": False,
}))
PY
)"
  fi

  HTTP="$(curl -s -X POST "$BASE/v1/run" -d "$PAYLOAD" -w "\n%{http_code}")"
  CODE="$(printf '%s' "$HTTP" | tail -1)"
  RESP="$(printf '%s' "$HTTP" | sed '$d')"

  # 2026-11-26 defect (E2BIG #1): the submit response can embed a full job
  # snapshot (coalesce/replay carries the payload — up to megabytes of mvn
  # output). Passing it as an ENV assignment overflows exec the same way argv
  # does (env+argv share ~1MB) — the poll loop never started and the client
  # reported "Argument list too long" while the server-side job ran fine.
  # Hand the submit response over via a temp file.
  printf '%s' "$RESP" > "$RESP_FILE"
fi

# Submit is async; we poll so a queued agent gets explicit progress on stderr
# ("queued: N ahead — waiting") instead of a silent blocking curl. --quiet
# suppresses the progress channel (result summary still prints).
FINAL="$(QUIET=$QUIET WANT_JSON=$WANT_JSON BASE="$BASE" CODE="${CODE:-0}" \
  RESP_FILE="$RESP_FILE" ATTACH_JID="$ATTACH_JID" python3 - <<'PY'
import json, os, subprocess, sys, time

def say(msg):
    if os.environ.get("QUIET") != "1":
        print(msg, file=sys.stderr)

base = os.environ["BASE"]
attach_jid = os.environ.get("ATTACH_JID") or ""
if attach_jid:
    jid = attach_jid
    say(f"re-attaching to job {jid} (no resubmit — the server-side job keeps running)")
else:
    with open(os.environ["RESP_FILE"], encoding="utf-8") as _f:
        _resp_text = _f.read()
    try:
        d = json.loads(_resp_text)
    except Exception:
        print(_resp_text, file=sys.stderr)
        sys.exit(3)
    if str(d.get("error") or ""):
        print(f"error ({os.environ['CODE']}): {d['error']}", file=sys.stderr)
        sys.exit(3)
    job = d.get("job") or d
    jid = job.get("id") or d.get("id")
    if not jid:
        print(f"error: no job id in response: {d}", file=sys.stderr)
        sys.exit(3)

last_state = None
last_ahead = -1
last_line = ""
last_queued_print = 0.0
last_running_print = 0.0

# Bounded wait: an unknown state or a permanently failing poll must never spin
# forever (default 30 min; IB_RUN_TIMEOUT overrides, in seconds).
deadline = time.monotonic() + float(os.environ.get("IB_RUN_TIMEOUT", "1800"))
last_error_print = 0.0
while True:
    if time.monotonic() > deadline:
        # IB-FIX-9 (2026-12-06): the client giving up must not dead-end the
        # caller — the SERVER job keeps running, so print the re-attach hint.
        print(f"error: timed out waiting for job {jid} "
              f"(IB_RUN_TIMEOUT={os.environ.get('IB_RUN_TIMEOUT', '1800')}s) "
              f"— the server-side job KEEPS RUNNING", file=sys.stderr)
        print(f"hint: re-attach with: ib-run wait {jid}", file=sys.stderr)
        print(f"hint: or poll: GET {base}/v1/job/{jid}?waitMs=60000 "
              f"(cancel: DELETE {base}/v1/job/{jid})", file=sys.stderr)
        sys.exit(75)
    try:
        r = subprocess.run(
            ["curl", "-s", f"{base}/v1/job/{jid}?waitMs=0"],
            capture_output=True, timeout=15)
        # curl bytes are UTF-8 (Chinese build logs); text=True would decode with
        # the Windows ANSI codepage (cp1252) and raise UnicodeDecodeError, which
        # used to land in the silent retry below and poll forever on a done job.
        out = r.stdout.decode("utf-8", errors="replace")
        d = json.loads(out)
    except Exception as e:
        now = time.time()
        if now - last_error_print >= 10:
            say(f"poll failed ({type(e).__name__}: {e}); retrying — job {jid}")
            last_error_print = now
        time.sleep(2)
        continue
    state = d.get("state") or ""
    if state == "queued":
        ahead = d.get("queueAhead", 0)
        ahead_ids = d.get("queueAheadIds") or []
        running = d.get("runningJobId") or "-"
        wait_ms = d.get("queueWaitMs", 0)
        now = time.time()
        line = (f"queued: {ahead} job(s) ahead (running: {running}) — waiting, "
                f"{wait_ms/1000:.0f}s so far | log: {d.get('logPath') or '-'} "
                f"(poll GET {base}/v1/job/{jid}?waitMs=0)")
        if state != last_state or ahead != last_ahead or now - last_queued_print >= 10:
            say(line)
            last_queued_print = now
        last_state, last_ahead = state, ahead
    elif state == "running":
        prog = d.get("progress") or {}
        phase = prog.get("phase") or prog.get("cmd") or "executing"
        run_ms = d.get("runMs", 0)
        line = f"running: {phase} ({run_ms/1000:.0f}s) | log: {d.get('logPath') or '-'}"
        now = time.time()
        # IB-FIX-9: throttle to one line per 10s — runMs changes every poll, so
        # printing on every change spammed stderr every 2s without adding facts.
        if state != last_state or line != last_line or now - last_running_print >= 10:
            say(line)
            last_running_print = now
        last_state, last_line = state, line
    elif state in ("done", "failed", "cancelled"):
        # always emit the terminal snapshot on stdout — the caller (bash) needs
        # it for the summary and the --json echo; printing nothing here made
        # FINAL empty and crashed the summary block for non--json runs
        print(json.dumps(d))
        sys.exit(0)
    # else: unknown state — keep polling
    time.sleep(2)

PY
)" || RC=$?
RC=${RC:-0}
if [[ "$RC" == "75" ]]; then
  # IB-FIX-9: timed out but the job survives server-side — surface the id and
  # the re-attach path as the command's last words, then exit 75.
  exit 75
fi

CODE=0
RESP="$FINAL"

# 2026-11-26 defect (E2BIG #2): the terminal snapshot embeds the full job
# payload — same argv-overflow hazard as the submit response above; FINAL
# travels via the same temp file.
# write the terminal snapshot back over the submit response — the second
# parser must see FINAL, not the submit response (this mix-up made the client
# report 'state=running/queued exit=1' for jobs that had finished fine).
printf '%s' "$FINAL" > "$RESP_FILE"
WANT_JSON="$WANT_JSON" python3 - "$RESP_FILE" "$CODE" <<'PY'
import json, os, sys
with open(sys.argv[1], encoding="utf-8") as f:
    raw = f.read()
d = json.loads(raw)
if str(d.get("error") or ""):
    print(f"error ({sys.argv[2]}): {d['error']}", file=sys.stderr)
    sys.exit(3)
# stdout contract: with --json the terminal job snapshot (payload included);
# summary lines always go to stderr so stdout stays machine-parseable
if os.environ.get("WANT_JSON") == "1":
    sys.stdout.write(raw)
    if not raw.endswith("\n"):
        sys.stdout.write("\n")
job = d.get("job") or d
state = d.get("state") or job.get("state") or ""
exit_code = d.get("exit")
if exit_code is None:
    exit_code = job.get("exit")
if exit_code is None or exit_code == "":
    # cancelled/failed jobs may report no exit at top level — never print a
    # bare "exit=" and never exit 0 on a non-done state
    exit_code = 0 if state == "done" else 1
fb = d.get("fallback") or {}
print(f"exit={exit_code} state={state or '-'} fallback={fb.get('reason') or '-'}", file=sys.stderr)
print(f"log: {job.get('logPath') or '-'}", file=sys.stderr)
for key in ("stderr", "logTail", "error"):
    v = job.get(key) or d.get(key)
    if v:
        print(f"--- {key} ---", file=sys.stderr)
        print(v if isinstance(v, str) else json.dumps(v, ensure_ascii=False), file=sys.stderr)
        break
sys.exit(int(exit_code) if str(exit_code).lstrip('-').isdigit() else 1)
PY
exit "$?"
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

cp "$BIN_DIR/README.md" "$DEST/README.md"
echo "== done: $DEST =="
