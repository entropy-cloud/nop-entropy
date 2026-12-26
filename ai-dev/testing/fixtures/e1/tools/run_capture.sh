#!/usr/bin/env bash
# E-1 case capture runner (plan 2670 WI2 Phase B).
# Usage: run_capture.sh <case-dir> <agent-command...>
# Starts the capture proxy on 127.0.0.1:8094 -> 127.0.0.1:8093, runs the agent
# command, stops the proxy. Fails loud (exit 1) when no wire exchange or no
# successful (non-error) response was captured, so no empty fixture can
# masquerade as success.
set -u
CASE_DIR="$1"; shift
[ "${1:-}" = "--" ] && shift
REPO="$(cd "$(dirname "$0")/../../../../.." && pwd)"
CAP="$REPO/$CASE_DIR"
mkdir -p "$CAP"
PY="${NODE:-node}"
"$PY" "$REPO/ai-dev/testing/fixtures/e1/tools/capture_proxy.mjs" \
  --listen 127.0.0.1:8094 --upstream 8093 --capture-dir "$CAP" &
PROXY_PID=$!
trap 'kill $PROXY_PID 2>/dev/null; wait $PROXY_PID 2>/dev/null' EXIT
for i in $(seq 1 20); do curl -s -o /dev/null http://127.0.0.1:8094/v1/models && break; sleep 0.5; done

echo "[run_capture] agent: $*"
"$@" > "$CAP/agent-stdout.log" 2> "$CAP/agent-stderr.log"
AGENT_RC=$?

kill $PROXY_PID 2>/dev/null; wait $PROXY_PID 2>/dev/null; trap - EXIT

REQS=$(ls "$CAP"/[0-9]*-request.json 2>/dev/null | wc -l | tr -d ' ')
OK=0
for f in "$CAP"/[0-9]*-response.bin; do
  [ -e "$f" ] || continue
  head -c 400 "$f" | grep -q '"error"' || OK=1
done
echo "[run_capture] exchanges=$REQS agent_rc=$AGENT_RC non_error_response=$OK"
if [ "$REQS" -eq 0 ] || [ "$OK" -ne 1 ]; then
  echo "[run_capture] FAIL: no wire exchange or all responses errored" >&2
  exit 1
fi
exit 0
