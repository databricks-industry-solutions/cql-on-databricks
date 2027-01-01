#!/usr/bin/env bash
# Run CQL on Databricks locally — its three Apps (SVC-APP-TOPOLOGY, APP-PER-FEATURE):
#   1. CQL Compiler Service  (JVM, :8080)    — translates CQL to ELM/SQL
#   2. agent MCP server      (Python, :3002) — the agent's tools at /mcp
#   3. the Explorer App      (Python, :3000) — serves the web SPA, every module and /api (APP-EXPLORER-HOST)
#   4. Vite dev server       (:5173)         — HMR + proxy to :3000 (dev mode only, --dev flag)
# The evaluator's point App is not started: nothing here calls it (`./gradlew :evaluator:service:run` runs it).
#
# Config: workspace settings from databricks.local.yml, local-run settings from the optional root .env
# (SVC-LOCAL-CONFIG-BUNDLE); auth from ~/.databrickscfg.
# Usage:
#   scripts/run-app.sh          # build SPA, start compiler + backend, open browser
#   scripts/run-app.sh --dev    # Vite HMR on :5173 instead of pre-built SPA
#   scripts/run-app.sh --skip-build  # skip Gradle + npm build (use existing artifacts)
#
# Ctrl-C stops all processes.
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
venv_py="$here/.venv/bin/python"
shell="$here/explorer/web"
compiler="$here/compiler/server"

dev=false; skip_build=false
for arg in "$@"; do case "$arg" in
  --dev) dev=true;;
  --skip-build) skip_build=true;;
esac; done

# Load the local environment once for every process started below (SVC-LOCAL-CONFIG-BUNDLE); the
# backend sees it is loaded and does not validate the bundle again.
. "$here/scripts/lib/local-env.sh"
load_local_env

# ── Cleanup: kill background children on exit ──────────────────────────────
pids=()
cleanup() {
  echo ""
  echo "==> shutting down…"
  # `${pids[@]+...}`: macOS bash 3.2 under `set -u` treats an empty array as unbound, so a failure before the
  # first process starts would end in a second error here.
  for p in ${pids[@]+"${pids[@]}"}; do
    kill "$p" 2>/dev/null && wait "$p" 2>/dev/null || true
  done
}
trap cleanup EXIT INT TERM

# ── 1. Build (unless --skip-build) ─────────────────────────────────────────
if ! $skip_build; then
  echo "==> building Compiler Service (Gradle installDist)…"
  # The one Gradle wrapper is at the repository root. `compiler/server` is a subproject of that build.
  ( cd "$here" && ./gradlew -q :compiler:server:installDist )

  if ! $dev; then
    echo "==> building CQL on Databricks SPA (npm run explorer:build)…"
    ( cd "$here" && npm install --silent && npm run explorer:build )
  fi
fi

# Verify artifacts exist.
compiler_bin="$compiler/build/install/compiler-app/bin/compiler-app"
if [ ! -x "$compiler_bin" ]; then
  echo "ERROR: Compiler not built. Run: ./gradlew :compiler:server:installDist" >&2
  exit 1
fi
if ! $dev && [ ! -f "$shell/dist/index.html" ]; then
  echo "ERROR: SPA not built at $shell/dist. Run: npm run explorer:build" >&2
  exit 1
fi

# APP-EXPLORER-HOST, DEC-SPA-OUTPUT — the Explorer App serves the SPA from one path, spa_dist_dir(): `dist/` inside its
# package. The release build copies the web build there before it builds the Explorer's wheel
# (scripts/release/build.sh). A local run copies it there the same way. `--dev` copies nothing: Vite serves the SPA.
if ! $dev; then
  spa_dist="$("$venv_py" -c 'from cql_databricks_explorer.app import spa_dist_dir; print(spa_dist_dir())')"
  if [ "$(basename "$spa_dist")" != dist ]; then
    echo "ERROR: spa_dist_dir() is $spa_dist, not a dist/ folder; refusing to replace it" >&2
    exit 1
  fi
  rm -rf "$spa_dist"
  cp -R "$shell/dist" "$spa_dist"
  if [ ! -f "$spa_dist/index.html" ]; then
    echo "ERROR: the SPA is not at $spa_dist after the copy" >&2
    exit 1
  fi
fi

# ── 2. Free ports from any stale run ───────────────────────────────────────
for port in 8080 3002 3000; do kill $(lsof -ti tcp:$port) 2>/dev/null || true; done
$dev && kill $(lsof -ti tcp:5173) 2>/dev/null || true

# ── 3. Start Compiler Service (:8080) ──────────────────────────────────────
echo "==> starting Compiler Service on :8080…"
PORT=8080 "$compiler_bin" &
pids+=($!)

# ── 4. Start the agent (:3002) and the Explorer App (:3000) ──────────────────────────
echo "==> starting the agent's MCP server on :3002…"
PORT=3002 "$venv_py" -m cql_databricks.agent.server.app &
pids+=($!)

echo "==> starting the Explorer App on :3000…"
PORT=3000 "$venv_py" -m cql_databricks_explorer &
pids+=($!)

# ── 5. Wait for the backends, then start Vite (--dev) or open browser ──────────
# The backends must be accepting connections BEFORE Vite starts, otherwise the SPA
# loads instantly and its /api calls hit ETIMEDOUT while uvicorn is still booting.
echo "==> waiting for the Explorer App…"
until curl -sf http://127.0.0.1:3000/api/health >/dev/null 2>&1; do sleep 0.5; done

if $dev; then
  echo "==> starting Vite dev server on :5173 (HMR)…"
  ( cd "$shell" && npx vite --host 127.0.0.1 ) &
  pids+=($!)
  url="http://localhost:5173"
else
  url="http://localhost:3000"
fi

echo "==> CQL on Databricks ready at $url (agent MCP at http://127.0.0.1:3002/mcp)"

# Keep the script alive until Ctrl-C.
wait
