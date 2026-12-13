#!/usr/bin/env bash
# DEPLOY-WORKSPACE-INSTALLER — build the installer, `cql-databricks-installer`, over the checked release in
# build/release/ (DEPLOY-RELEASE-ARTIFACTS), as one source archive with a fixed name,
# build/installer/cql-databricks-installer.tar.gz, which each GitHub Release attaches. The fixed name lets
# `%pip install .../releases/latest/download/cql-databricks-installer.tar.gz` always mean the newest release: a wheel's
# file name must hold its version. The archive carries the release and the repository files the deploy reads, each at
# its path in the repository (see PAYLOAD below), at the release's version, so a notebook installs exactly that
# release. Builds nothing else: scripts/release/build.sh or prepare.sh made the release.
#
#   installer/build.sh        # prints the archive's path last
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
release="$here/build/release"
venv_py="$here/.venv/bin/python"
[ -x "$venv_py" ] || { echo "!!! $venv_py not found — run scripts/setup.sh"; exit 1; }
python3 "$here/scripts/release/manifest.py" verify "$release" >/dev/null \
  || { echo "!!! build/release/ is not a checked release; scripts/release/prepare.sh makes it"; exit 1; }
version="$(python3 "$here/scripts/release/manifest.py" get "$release" version)"

# PAYLOAD — what the deploy's steps read, beside the release. A path the deploy reads that is missing here fails the
# installer's tests (installer/tests/test_payload.py), not a customer's install.
PAYLOAD=(
  databricks.yml
  build/release
  scripts/deploy
  scripts/release/manifest.py
  scripts/lib
  scripts/jobs
  compiler/server/deploy
  ui/server/deploy
  ui/server/src
  visualizer/server/src
  agent/server/deploy
  common/src
  examples
)
stage="$(mktemp -d)"
trap 'rm -rf "$stage"' EXIT
cp -R "$here/installer/pyproject.toml" "$here/installer/README.md" "$here/installer/src" "$stage/"
payload="$stage/src/cql_databricks_installer/payload"
for p in "${PAYLOAD[@]}"; do
  [ -e "$here/$p" ] || { echo "!!! $p is not in this checkout"; exit 1; }
  mkdir -p "$payload/$(dirname "$p")"
  cp -R "$here/$p" "$payload/$p"
done
# Never ship tests, caches or a build of the Apps' payloads: the install stages its own.
find "$payload" \( -name '__pycache__' -o -name '*.egg-info' -o -name tests -o -name '.pytest_cache' \) -type d \
  -prune -exec rm -rf {} +
rm -rf "$payload/compiler/server/build" "$payload/ui/server/build" "$payload/agent/server/build"
CQL_INSTALLER_VERSION="$version" python3 -c 'import os,re,sys;p=sys.argv[1];s=open(p).read()
s,n=re.subn(r"^version\s*=\s*\"[^\"]+\"","version = \"%s\""%os.environ["CQL_INSTALLER_VERSION"],s,count=1,flags=re.M)
sys.exit("!!! no version line in "+p) if n!=1 else open(p,"w").write(s)' "$stage/pyproject.toml"
out="$here/build/installer"
rm -rf "$out"; mkdir -p "$out"
# setuptools writes the archive with Python's tarfile, so no macOS metadata (._ files) gets in. pip builds it into a
# wheel when it installs it.
( cd "$stage" && "$venv_py" -c 'import sys; from setuptools import build_meta; print(build_meta.build_sdist(sys.argv[1]))' \
    "$out" >/dev/null ) || { echo "!!! the installer archive did not build"; exit 1; }
built="$out/cql_databricks_installer-$version.tar.gz"
[ -f "$built" ] || { echo "!!! setuptools did not write $(basename "$built"); got $(ls "$out" | tr '\n' ' ')"; exit 1; }
archive="$out/cql-databricks-installer.tar.gz"
mv "$built" "$archive"
size="$(wc -c < "$archive")"
echo "==> built $(basename "$archive") ($((size / 1000000)) MB) over release $version"
echo "$archive"
