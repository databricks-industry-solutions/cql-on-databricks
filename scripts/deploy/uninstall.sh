#!/usr/bin/env bash
# Uninstall CQL on Databricks (DEPLOY-UNINSTALL). Prints what it removes and changes nothing, unless --yes.
#
#   scripts/deploy/uninstall.sh [-t <target>] [-p <profile>] [--yes]
#
# Reads the deployment's settings from the bundle, as deploy.sh does, and runs scripts/deploy/uninstall.py.
set -euo pipefail
here="$(cd "$(dirname "$0")/../.." && pwd)"
target="default"; profile_args=(); yes=()
while [[ $# -gt 0 ]]; do case "$1" in
  -t) target="$2"; shift 2;;
  -p) profile_args=(-p "$2"); shift 2;;
  --yes) yes=(--yes); shift;;
  *) echo "!!! unknown argument: $1. Usage: scripts/deploy/uninstall.sh [-t <target>] [-p <profile>] [--yes]" >&2; exit 2;;
esac; done
. "$here/scripts/lib/databricks-profile.sh"
if [ ${#profile_args[@]} -eq 0 ]; then _p="$(config_profile -t "$target")"; [ -z "$_p" ] || profile_args=(-p "$_p"); fi
venv_py="$here/.venv/bin/python"
[ -x "$venv_py" ] || { echo "!!! venv absent — run: scripts/setup.sh"; exit 1; }

cfg="$(cd "$here" && databricks bundle validate -t "$target" ${profile_args[@]+"${profile_args[@]}"} -o json)"
var() { printf '%s' "$cfg" | python3 -c "import sys,json;v=json.load(sys.stdin).get('variables') or {};print((v.get(sys.argv[1]) or {}).get('value') or '')" "$1"; }
# DEPLOY-UNINSTALL — the agent App's name, which tells this deploy's agent connection from another workspace's.
app() { printf '%s' "$cfg" | python3 -c "import sys,json;a=(json.load(sys.stdin).get('resources') or {}).get('apps') or {};print((a.get(sys.argv[1]) or {}).get('name') or '')" "$1"; }

[ ${#profile_args[@]} -eq 0 ] || export DATABRICKS_CONFIG_PROFILE="${profile_args[1]}"
"$venv_py" "$here/scripts/deploy/uninstall.py" --target "$target" --audience "$(var audience)" \
  --catalog "$(var uc_catalog)" --warehouse "$(var warehouse_id)" --skills-schema "$(var agent_skills_schema)" \
  --agent-app "$(app cql_databricks_agent)" --account-profile "$(var agent_account_profile)" \
  --profile "${profile_args[1]:-}" ${yes[@]+"${yes[@]}"}
