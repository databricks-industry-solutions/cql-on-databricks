#!/usr/bin/env bash
# DEPLOY-RELEASE-ARTIFACTS — make a release: build a tag's release and installer, publish them to the tag's GitHub
# Release, and check the published release. The one way to publish: run it from a laptop, or the release workflow
# (.github/workflows/release.yml) runs it on a tag push and then adds the build attestation.
#
#   git tag -a v0.4.0 -m "v0.4.0" origin/main && git push origin v0.4.0
#   git checkout v0.4.0
#   scripts/release/publish.sh v0.4.0
#
# It refuses before it builds anything unless the checkout is exactly that tag with no changes to tracked files, the
# tag's version is a PEP 440 version (scripts/release/channel.py), and no GitHub Release for the tag exists yet. A
# pre-release version (v0.4.0rc1) makes a GitHub pre-release, which releases/latest/ skips. Needs what
# scripts/release/build.sh needs, and the GitHub CLI signed in with an account that can create releases here.
set -euo pipefail
here="$(cd "$(dirname "$0")/../.." && pwd)"
tag="${1:-}"
[ -n "$tag" ] || { echo "usage: scripts/release/publish.sh v<version>"; exit 2; }
venv_py="$here/.venv/bin/python"
[ -x "$venv_py" ] || { echo "!!! $venv_py not found — run scripts/setup.sh"; exit 1; }

kind="$("$venv_py" "$here/scripts/release/channel.py" "$tag")" || exit 1
version="${tag#v}"
at="$(git -C "$here" describe --tags --exact-match HEAD 2>/dev/null || true)"
[ "$at" = "$tag" ] \
  || { echo "!!! this checkout is not the tag $tag (HEAD is ${at:-untagged}): git checkout $tag"; exit 1; }
[ -z "$(git -C "$here" status --porcelain --untracked-files=no)" ] \
  || { echo "!!! tracked files have changes: a release builds only from the tag as committed"; exit 1; }
command -v gh >/dev/null 2>&1 || { echo "!!! the GitHub CLI, gh, is not installed"; exit 1; }
repo="$(cd "$here" && gh repo view --json nameWithOwner --jq .nameWithOwner)" \
  || { echo "!!! gh cannot see this repository: gh auth status"; exit 1; }
if (cd "$here" && gh release view "$tag" --repo "$repo" >/dev/null 2>&1); then
  echo "!!! $repo already has a GitHub Release for $tag"; exit 1
fi
echo "==> $kind $tag of $repo, from commit $(git -C "$here" rev-parse --short=12 HEAD)"

CQL_RELEASE_VERSION="$version" "$here/scripts/release/build.sh"
installer="$("$here/installer/build.sh" | tail -1)"
dist="$here/build/dist"
"$venv_py" "$here/scripts/release/pack.py" "$here/build/release" "$installer" "$dist" "$version"

url="https://github.com/$repo/releases/download/$tag/cql-databricks-installer.tar.gz"
notes="Install it in Databricks with %pip install $url, or deploy it from a checkout of this tag with"
notes="$notes scripts/install.sh (INSTALL.md)."
flags=()
if [ "$kind" = prerelease ]; then flags=(--prerelease); notes="A pre-release, which releases/latest/ skips. $notes"; fi
(cd "$here" && gh release create "$tag" "$dist"/* --repo "$repo" --verify-tag --title "$tag" --notes "$notes" \
  "${flags[@]+"${flags[@]}"}")

# Check what users get: the published files, fetched back and verified the way a deploy of the tag does.
check="$(mktemp -d)"
trap 'rm -rf "$check"' EXIT
CQL_DATABRICKS_RELEASE_URL="https://github.com/$repo/releases/download" \
  python3 "$here/scripts/release/fetch.py" "$tag" --dest "$check/release"
latest="$(cd "$here" && gh api "repos/$repo/releases/latest" --jq .tag_name 2>/dev/null || echo none)"
echo "==> published $tag: https://github.com/$repo/releases/tag/$tag"
echo "    releases/latest/ is now $latest"
