#!/usr/bin/env bash
# Stage every App's payload (SVC-APP-TOPOLOGY, APP-PER-FEATURE, SVC-PACKAGING) for the bundle and the workspace installer.
#
# An App's payload is its two descriptors, app.yaml and requirements.txt, at the ROOT (where a Databricks App expects
# them). Its code is the release's wheels, which requirements.txt installs from the runtime UC Volume:
#   compiler   compiler/server/build/app  — cql_databricks_compiler_app: the launcher and every jar (SVC-COMPILE-ENDPOINT)
#   explorer   explorer/server/build/app  — cql_databricks_explorer with the web SPA, common and the client (APP-EXPLORER-HOST)
#   agent      agent/server/build/app     — cql_databricks.agent's service, server and skills, common and the client
# So the payloads are a few small files, and the deploy uploads the code once, to the Volume, as wheels.
#
# This script fills each descriptor's placeholders: the runtime Volume's path and the release's version in
# requirements.txt, and the catalog, warehouse and the rest in app.yaml. Re-run before each deploy (deploy.sh does).
#
# ONE script for every App so the placeholder substitution below runs over every descriptor in one pass:
# separate copies of it would drift, and the failure mode is an App that starts with an unsubstituted value.
set -euo pipefail
here="$(cd "$(dirname "$0")/../.." && pwd)"
out_compiler="$here/compiler/server/build/app"
out_explorer="$here/explorer/server/build/app"
out_agent="$here/agent/server/build/app"

# DEPLOY-RELEASE-ARTIFACTS — the wheels these descriptors name are the release's; nothing is built here.
release="$here/build/release"
python3 "$here/scripts/release/manifest.py" verify "$release" >/dev/null \
  || { echo "!!! build/release/ is not a checked release; scripts/release/prepare.sh makes it"; exit 1; }

# stage <out> <deploy dir> — the App's app.yaml and requirements.txt, nothing else.
stage() {
  rm -rf "$1"; mkdir -p "$1"
  cp "$2/app.yaml" "$2/requirements.txt" "$1/"
}
stage "$out_compiler" "$here/compiler/server/deploy"
stage "$out_explorer" "$here/explorer/server/deploy"
stage "$out_agent" "$here/agent/server/deploy"

# A copy with no git history, as the workspace installer stages (DEPLOY-WORKSPACE-INSTALLER), sets it to the release.
if [ -z "${CQL_APP_VERSION:-}" ]; then
  CQL_APP_VERSION="$(git -C "$here" rev-parse --short=12 HEAD 2>/dev/null || true)"
  if [ -n "$CQL_APP_VERSION" ] && [ -n "$(git -C "$here" status --porcelain 2>/dev/null)" ]; then
    CQL_APP_VERSION="$CQL_APP_VERSION-dirty"
  fi
fi
export CQL_APP_VERSION
# SVC-COMPILER-IDENTITY, PIPE-BARRIER-HASH — the compiler identity CQL on Databricks keys its materialization cache on:
# the release's, a tag's version or the commit a source build came from. Stable for the life of a deployment: an App
# restart must not invalidate result tables, and a new deploy must.
CQL_COMPILER_VERSION="$(python3 "$here/scripts/release/manifest.py" get "$release" compiler_version)"
export CQL_COMPILER_VERSION

# Substitute placeholder env vars into the STAGED app.yaml. deploy.sh exports
# BUNDLE_VAR_* before calling
# this script; a var it leaves unset has its env entry DROPPED from the staged descriptor
# (PIPE-DEPLOY-NO-PLACEHOLDER-ENV) so config.py's own fallback chain is what applies.
for y in "$out_compiler/app.yaml" "$out_explorer/app.yaml" "$out_agent/app.yaml"; do
python3 -c '
import os, re, sys
p = sys.argv[1]
s = open(p).read()
# Catalog + warehouse — sourced from BUNDLE_VAR_* exports.
mapping = {
    "__UC_CATALOG__": os.environ.get("BUNDLE_VAR_uc_catalog", ""),
    # DEPLOY-SANDBOX — the deploy kind, sandbox or shared: the Apps of a shared deploy refuse ungoverned environment
    # tags, and the Explorer of a sandbox says it has no run log.
    "__CQL_DATABRICKS_DEPLOYMENT__": os.environ.get("BUNDLE_VAR_audience", ""),
    # APP-RUN-LOG — the catalog of the shared `explorer` schema, and the build the log records.
    "__CQL_EXPLORER_CATALOG__": os.environ.get("BUNDLE_VAR_explorer_catalog", ""),
    "__CQL_APP_VERSION__": os.environ.get("CQL_APP_VERSION", ""),
    "__CQL_COMPILER_VERSION__": os.environ.get("CQL_COMPILER_VERSION", ""),
    "__WAREHOUSE_ID__": os.environ.get("BUNDLE_VAR_warehouse_id", ""),
    # APP-GENIE-PANEL, DEPLOY-WITHOUT-ADMIN — whether the Genie panel of the Explorer is set up: true or false.
    "__CQL_GENIE_PANEL__": os.environ.get("BUNDLE_VAR_genie_panel", ""),
}
for placeholder, val in mapping.items():
    if val and val != placeholder:
        s = s.replace(placeholder, val)
# PIPE-DEPLOY-NO-PLACEHOLDER-ENV — drop every env entry whose value is STILL a placeholder. An
# unsubstituted placeholder means the deploy had no value for that var, and the descriptor must then
# say nothing about it: shipping `value: "__UC_CATALOG__"` sets the var to that literal
# string, which is truthy, so config.py never reaches its fallback and the app queries a catalog
# named __uc_catalog__. Absent is the only encoding of "not configured" the app can read.
name_re = re.compile("^  - name: \"[A-Z_0-9]+\"$")
placeholder_re = re.compile("^    value: \"__[A-Z_0-9]+__\"$")
lines, kept, dropped, i = s.split("\n"), [], [], 0
while i < len(lines):
    if name_re.match(lines[i]) and i + 1 < len(lines) and placeholder_re.match(lines[i + 1]):
        dropped.append(lines[i].split("\"")[1])
        i += 2
        continue
    kept.append(lines[i])
    i += 1
# The remover above is deliberately STRICT (it matches the exact two-line shape the descriptors use)
# and this guard is deliberately LOOSE, because the dangerous outcome is a placeholder the remover
# did not recognize — different indentation, single quotes, a lowercase name — sailing through and
# being deployed as a literal env value, which is the very defect this rule exists to prevent. A
# silent non-match is not allowed to look like success, so an unrecognized survivor kills the stage.
# Only `value:` lines are examined: the descriptors DISCUSS placeholders in their comments.
value_line = re.compile("^\\s*value\\s*:")
token = re.compile("__[A-Za-z_0-9]+__")
leftover = [l for l in kept if value_line.match(l) and token.search(l)]
if leftover:
    sys.stderr.write("!!! " + p + " still holds unsubstituted placeholders after staging:\n")
    for l in leftover:
        sys.stderr.write("!!!   " + l.strip() + "\n")
    sys.stderr.write("!!! Deploying these would set the env vars to those literal strings, and\n")
    sys.stderr.write("!!! config.py would read them as configured values (PIPE-DEPLOY-NO-PLACEHOLDER-ENV).\n")
    sys.stderr.write("!!! Match the entry shape used by the other env vars in the deploy/app.yaml files.\n")
    sys.exit(1)
open(p, "w").write("\n".join(kept))
if dropped:
    print("==> " + p + ": dropped unconfigured env vars " + ", ".join(dropped) + " (config.py defaults apply)")
' "$y"
done
echo "==> app.yaml catalog vars: UC_CATALOG=${BUNDLE_VAR_uc_catalog:-<dropped>} WAREHOUSE_ID=${BUNDLE_VAR_warehouse_id:-<dropped>}"

# SVC-PACKAGING — bake the runtime Volume path into the staged requirements.txt, so pip installs the App's
# wheels from UC. A Databricks App cannot install them any other way: the packages are not on
# PyPI, and requirements.txt supports neither relative paths nor env-var references — the full /Volumes
# path has to be literal. deploy.sh exports CQL_DATABRICKS_ARTIFACT_VOLUME.
# FATAL when unset: unlike app.yaml's placeholders, which degrade to config.py defaults, an unsubstituted
# wheel path makes pip fail and the App never starts — so a payload that carries one must not be staged.
vol="${CQL_DATABRICKS_ARTIFACT_VOLUME:-}"
if [ -z "$vol" ] || [ "$vol" = "__CQL_DATABRICKS_ARTIFACT_VOLUME__" ]; then
  echo "!!! CQL_DATABRICKS_ARTIFACT_VOLUME is unset — requirements.txt would keep the __CQL_DATABRICKS_ARTIFACT_VOLUME__"
  echo "!!! placeholder and the App's pip install would fail. Run scripts/deploy/deploy.sh (which exports it)"
  echo "!!! or set CQL_DATABRICKS_ARTIFACT_VOLUME=/Volumes/<catalog>/<schema>/<volume> before staging."
  exit 1
fi
# SVC-WHEEL-VERSION — every wheel of the release carries the release's version, which is part of each wheel filename.
release_version="$(python3 "$here/scripts/release/manifest.py" get "$release" version)"
# EVERY payload: each one installs its wheels, and a placeholder left in any of them fails its pip.
for r in "$out_compiler/requirements.txt" "$out_explorer/requirements.txt" "$out_agent/requirements.txt"; do
  CQL_DATABRICKS_ARTIFACT_VOLUME="$vol" CQL_RELEASE_VERSION="$release_version" python3 -c 'import os,sys;p=sys.argv[1];s=open(p).read()
for k in ("CQL_DATABRICKS_ARTIFACT_VOLUME","CQL_RELEASE_VERSION"): s=s.replace("__%s__"%k,os.environ[k])
open(p,"w").write(s)' "$r"
  # GUARD, same shape as the app.yaml one (PIPE-DEPLOY-NO-PLACEHOLDER-ENV): a placeholder that survives
  # substitution is not a degraded default here, it is an App that never starts. Check the requirement
  # LINES only — the comments above them name the placeholders on purpose.
  if grep -v '^[[:space:]]*#' "$r" | grep -q '__[A-Z_]*__'; then
    echo "!!! $r still holds an unsubstituted placeholder — pip would fail and the App would never bind"
    grep -v '^[[:space:]]*#' "$r" | grep '__[A-Z_]*__'
    exit 1
  fi
done
echo "==> requirements.txt CQL_DATABRICKS_ARTIFACT_VOLUME=$vol (the release's wheels at $release_version)"

for o in "$out_compiler" "$out_explorer" "$out_agent"; do
  echo "==> staged OK ($(du -sh "$o" | cut -f1)): $o"
done
