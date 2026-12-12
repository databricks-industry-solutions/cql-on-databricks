#!/usr/bin/env bash
# Grant each deployed App's SERVICE PRINCIPAL its Unity Catalog access, and revoke what an earlier deploy granted it
# (DEPLOY-APP-GRANTS).
#
# The Apps read every environment as the signed-in user (SEC-OBO, KNOWLEDGE-LAKE-DIRECT), so no App principal holds
# a privilege on an environment. Each Python App's principal does need USE CATALOG on uc_catalog, in both kinds of
# deploy: the Apps platform installs the client wheel from the runtime volume as the App's principal, and the App's
# `uc_securable` volume resource gives READ VOLUME but not USE CATALOG, so without it the App fails "Error installing
# packages". In a shared deploy the Visualizer's principal also writes the run log in visualizer_catalog, so it gets
# USE CATALOG there too (APP-RUN-LOG); its schema grants are the bundle's. The compiler App installs no wheel from the
# volume and reads no data (SVC-STATELESS), so it gets nothing.
#
# An earlier deploy granted USE_SCHEMA and SELECT catalog-wide, which every user's table in the draft schema would
# inherit. This revokes them.
#
# Idempotent. Runs AFTER the bundle deploy (the Apps and their service principals must exist).
#
# Usage: scripts/deploy/grant-app-access.sh [-t <target>] [-p <profile>]
set -euo pipefail
here="$(cd "$(dirname "$0")/../.." && pwd)"
# DATABRICKS_BUNDLE_TARGET is exported by `databricks bundle run`, which is how this runs as part of the
# bundle (see `scripts:` in databricks.yml); -t overrides it for a direct call from deploy.sh.
target="${DATABRICKS_BUNDLE_TARGET:-default}"; profile_args=()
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

catalog="$(jqpy "v=d.get('variables') or {};print((v.get('uc_catalog') or {}).get('value') or '')")"
visualizer_catalog="$(jqpy "v=d.get('variables') or {};print((v.get('visualizer_catalog') or {}).get('value') or '')")"
audience="$(jqpy "v=d.get('variables') or {};print((v.get('audience') or {}).get('value') or '')")"
# APP-PER-FEATURE — two Python Apps. The compiler App is a JVM host that touches no data (SVC-STATELESS,
# EXEC-SQL-BACKEND), so it gets no catalog privileges.
app_name() { jqpy "a=(d.get('resources') or {}).get('apps') or {};x=a.get('$1') or {};print(x.get('name') or '')"; }
visualizer_app="$(app_name cql_databricks_visualizer)"
agent_app="$(app_name cql_databricks_agent)"
[ -n "$catalog" ] || { echo "!!! could not resolve uc_catalog from the bundle"; exit 1; }
case "$audience" in sandbox|shared) ;; *) echo "!!! audience must be sandbox or shared; got '$audience'"; exit 1;; esac
for v in visualizer_app agent_app; do
  [ -n "${!v}" ] || { echo "!!! could not resolve the ${v%_app} App from the bundle"; exit 1; }
done
echo "==> catalog=$catalog audience=$audience apps=$visualizer_app $agent_app"

# change <securable> <full name> <principal> <add|remove> <privileges JSON> — FATAL on failure (no `|| true`): a
# silently skipped grant produces an App that deploys "successfully" and then fails on its first write.
change() {
  if ! databricks grants update "$1" "$2" ${profile_args[@]+"${profile_args[@]}"} \
         --json "{\"changes\":[{\"principal\":\"$3\",\"$4\":$5}]}" >/dev/null; then
    echo "!!! could not $4 $5 on $1 '$2' for $3. Granting requires OWNERSHIP of the catalog (or MANAGE)"
    echo "!!! — check with: databricks catalogs get ${2%%.*} -o json | grep owner"
    exit 1
  fi
  echo "    UC: $4 $5 on $1 $2"
}

principal_of() {
  databricks apps get "$1" ${profile_args[@]+"${profile_args[@]}"} -o json \
    | python3 -c "import sys,json;print(json.load(sys.stdin).get('service_principal_client_id') or '')"
}

for app in "$visualizer_app" "$agent_app"; do
  sp="$(principal_of "$app")"
  if [ -z "$sp" ]; then echo "!!! $app has no service principal yet; deploy it first"; exit 1; fi
  echo "==> $app -> service principal $sp"
  # DEPLOY-APP-GRANTS — the Apps platform installs the client wheel from the runtime volume as this principal.
  change CATALOG "$catalog" "$sp" add '["USE_CATALOG"]'
  if [ "$audience" = "shared" ] && [ "$app" = "$visualizer_app" ] && [ "$visualizer_catalog" != "$catalog" ]; then
    # APP-RUN-LOG — the Visualizer writes the run log in visualizer_catalog.
    change CATALOG "$visualizer_catalog" "$sp" add '["USE_CATALOG"]'
  fi
  change CATALOG "$catalog" "$sp" remove '["USE_SCHEMA","SELECT"]'
done

echo "==> done. App service principals hold USE CATALOG and nothing that reaches data."
