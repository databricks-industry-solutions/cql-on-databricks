#!/usr/bin/env bash
# Stage the CQL on Databricks Compiler Service App payload for the DAB (SVC-DEPLOY-BUNDLE, SVC-PACKAGING).
#
# Databricks Apps store source as Workspace files (10 MB/file). Our jars are all < 10 MB, so they ship
# as app source; only a JRE + 3 PUBLIC jars (icu4j, spark-connect-client-jvm, scala-compiler) exceed the
# limit, and bootstrap.py fetches THOSE from the runtime UC Volume at startup.
#
# This assembles build/app/ = bootstrap.py + requirements.txt + app.yaml + lib/ (installDist jars MINUS
# the 3 oversized ones). deploy.sh exports CQL_DATABRICKS_ARTIFACT_VOLUME so the staged app.yaml points at the
# volume; run standalone the placeholder stays. Build on any OS. Usage: scripts/deploy/stage-compiler.sh
set -euo pipefail
here="$(cd "$(dirname "$0")/../.." && pwd)"
svc="$here/compiler/server"
app="$svc/build/app"
# The oversized PUBLIC jars bootstrap.py fetches from Maven — keep in sync with bootstrap.py MAVEN_JARS.
# DEPLOY-RELEASE-ARTIFACTS — the compiler App comes from the release, which already leaves out the three oversized
# public jars (the deploy fetches them, pinned: scripts/deploy/maven_jars.py). Nothing is built here.
release="$here/build/release"
python3 "$here/scripts/release/manifest.py" verify "$release" >/dev/null \
  || { echo "!!! build/release/ is not a checked release; scripts/release/prepare.sh makes it"; exit 1; }

echo "==> assemble app source at $app from the release (lib/ without the 3 Maven-hosted jars)"
rm -rf "$app"; mkdir -p "$app/lib"
cp "$release"/compiler-app/lib/*.jar "$app/lib/"
cp "$svc/deploy/bootstrap.py"     "$app/bootstrap.py"
cp "$svc/deploy/requirements.txt" "$app/requirements.txt"   # databricks-sdk for the volume read (SVC-PACKAGING)
cp "$svc/deploy/app.yaml"         "$app/app.yaml"

# Substitute the runtime-artifact volume path into the STAGED app.yaml only (never the source). deploy.sh
# exports the deploy-resolved path as CQL_DATABRICKS_ARTIFACT_VOLUME; run standalone the placeholder stays and
# bootstrap.py reads the public URLs only if no volume is configured. python (not sed) so the path's slashes need no escaping.
vol="${CQL_DATABRICKS_ARTIFACT_VOLUME:-}"
if [ -n "$vol" ] && [ "$vol" != "__CQL_DATABRICKS_ARTIFACT_VOLUME__" ]; then
  CQL_DATABRICKS_ARTIFACT_VOLUME="$vol" python3 -c 'import os,sys;p=sys.argv[1];s=open(p).read();open(p,"w").write(s.replace("__CQL_DATABRICKS_ARTIFACT_VOLUME__",os.environ["CQL_DATABRICKS_ARTIFACT_VOLUME"]))' "$app/app.yaml"
  echo "==> app.yaml CQL_DATABRICKS_ARTIFACT_VOLUME=$vol"
else
  echo "==> app.yaml CQL_DATABRICKS_ARTIFACT_VOLUME left as placeholder (bootstrap will use public URLs, no volume)"
fi

# SVC-COMPILER-IDENTITY / PIPE-BARRIER-HASH: stamp the compiler identity CQL on Databricks keys its materialization
# cache on. The git sha of BOTH repos, because the emitted SQL is a product of both: the engine
# (the compiler area) does the lowering, this service wraps it. Dirty working trees get a
# `-dirty` marker with a timestamp, so an uncommitted build never masquerades as the commit it sits on.
#
# Stable for the life of a deployment: an App restart must not invalidate result tables, a new deploy must.
# ONE repository now, so the compiler and this host always ship from the same commit -- there is no
# longer a second SHA that can silently disagree with it.
# The version the App reports is the release's (DEPLOY-RELEASE-ARTIFACTS): a tag's version, or the commit a source
# build came from.
compiler_version="$(python3 "$here/scripts/release/manifest.py" get "$release" compiler_version)"
CQL_COMPILER_VERSION="$compiler_version" python3 -c 'import os,sys;p=sys.argv[1];s=open(p).read();open(p,"w").write(s.replace("__CQL_COMPILER_VERSION__",os.environ["CQL_COMPILER_VERSION"]))' "$app/app.yaml"
echo "==> app.yaml CQL_COMPILER_VERSION=$compiler_version"

# Guard: fail if any app-source file is >= 10 MB (would be rejected at app deploy).
big=$(find "$app" -type f -size +10485760c) || true
if [ -n "$big" ]; then echo "!!! oversized app-source file(s):"; echo "$big"; exit 1; fi

echo "==> staged OK ($(ls "$app/lib" | wc -l | tr -d ' ') jars in app source; 3 jars read from the volume and Java from jdk4py at startup)"
du -sh "$app"