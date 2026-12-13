#!/usr/bin/env bash
# Bootstrap the local dev environment — one-time setup for a fresh workstation (SVC-APP-TOPOLOGY).
# Creates the CQL on Databricks app Python venv (databricks-connect + FastAPI + dev deps) and installs the SPA's
# npm dependencies. Re-run any time to rebuild from scratch (e.g. after a repo rename or Python upgrade).
#
#   scripts/setup.sh          # create venv + npm install
#
# After this, `scripts/run-app.sh --dev` and `scripts/test.sh` both work.
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
venv="$here/.venv"
venv_py="$venv/bin/python"

# ONE venv at the repository root (CI uses the same path), holding every Python component editable.
echo "==> venv ($venv) over python3.12 + editable client, common, ui server[dev], visualizer server[dev], agent (service, skills, server), shipped sources"
python3.12 -m venv "$venv"
"$venv_py" -m pip install -q --upgrade pip
# databricks-connect: the Spark sessions of the examples smoke and the shipped sources (SVC-RUN-DBCONNECT).
"$venv_py" -m pip install -e "$here/compiler/client" -e "$here/common[test]" -e "$here/ui/server[dev]" -e "$here/visualizer/server[dev]" \
  -e "$here/agent/service[test]" -e "$here/agent/skills" -e "$here/agent/server[test]" \
  -e "$here/scripts/deploy/shipped_sources[dev]" "databricks-connect~=17.3"

echo "==> npm install (every npm workspace: the UI App's shell, its kit and each UI, APP-UI-HOST)"
( cd "$here" && npm install --no-audit --no-fund )

echo "==> setup done — now: scripts/run-app.sh --dev   (or scripts/test.sh)"
