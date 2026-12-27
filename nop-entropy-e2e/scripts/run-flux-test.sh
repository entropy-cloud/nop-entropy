#!/usr/bin/env bash
# Run flux-test specs against an already-started backend (scripts/e2e-server.sh).
#
# The flux-test CLI runs STRAIGHT from the nop-flux-test-support JAR resources
# (extracted under src/main/resources/META-INF/resources/test-support). No
# staging/copy:
#   - the in-page driver is the PREBUILT IIFE bundle `flux-test-driver.iife.js`
#     (global flux_test_driver) injected as-is via `--driver-bundle` — zero
#     driver esbuild per run;
#   - specs are still bundled per run (they are TS sources); the CLI resolves
#     its only external npm dep (esbuild) from this e2e workspace's
#     node_modules via its lazy loader.
#
# Usage:
#   scripts/run-flux-test.sh --spec path/to/x.flux-spec.ts [extra flux-test args]
#   scripts/run-flux-test.sh --dir tests/e2e/flux [extra flux-test args]
# Env:
#   BASE_URL           target backend (default http://127.0.0.1:8080)
#   FLUX_TEST_SUPPORT  override test-support dir (default: the JAR resources)
#   FLUX_TEST_ESBUILD  override the esbuild entry (default: resolved from cwd)
set -euo pipefail

E2E_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
BASE_URL="${BASE_URL:-http://127.0.0.1:8080}"
TEST_SUPPORT_DIR="${FLUX_TEST_SUPPORT:-$E2E_ROOT/../nop-frontend-support/nop-flux-test-support/src/main/resources/META-INF/resources/test-support}"
CLI="$TEST_SUPPORT_DIR/flux-test-server/cli.js"
DRIVER_BUNDLE="$TEST_SUPPORT_DIR/flux-test-driver.iife.js"

if [[ ! -f "$CLI" ]]; then
  echo "flux-test CLI missing at $CLI" >&2
  echo "run nop-chaos-next scripts/sync-site.sh first" >&2
  exit 1
fi
if [[ ! -f "$DRIVER_BUNDLE" ]]; then
  echo "prebuilt driver bundle missing at $DRIVER_BUNDLE" >&2
  echo "run nop-chaos-next scripts/pack-flux-extras.mjs + scripts/sync-site.sh first" >&2
  exit 1
fi

SPEC_ARGS=("$@")
# Kernel-wait cap: the runner auto-injects __FLUX_DEVTOOLS__ so kernel pages
# attach fast, but kernel-less pages (e.g. unauthenticated shell) would burn
# the 15s platform default. Cap at 500ms unless overridden.
KERNEL_WAIT="${FLUX_TEST_WAIT_KERNEL_MS:-500}"
if [[ ${#SPEC_ARGS[@]} -eq 0 ]]; then
  SPEC_ARGS=(--wait-for-kernel-ms "$KERNEL_WAIT")
else
  HAS_KERNEL_WAIT=0
  for a in "${SPEC_ARGS[@]}"; do [[ "$a" == "--wait-for-kernel-ms" ]] && HAS_KERNEL_WAIT=1; done
  [[ $HAS_KERNEL_WAIT -eq 0 ]] && SPEC_ARGS=(--wait-for-kernel-ms "$KERNEL_WAIT" "${SPEC_ARGS[@]}")
fi
if [[ ${#SPEC_ARGS[@]} -eq 0 ]]; then
  SPEC_ARGS=(--dir "$E2E_ROOT/tests/e2e/flux")
else
  for i in "${!SPEC_ARGS[@]}"; do
    case "${SPEC_ARGS[$i]}" in
      --spec)
        next=$((i + 1))
        [[ -n "${SPEC_ARGS[$next]:-}" ]] && SPEC_ARGS[$next]="$E2E_ROOT/${SPEC_ARGS[$next]#./}"
        ;;
    esac
  done
fi

# Run from the e2e workspace so the CLI's lazy esbuild loader resolves esbuild
# from this project's node_modules (no symlink / copy into the JAR resources).
cd "$E2E_ROOT"
exec node "$CLI" --driver-bundle "$DRIVER_BUNDLE" --base-url "$BASE_URL" "${SPEC_ARGS[@]}"
