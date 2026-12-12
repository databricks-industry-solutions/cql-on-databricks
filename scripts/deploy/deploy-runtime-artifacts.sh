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

up() {  # <local file> <volume-relative path>
  local rel="$2"; local dir; dir="$(dirname "$rel")"
  if [ "$dir" != "." ]; then databricks fs mkdir "dbfs:$volume/$dir" ${profile_args[@]+"${profile_args[@]}"} || return 1; fi
  databricks fs cp "$1" "dbfs:$volume/$rel" --overwrite ${profile_args[@]+"${profile_args[@]}"} || return 1
  echo "    uploaded $rel"
}

# DEPLOY-RELEASE-ARTIFACTS — everything uploaded here comes from build/release/, which scripts/release/prepare.sh made
# and checked. Nothing is built. The Java runtime is not uploaded: the compiler App installs jdk4py (SVC-PACKAGING).
release="$here/build/release"
python3 "$here/scripts/release/manifest.py" verify "$release" >/dev/null \
  || { echo "!!! build/release/ is not a checked release; scripts/release/prepare.sh makes it"; exit 1; }
venv_py="$here/.venv/bin/python"
[ -x "$venv_py" ] || { echo "!!! venv absent — run scripts/setup.sh"; exit 1; }

echo "==> [a] the compiler App's three oversized public jars -> volume maven/ (SVC-PACKAGING)"
# Fetched by the deploy, pinned by the release's sha256, from CQL_DATABRICKS_MAVEN_URL, else the workspace's default
# Maven repository, else Maven Central (scripts/deploy/maven_jars.py). Any failure stops the deploy: an App started
# without them fails at boot.
jars="$( [ ${#profile_args[@]} -eq 0 ] || export DATABRICKS_CONFIG_PROFILE="${profile_args[1]}"
         "$venv_py" "$here/scripts/deploy/maven_jars.py" --release "$release" --dest "$cache/maven" )" || exit 1
for j in $jars; do up "$j" "maven/$(basename "$j")" || { echo "!!! upload failed: maven/$(basename "$j")"; exit 1; }; done

echo "==> [b] the runtime jars -> volume udf/ (the java_dependencies of the cql_* UC functions, SVC-RUNTIME-UDF)"
jar="$(ls "$release"/runtime/cql-databricks-runtime-udf-*.jar 2>/dev/null | head -1)"
rtjar="$(ls "$release"/runtime/cql-databricks-runtime-uc-*.jar 2>/dev/null | head -1)"
[ -n "$jar" ] && [ -n "$rtjar" ] || { echo "!!! the release holds no runtime udf or uc jar"; exit 1; }
base="$(basename "$jar")"; rtbase="$(basename "$rtjar")"
up "$jar" "udf/$base"
up "$rtjar" "udf/$rtbase"

echo "==> [c] the release's wheels -> volume wheels/ (SVC-PACKAGING, SVC-EXAMPLE-NOTEBOOKS)"
. "$here/scripts/lib/client-wheel-version.sh"
client_ver="$(client_wheel_version)"
[ -f "$release/wheels/cql_databricks-$client_ver-py3-none-any.whl" ] \
  || { echo "!!! the release holds no cql_databricks-$client_ver wheel; CQL_CLIENT_WHEEL_VERSION and the release disagree (SVC-WHEEL-VERSION)"; exit 1; }
echo "    pruning stale wheels (the notebooks install by glob, so one build per package)"
for old in $(databricks fs ls "dbfs:$volume/wheels" ${profile_args[@]+"${profile_args[@]}"} 2>/dev/null | grep '\.whl$' || true); do
  if [ ! -f "$release/wheels/$old" ]; then
    echo "    removing wheels/$old"
    databricks fs rm "dbfs:$volume/wheels/$old" ${profile_args[@]+"${profile_args[@]}"} || true
  fi
done
for w in "$release"/wheels/*.whl; do [ -f "$w" ] && up "$w" "wheels/$(basename "$w")"; done

echo "==> done. Volume populated from release $client_ver; $base + $rtbase uploaded to $volume/udf/."
