#!/usr/bin/env bash
# Make build/release/ hold the release this checkout deploys, and check it (DEPLOY-RELEASE-ARTIFACTS). Run by
# scripts/deploy/deploy.sh before anything is staged; its last line of output is the release version.
#
# A checkout of a release tag (v<version>) with no changes to tracked files deploys that published release: it is
# fetched, or kept when build/release/ already holds it unchanged. Any other checkout builds from source, with
# scripts/release/build.sh. Either way the deploy reads build/release/ and nothing else.
set -euo pipefail
here="$(cd "$(dirname "$0")/../.." && pwd)"
out="$here/build/release"
tag="$(git -C "$here" describe --tags --exact-match HEAD 2>/dev/null || true)"
changed="$(git -C "$here" status --porcelain --untracked-files=no 2>/dev/null || true)"

if [ -n "$tag" ] && [ -z "$changed" ]; then
  want="${tag#v}"
  if python3 "$here/scripts/release/manifest.py" verify "$out" --version "$want" >/dev/null 2>&1; then
    echo "==> build/release/ already holds release $want, unchanged" >&2
  else
    echo "==> fetching release $tag (DEPLOY-RELEASE-ARTIFACTS)" >&2
    python3 "$here/scripts/release/fetch.py" "$tag" --dest "$out" >&2
  fi
else
  [ -z "$tag" ] || echo "==> $tag has local changes, so the release is built from this checkout" >&2
  [ -n "$tag" ] || echo "==> not a release tag, so the release is built from this checkout" >&2
  "$here/scripts/release/build.sh" >&2
  want="$(python3 "$here/scripts/release/manifest.py" get "$out" version)"
fi
python3 "$here/scripts/release/manifest.py" verify "$out" --version "$want" >&2
echo "$want"
