#!/usr/bin/env bash
# SPEC-NARRATIVE-CHECK: compile a folder of CQL and hold its narrative tags to the notation and the rules.
#
#   explorer/scripts/check-narratives.sh                 # examples/measures
#   explorer/scripts/check-narratives.sh path/to/cql     # any folder of .cql files
#
# Translates with the compiler's own CqlToElmCli from the installed Compiler Service
# (`./gradlew :compiler:server:installDist`), then runs `cql_databricks_explorer.specification.explain.narrative_check`.
# Exits non-zero when there is any finding.
set -euo pipefail
here="$(cd "$(dirname "$0")/../.." && pwd)"
cql="${1:-$here/examples/measures}"
lib="$here/compiler/server/build/install/compiler-app/lib"
[ -d "$lib" ] || { echo "Compiler not built. Run: ./gradlew :compiler:server:installDist" >&2; exit 2; }
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
java -cp "$lib/*" com.databricks.cql.translate.CqlToElmCli "$cql" "$tmp" 2>&1 >/dev/null | grep -v SLF4J >&2 || true
# A library that does not translate has no ELM, and the check would skip it without a word.
want=$(find "$cql" -maxdepth 1 -name '*.cql' | wc -l | tr -d ' ')
got=$(find "$tmp" -maxdepth 1 -name '*.json' | wc -l | tr -d ' ')
[ "$want" = "$got" ] || { echo "translated $got of $want libraries. Fix the errors above first" >&2; exit 2; }
PYTHONPATH="$here/explorer/server/src${PYTHONPATH:+:$PYTHONPATH}" \
  "$here/.venv/bin/python" -m cql_databricks_explorer.specification.explain.narrative_check "$tmp" --cql "$cql"
