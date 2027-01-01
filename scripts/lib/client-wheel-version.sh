# Sourced by scripts/*.sh — the version every wheel of a build of this checkout is built and installed under
# (SVC-WHEEL-VERSION): the client's, and each App's. deploy.sh exports CQL_CLIENT_WHEEL_VERSION once, so the release
# build and every later step agree even if the tree changes between them. Run on its own, a script computes it here.
# The hashing lives in client_wheel_version.py.
#
#   client_wheel_version   # prints e.g. 0.1.1+src3f2a9c0d41be
_client_wheel_version_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
client_wheel_version() {
  if [ -n "${CQL_CLIENT_WHEEL_VERSION:-}" ]; then echo "$CQL_CLIENT_WHEEL_VERSION"; return; fi
  python3 "$_client_wheel_version_root/scripts/lib/client_wheel_version.py" "$_client_wheel_version_root"
}
