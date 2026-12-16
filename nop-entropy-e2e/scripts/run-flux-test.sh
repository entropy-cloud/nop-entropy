#!/usr/bin/env bash
# Run flux-test specs against an already-started backend (scripts/e2e-server.sh).
# The flux-test CLI ships inside the nop-flux-test-support JAR resources; the
# only external dep is esbuild (see roadmap W2.2: distribution = packaged
# artifact, not an npm registry package).
#
# Usage:
#   scripts/run-flux-test.sh --spec path/to/x.flux-spec.ts [extra flux-test args]
#   scripts/run-flux-test.sh --dir tests/e2e/flux [extra flux-test args]
# Env:
#   BASE_URL   target backend (default http://127.0.0.1:8080)
#   FLUX_TEST  override CLI path
set -euo pipefail

E2E_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
BASE_URL="${BASE_URL:-http://127.0.0.1:8080}"
# stage the whole test-support tree: flux-test-server/cli.js + the sibling
# flux-test-driver/ sources the runner bundles into the injected script
TEST_SUPPORT_SRC="${FLUX_TEST:-$E2E_ROOT/../nop-frontend-support/nop-flux-test-support/src/main/resources/META-INF/resources/test-support}"

if [[ ! -f "$TEST_SUPPORT_SRC/flux-test-server/cli.js" ]]; then
  echo "flux-test CLI missing at $TEST_SUPPORT_SRC/flux-test-server/cli.js" >&2
  echo "run nop-chaos-next scripts/sync-site.sh first" >&2
  exit 1
fi

# The runner resolves the driver as dirname(cli)/../../flux-test-driver —
# upstream layout packages/flux-test-server/dist/cli.js → packages/flux-test-driver.
# Reproduce that depth: stage/ft/pkgs/flux-test-server/cli.js + stage/ft/flux-test-driver.
# The driver must be the TS source tree (src/index.ts) — the JAR ships only the
# compiled copy; sources come from the nop-chaos-next sync chain
# (apps/main/dist/flux-test-driver, the same tree nop-chaos-next's own
# `test:flux` resolves).
STAGE="$E2E_ROOT/_tmp/ft"
NEXT_DIST="${NEXT_DIST:-/Users/abc/app/nop-chaos-next/apps/main/dist}"
DRIVER_SRC="$NEXT_DIST/flux-test-driver"
if [[ ! -f "$STAGE/pkgs/flux-test-server/cli.js" || "$TEST_SUPPORT_SRC/flux-test-server/cli.js" -nt "$STAGE/pkgs/flux-test-server/cli.js" || ! -f "$STAGE/flux-test-driver/src/index.ts" ]]; then
  rm -rf "$STAGE"
  mkdir -p "$STAGE/pkgs"
  cp -R "$TEST_SUPPORT_SRC/flux-test-server" "$STAGE/pkgs/"
  if [[ -f "$DRIVER_SRC/src/index.ts" ]]; then
    cp -R "$DRIVER_SRC" "$STAGE/flux-test-driver"
  else
    echo "warning: $DRIVER_SRC/src/index.ts missing; falling back to compiled JAR driver copy" >&2
    cp -R "$TEST_SUPPORT_SRC/flux-test-driver" "$STAGE/flux-test-driver"
  fi
  ln -sfn "$E2E_ROOT/node_modules" "$STAGE/pkgs/flux-test-server/node_modules"
fi

# Runner resolves the driver relative to cwd — run from the staged dir and
# pass absolute spec paths.
SPEC_ARGS=("$@")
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

cd "$STAGE"
exec node "$STAGE/pkgs/flux-test-server/cli.js" --base-url "$BASE_URL" "${SPEC_ARGS[@]}"
