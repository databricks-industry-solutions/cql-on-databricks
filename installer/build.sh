#!/usr/bin/env bash
# DEPLOY-WORKSPACE-INSTALLER — build the installer wheel, `cql-databricks-installer`, over the checked release in
# build/release/ (DEPLOY-RELEASE-ARTIFACTS), into build/installer/. The wheel carries the release and the repository
# files the deploy reads, each at its path in the repository (see PAYLOAD below), at the release's version, so a
# notebook installs exactly that release. Builds nothing else: scripts/release/build.sh or prepare.sh made the release.
#
#   installer/build.sh        # prints the wheel's path last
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
  visualizer/server/deploy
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
rm -rf "$payload/compiler/server/build" "$payload/visualizer/server/build" "$payload/agent/server/build"
CQL_INSTALLER_VERSION="$version" python3 -c 'import os,re,sys;p=sys.argv[1];s=open(p).read()
s,n=re.subn(r"^version\s*=\s*\"[^\"]+\"","version = \"%s\""%os.environ["CQL_INSTALLER_VERSION"],s,count=1,flags=re.M)
sys.exit("!!! no version line in "+p) if n!=1 else open(p,"w").write(s)' "$stage/pyproject.toml"
out="$here/build/installer"
rm -rf "$out"; mkdir -p "$out"
"$venv_py" -m pip wheel -q --no-deps --no-build-isolation -w "$out" "$stage" \
  || { echo "!!! the installer wheel did not build"; exit 1; }
wheel="$(ls "$out"/cql_databricks_installer-*.whl)"
size="$(wc -c < "$wheel")"
# PyPI takes a file of at most 100 MB unless the project asks for more.
[ "$size" -lt 100000000 ] || { echo "!!! $wheel is $size bytes, over PyPI's 100 MB file limit"; exit 1; }
echo "==> built $(basename "$wheel") ($((size / 1000000)) MB) over release $version"
echo "$wheel"
