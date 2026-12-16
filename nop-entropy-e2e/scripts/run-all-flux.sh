#!/usr/bin/env bash
# Full flux-test e2e regression: for each backend, start it (nop-ib preferred),
# run its specs, then stop it. Serial on purpose (fixed ports / JDWP).
#
# Usage: scripts/run-all-flux.sh
set -uo pipefail

E2E_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
FAILED=0
run_backend() {
  local backend="$1" port="$2"; shift 2
  local specs=("$@")
  echo "== backend $backend (port $port)"
  bash "$E2E_ROOT/scripts/e2e-server.sh" "$backend" start || { FAILED=1; return; }
  # the CLI takes a single --spec per invocation — run specs sequentially
  for s in "${specs[@]}"; do
    PORT=$port BASE_URL="http://127.0.0.1:$port" \
      bash "$E2E_ROOT/scripts/run-flux-test.sh" --spec "tests/e2e/flux/$s.flux-spec.ts" --timeout 300000 || FAILED=1
  done
  bash "$E2E_ROOT/scripts/e2e-server.sh" "$backend" stop || true
}

run_backend auth 8080 debugger-kernel-attach auth-login auth-dept auth-role auth-user auth-resource
run_backend code 8081 symbol-search type-hierarchy
run_backend job 8082 fault-tolerance job-flow
run_backend web 8083 extension-demo
exit $FAILED
