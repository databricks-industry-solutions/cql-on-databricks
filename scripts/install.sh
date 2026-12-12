#!/usr/bin/env bash
# Install CQL on Databricks (DEPLOY-INSTALLER): check the tools the deploy builds with, set up the local venv once,
# then run scripts/deploy/install.py, which asks for (or takes) the answers, checks them and runs the deploy.
#
#   scripts/install.sh [--profile <p>] [--catalog <c>] [--sandbox-name <name>] [--warehouse <id>]
#                      [--audience sandbox|shared] [--plan] [--yes] [--json]
#
# An agent passes --yes (or runs it without a terminal): nothing is asked, and a missing answer exits 3 with the
# choices. Every answer can be given on the command line.
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"

# DEPLOY-RELEASE-ARTIFACTS — a clean checkout of a release tag deploys the published release, so it needs only the CLI
# and Python. Any other checkout builds the release from source first, which needs the build tools too.
missing=()
command -v databricks >/dev/null || missing+=("the Databricks CLI (https://docs.databricks.com/dev-tools/cli/install.html)")
command -v python3.12 >/dev/null || missing+=("Python 3.12")
tag="$(git -C "$here" describe --tags --exact-match HEAD 2>/dev/null || true)"
if [ -n "$tag" ] && [ -z "$(git -C "$here" status --porcelain --untracked-files=no 2>/dev/null)" ]; then
  why="the deploy installs the published release $tag and needs:"
else
  why="this checkout is not a clean release tag, so the deploy builds from source and needs:"
  command -v python3.11 >/dev/null || missing+=("Python 3.11 (the Apps' runtime)")
  java -version 2>&1 | grep -q 'version "17' || missing+=("JDK 17 as java")
  node -v 2>/dev/null | grep -Eq '^v(2[2-9]|[3-9][0-9])\.' || missing+=("Node 22 or later")
fi
if [ ${#missing[@]} -gt 0 ]; then
  echo "!!! $why" >&2
  for m in "${missing[@]}"; do echo "!!!   - $m" >&2; done
  exit 2
fi
[ -x "$here/.venv/bin/python" ] || "$here/scripts/setup.sh" >&2   # stdout stays the installer's own, for --json
exec "$here/.venv/bin/python" "$here/scripts/deploy/install.py" "$@"
