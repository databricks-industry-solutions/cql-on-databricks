#!/usr/bin/env bash
# Build the release from source into build/release/ (DEPLOY-RELEASE-ARTIFACTS). The one build: the release workflow
# runs it on a tag, CI runs it on every pull request, and a deploy from an untagged checkout runs it too.
#
#   scripts/release/build.sh          # version: <pyproject version>+src<content hash> (SVC-WHEEL-VERSION)
#   CQL_RELEASE_VERSION=0.4.0 scripts/release/build.sh   # the release workflow, from the tag
#
# Needs JDK 17, Node 22 or later, Python 3.11 (the Apps' runtime, to check the sources parse) and the repository venv
# (scripts/setup.sh). The release is one wheel per package an App runs, each at the release's version (SVC-PACKAGING):
# the compiler App's wheel carries every jar it runs on, and the Explorer's carries its web SPA.
set -euo pipefail
here="$(cd "$(dirname "$0")/../.." && pwd)"
out="$here/build/release"
venv_py="$here/.venv/bin/python"
[ -x "$venv_py" ] || { echo "!!! $venv_py not found — run scripts/setup.sh"; exit 1; }
command -v python3.11 >/dev/null 2>&1 || {
  echo "!!! python3.11 not found — the release build checks every Python source parses under the Apps' Python 3.11"
  echo "    (SVC-PY311-SYNTAX). Install it: brew install python@3.11"; exit 1; }

. "$here/scripts/lib/client-wheel-version.sh"
version="${CQL_RELEASE_VERSION:-$(client_wheel_version)}"
[ -n "$version" ] || { echo "!!! no version (SVC-WHEEL-VERSION)"; exit 1; }
sha="$(git -C "$here" rev-parse --short=12 HEAD 2>/dev/null || echo unknown)"
dirty=""; [ -z "$(git -C "$here" status --porcelain --untracked-files=no 2>/dev/null)" ] || dirty="-dirty"
source_desc="${CQL_RELEASE_VERSION:+tag v$CQL_RELEASE_VERSION, }commit $sha$dirty"
compiler_version="${CQL_RELEASE_VERSION:-engine-$sha+svc-$sha$dirty}"
echo "==> release $version from $source_desc (DEPLOY-RELEASE-ARTIFACTS)"
rm -rf "$out"; mkdir -p "$out/wheels"
copies="$(mktemp -d)"
trap 'rm -rf "$copies"' EXIT

# copy <project dir> — a copy of a Python project to build its wheel from, at the release's version: every App wheel
# carries it, so a changed package always installs over an App's kept venv (SVC-WHEEL-VERSION).
copy() {
  local copy="$copies/$(basename "$(dirname "$1")")-$(basename "$1")"
  cp -R "$1" "$copy"
  rm -rf "$copy/build" "$copy/dist"
  find "$copy" \( -name '__pycache__' -o -name '*.egg-info' -o -name '.pytest_cache' \) -type d -prune -exec rm -rf {} +
  CQL_WHEEL_VERSION="$version" python3 -c 'import os,re,sys;p=sys.argv[1];s=open(p).read()
s,n=re.subn(r"^version\s*=\s*\"[^\"]+\"","version = \"%s\""%os.environ["CQL_WHEEL_VERSION"],s,count=1,flags=re.M)
sys.exit("!!! no version line in "+p) if n!=1 else open(p,"w").write(s)' "$copy/pyproject.toml"
  echo "$copy"
}

echo "==> [1/5] the JVM: the compiler App's jars (Gradle, through mavenRepoUrl when set)"
( cd "$here" && ./gradlew -q :compiler:server:installDist )
compiler_app="$(copy "$here/compiler/server/app")"
rm -rf "$compiler_app/src/cql_databricks_compiler_app/lib"; mkdir -p "$compiler_app/src/cql_databricks_compiler_app/lib"
cp "$here/compiler/server/build/install/compiler-app/lib/"*.jar "$compiler_app/src/cql_databricks_compiler_app/lib/"

echo "==> [2/5] the Explorer App's web SPA, with every module (npm, APP-EXPLORER-HOST)"
( cd "$here" && npm ci --no-audit --no-fund --silent && npm run -s explorer:build )
explorer="$(copy "$here/explorer/server")"
# A local run's copy (scripts/run-app.sh) may already be there; the release carries this build's.
rm -rf "$explorer/src/cql_databricks_explorer/dist"
cp -R "$here/explorer/web/dist" "$explorer/src/cql_databricks_explorer/dist"

echo "==> [3/5] the wheels, each at $version"
projects=("$compiler_app" "$explorer")
for project in compiler/client common agent/service agent/skills agent/server; do
  projects+=("$(copy "$here/$project")") || exit 1
done
"$venv_py" -m pip wheel -q --no-build-isolation --no-deps -w "$out/wheels" "${projects[@]}" \
  || { echo "!!! wheel build failed"; exit 1; }
for name in $(python3 -c "import sys;sys.path.insert(0,'$here/scripts/release');import manifest;print(*manifest.WHEELS)"); do
  [ -f "$out/wheels/$name-$version-py3-none-any.whl" ] \
    || { echo "!!! $name-$version-py3-none-any.whl not built; got $(ls "$out/wheels" | tr '\n' ' ')"; exit 1; }
done

echo "==> [4/5] every Python source the Apps run parses under Python 3.11 (SVC-PY311-SYNTAX)"
PYTHONPYCACHEPREFIX="$(mktemp -d)" python3.11 -m compileall -q "$here/compiler/client/src/cql_databricks" \
  "$here/explorer/server/src" "$here/common/src" "$here/agent/service/src" "$here/agent/server/src" \
  "$here/agent/skills" "$here/compiler/server/app/src" || {
  echo "!!! a source the Apps run does not parse under Python 3.11 (SVC-PY311-SYNTAX). Fix the syntax above."; exit 1; }

echo "==> [5/5] the manifest"
python3 "$here/scripts/release/manifest.py" write "$out" --version "$version" --source "$source_desc" \
  --compiler-version "$compiler_version"
