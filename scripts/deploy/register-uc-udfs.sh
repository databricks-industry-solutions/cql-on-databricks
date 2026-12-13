#!/usr/bin/env bash
# SVC-RUNTIME-UDF-UC + SVC-CATALOG-LAYOUT: register the engine's opaque `cql_*` catalog as PERSISTENT Unity
# Catalog Scala UDFs in <uc_catalog>.<uc_schema> (e.g. <uc_catalog>.runtime). The `CREATE OR REPLACE FUNCTION …
# LANGUAGE SCALA` DDL comes from the release (`runtime/uc-ddl.json`, written by scripts/release/build.sh from the engine
# manifest, EXEC-UC-MANIFEST), so the deploy builds nothing (DEPLOY-RELEASE-ARTIFACTS).
# scripts/deploy/register_uc_udfs.py fills it in and runs it in one SQL session on a SERVERLESS SQL warehouse
# (`warehouse_session`, RUN-CLIENT-WAREHOUSE-CONNECTOR), the same step the workspace installer runs
# (DEPLOY-WORKSPACE-INSTALLER). Once created, the functions resolve on EVERY compute type incl. serverless. Idempotent
# (CREATE OR REPLACE).
#
# Called by scripts/deploy/deploy.sh AFTER deploy-runtime-artifacts.sh (the jar must already be in the volume —
# java_dependencies points at it) and after `bundle deploy` (the runtime schema must exist). Safe to run
# standalone to re-register. Needs `warehouse_id` set in the bundle (var or target); empty => skip.
# Usage: scripts/deploy/register-uc-udfs.sh [-t <target>] [-p <profile>]   (default target: default)
set -euo pipefail
here="$(cd "$(dirname "$0")/../.." && pwd)"
target="default"; profile_args=()
while getopts "t:p:" o; do case "$o" in
  t) target="$OPTARG";;
  p) profile_args=(-p "$OPTARG");;
esac; done
# No -p: the profile databricks.local.yml names (SVC-DEPLOY-ENV-LOCAL), so the plain CLI calls below
# reach the same workspace the bundle does.
. "$here/scripts/lib/databricks-profile.sh"
if [ ${#profile_args[@]} -eq 0 ]; then _p="$(config_profile -t "$target")"; [ -z "$_p" ] || profile_args=(-p "$_p"); fi

cfg="$(cd "$here" && databricks bundle validate -t "$target" ${profile_args[@]+"${profile_args[@]}"} -o json)"
jqpy() { printf '%s' "$cfg" | python3 -c "import sys,json;d=json.load(sys.stdin);$1"; }
v() { jqpy "print((d.get('variables') or {}).get('$1',{}).get('value') or '')"; }
catalog="$(v uc_catalog)"; schema="$(v uc_schema)"; warehouse="$(v warehouse_id)"
[ -n "$catalog" ] || { echo "!!! uc_catalog is empty. Set it in databricks.local.yml (SVC-CATALOG-LAYOUT)."; exit 1; }
if [ -z "$warehouse" ]; then
  echo "==> warehouse_id unset for target=$target — SKIPPING UC UDF registration (SVC-RUNTIME-UDF-UC)."
  echo "    Set it (databricks.yml var or a target override) to register cql_* on serverless; the classic %scala path still works."
  exit 0
fi
venv_py="$here/.venv/bin/python"
[ -x "$venv_py" ] || { echo "!!! $venv_py is missing — run scripts/setup.sh"; exit 1; }
echo "==> register cql_* UC Scala UDFs in $catalog.$schema (warehouse=$warehouse)"
( [ ${#profile_args[@]} -eq 0 ] || export DATABRICKS_CONFIG_PROFILE="${profile_args[1]}"
  "$venv_py" "$here/scripts/deploy/register_uc_udfs.py" --release "$here/build/release" --catalog "$catalog" \
    --schema "$schema" --volume "/Volumes/$catalog/$schema/$(v runtime_volume)" --warehouse "$warehouse" )
