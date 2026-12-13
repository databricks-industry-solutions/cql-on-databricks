#!/usr/bin/env bash
# Build the release from source into build/release/ (DEPLOY-RELEASE-ARTIFACTS). The one build: the release workflow
# runs it on a tag, CI runs it on every pull request, and a deploy from an untagged checkout runs it too.
#
#   scripts/release/build.sh          # version: <pyproject version>+src<content hash> (SVC-WHEEL-VERSION)
#   CQL_RELEASE_VERSION=0.4.0 scripts/release/build.sh   # the release workflow, from the tag
#
# Needs JDK 17, Node 22 or later, Python 3.11 (the Apps' runtime, to check the sources parse) and the repository venv
# (scripts/setup.sh). The output holds no third-party binary: the three public Maven jars are listed in the manifest
# by sha256 and fetched by the deploy, and the JRE comes from pip (SVC-PACKAGING).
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
rm -rf "$out"; mkdir -p "$out/compiler-app" "$out/runtime" "$out/wheels"

echo "==> [1/5] the JVM: compiler App and runtime jars (Gradle, through mavenRepoUrl when set)"
( cd "$here" && ./gradlew -q :compiler:server:installDist :compiler:runtime:udf:jar :compiler:runtime:uc:jar )
dist="$here/compiler/server/build/install/compiler-app"
cp -R "$dist/." "$out/compiler-app/"
# The three public jars over the App's 10 MB file limit stay out: the deploy fetches them, pinned (SVC-PACKAGING).
# Gradle has just resolved and verified them, so they go into the deploy's local cache instead, outside the release:
# scripts/deploy/maven_jars.py reuses a cached copy that matches the pinned sha256, so deploying a source build fetches
# nothing, behind a mirror or not.
cache="$here/compiler/server/build/runtime-artifacts/maven"; mkdir -p "$cache"
for jar in $(python3 -c "import sys;sys.path.insert(0,'$here/scripts/release');import manifest
print(' '.join(f'{a}-{v}.jar' for _,a,v in manifest.maven_jars()))"); do
  [ -f "$out/compiler-app/lib/$jar" ] || { echo "!!! $jar is not in the installDist output; bootstrap.py MAVEN_JARS and Gradle disagree"; exit 1; }
  mv "$out/compiler-app/lib/$jar" "$cache/$jar"
done
for pattern in udf uc; do
  jar="$(ls -t "$here"/compiler/runtime/$pattern/build/libs/cql-databricks-runtime-$pattern-*.jar 2>/dev/null | head -1)"
  [ -n "$jar" ] || { echo "!!! the runtime $pattern jar was not built"; exit 1; }
  cp "$jar" "$out/runtime/"
done
# SVC-RUNTIME-UDF-UC — the UC function DDL, from the engine manifest (EXEC-UC-MANIFEST), as a template the deploy fills
# in (scripts/deploy/register_uc_udfs.py), so no deploy runs Gradle.
( cd "$here" && ./gradlew -q :compiler:runtime:uc:printUcDdl \
    --args="--catalog __CQL_RUNTIME_CATALOG__ --schema __CQL_RUNTIME_SCHEMA__ --jar __CQL_UDF_JAR__" ) > "$out/runtime/uc-ddl.json"
python3 -c 'import json,sys;d=json.load(open(sys.argv[1]));sys.exit(0 if d and all(isinstance(s,str) for s in d) else "!!! uc-ddl.json is not a list of statements")' "$out/runtime/uc-ddl.json"

echo "==> [2/5] the UI App's shell SPA, with every UI it lists (npm, APP-UI-HOST)"
( cd "$here" && npm ci --no-audit --no-fund --silent && npm run -s ui:build )
cp -R "$here/ui/web/dist" "$out/ui-dist"

echo "==> [3/5] the wheels: the client at $version, and the agent's packages"
client_copy="$(mktemp -d)"
cp -R "$here/compiler/client/pyproject.toml" "$here/compiler/client/README.md" "$here/compiler/client/src" "$client_copy/"
find "$client_copy" \( -name '__pycache__' -o -name '*.egg-info' \) -type d -prune -exec rm -rf {} +
CQL_CLIENT_WHEEL_VERSION="$version" python3 -c 'import os,re,sys;p=sys.argv[1];s=open(p).read()
s,n=re.subn(r"^version\s*=\s*\"[^\"]+\"","version = \"%s\""%os.environ["CQL_CLIENT_WHEEL_VERSION"],s,count=1,flags=re.M)
sys.exit("!!! no version line in "+p) if n!=1 else open(p,"w").write(s)' "$client_copy/pyproject.toml"
agent_components=("$here/agent/service" "$here/agent/skills" "$here/agent/server")
"$venv_py" -m pip wheel -q --no-build-isolation --no-deps -w "$out/wheels" "$client_copy" "${agent_components[@]}" \
  || { echo "!!! wheel build failed"; exit 1; }
rm -rf "$client_copy"
[ -f "$out/wheels/cql_databricks-$version-py3-none-any.whl" ] \
  || { echo "!!! cql_databricks-$version-py3-none-any.whl not built; got $(ls "$out/wheels" | tr '\n' ' ')"; exit 1; }

echo "==> [4/5] every Python source the Apps run parses under Python 3.11 (SVC-PY311-SYNTAX)"
PYTHONPYCACHEPREFIX="$(mktemp -d)" python3.11 -m compileall -q "$here/compiler/client/src/cql_databricks" \
  "$here/ui/server/src" "$here/visualizer/server/src" "$here/common/src" "$here/agent/service/src" "$here/agent/server/src" \
  "$here/agent/skills" "$here/compiler/server/deploy" || {
  echo "!!! a source the Apps run does not parse under Python 3.11 (SVC-PY311-SYNTAX). Fix the syntax above."; exit 1; }

echo "==> [5/5] the manifest"
python3 "$here/scripts/release/manifest.py" write "$out" --version "$version" --source "$source_desc" \
  --compiler-version "$compiler_version" --maven-dir "$dist/lib"
