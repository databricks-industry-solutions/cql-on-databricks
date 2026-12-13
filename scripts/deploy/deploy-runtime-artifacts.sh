#!/usr/bin/env bash
# Populate the runtime UC Volume (SVC-RUNTIME-UDF, SVC-PACKAGING) from the release (DEPLOY-RELEASE-ARTIFACTS): the
# compiler App's three oversized public jars, the runtime function jars and the wheels. Called by
# scripts/deploy/deploy.sh AFTER `bundle deploy` (the volume exists by then) and BEFORE the Apps are started, so the
# compiler App finds its jars in the volume on first boot. The volume comes from the VALIDATED bundle config.
#
# It does NOT register the `cql_*` functions: scripts/deploy/register-uc-udfs.sh does, next (SVC-RUNTIME-UDF-UC).
#
# Prereqs: `databricks auth login` / a profile, and build/release/ (scripts/release/prepare.sh).
# Usage: scripts/deploy/deploy-runtime-artifacts.sh [-t <target>] [-p <profile>]   (default target: default)
set -euo pipefail
here="$(cd "$(dirname "$0")/../.." && pwd)"
svc="$here/compiler/server"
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
# Resolve the volume path from the VARIABLES (uc_catalog/uc_schema/runtime_volume), which `bundle validate`
# fully substitutes. NOT from the volume resource: its schema_name is a chained resource reference
# (needed for create-ordering, SVC-CATALOG-LAYOUT) that validate leaves as a literal ${...}.
volume="$(jqpy "v=d.get('variables') or {};f=lambda k:(v.get(k) or {}).get('value') or '';print('/Volumes/%s/%s/%s'%(f('uc_catalog'),f('uc_schema'),f('runtime_volume')))")"
case "$volume" in *//*|*/) echo "!!! could not resolve the runtime Volume path from the bundle (got $volume)"; exit 1;; esac
echo "==> volume=$volume"

cache="$svc/build/runtime-artifacts"   # under build/ (gitignored); reused across deploys to avoid re-download
mkdir -p "$cache"

# DEPLOY-RELEASE-ARTIFACTS — everything uploaded here comes from build/release/, which scripts/release/prepare.sh made
# and checked. Nothing is built. The Java runtime is not uploaded: the compiler App installs jdk4py (SVC-PACKAGING).
# scripts/deploy/runtime_artifacts.py uploads, the same step the workspace installer runs (DEPLOY-WORKSPACE-INSTALLER).
# The three Maven jars are fetched, pinned by the release's sha256, from CQL_DATABRICKS_MAVEN_URL, else the workspace's
# default Maven repository, else Maven Central (scripts/deploy/maven_jars.py), into "$cache/maven".
release="$here/build/release"
python3 "$here/scripts/release/manifest.py" verify "$release" >/dev/null \
  || { echo "!!! build/release/ is not a checked release; scripts/release/prepare.sh makes it"; exit 1; }
venv_py="$here/.venv/bin/python"
[ -x "$venv_py" ] || { echo "!!! venv absent — run scripts/setup.sh"; exit 1; }
. "$here/scripts/lib/client-wheel-version.sh"
( [ ${#profile_args[@]} -eq 0 ] || export DATABRICKS_CONFIG_PROFILE="${profile_args[1]}"
  "$venv_py" "$here/scripts/deploy/runtime_artifacts.py" --release "$release" --volume "$volume" --cache "$cache" \
    --version "$(client_wheel_version)" )
