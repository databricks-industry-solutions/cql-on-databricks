#!/usr/bin/env bash
# Publish the example notebooks to a SHARED workspace folder every user can reach (SVC-EXAMPLE-NOTEBOOKS).
#
# THE GAP THIS CLOSES. `bundle deploy` syncs examples/ into the DEPLOYER's home under
# `/Users/<deployer>/.bundle/cql-databricks/<target>/files/...`. That copy is invisible to everyone else: a
# teammate who opens the workspace has no path to the examples. Publishing a second copy to /Shared gives the
# examples one stable, discoverable home that is the same for every user of the workspace.
#
# WRITABLE BY EVERY USER — DELIBERATE. /Shared grants the `users` group CAN_MANAGE, and workspace object
# ACLs are a UNION, not an override: setting CAN_READ on a child folder ADDS an entry, it does not
# subtract the CAN_MANAGE inherited from /Shared. There is no deny and no way to break inheritance, so
# anything under /Shared is editable and deletable by anyone (verified against the reference workspace, 2026-08-07).
# A genuinely read-only home would have to be a TOP-LEVEL folder (e.g. /cql-on-databricks), which inherits only from
# / and so can carry `users: CAN_READ` alone. /Shared was chosen anyway for the cleaner structure; this
# step is therefore IDEMPOTENT AND OVERWRITING, so each deploy restores the published
# copy to what the repo says it is. Local edits are not preserved, by design.
#
# The published copy is a DERIVED artifact, never a source of truth: `examples/tests/
# test_examples_run.py` runs the REPO copy, so the notebooks are validated where they are authored.
#
# Idempotent: re-publishing overwrites in place, and the folder ends holding exactly what this publish wrote: a notebook
# or folder an earlier publish left at the top, or under `measures/`, is removed. Runs AFTER the base environment the notebooks name is built
# (DEPLOY-BASE-ENVIRONMENT).
#
# Usage: scripts/deploy/publish-examples.sh [-t <target>] [-p <profile>]
set -euo pipefail
here="$(cd "$(dirname "$0")/../.." && pwd)"
# DATABRICKS_BUNDLE_TARGET is exported by `databricks bundle run`, which is how this runs as part of the
# bundle (see `scripts:` in databricks.yml); -t overrides it for a direct call from deploy.sh.
target="${DATABRICKS_BUNDLE_TARGET:-default}"; profile_args=()
while getopts "t:p:" o; do case "$o" in
  t) target="$OPTARG";;
  p) profile_args=(-p "$OPTARG");;
esac; done
# No -p: the profile databricks.local.yml names (SVC-DEPLOY-ENV-LOCAL), so the plain CLI calls below
# reach the same workspace the bundle does.
. "$here/scripts/lib/databricks-profile.sh"
if [ ${#profile_args[@]} -eq 0 ]; then _p="$(config_profile -t "$target")"; [ -z "$_p" ] || profile_args=(-p "$_p"); fi

# The published root (publish_examples.ROOT_FOLDER) is mirrored by EXAMPLES_PATH in explorer/web/src/welcome/steps.ts,
# which links to it. scripts/deploy/publish_examples.py publishes, the same step the workspace installer runs
# (DEPLOY-WORKSPACE-INSTALLER).
venv_py="$here/.venv/bin/python"
[ -x "$venv_py" ] || { echo "!!! $venv_py is missing — run scripts/setup.sh"; exit 1; }
( [ ${#profile_args[@]} -eq 0 ] || export DATABRICKS_CONFIG_PROFILE="${profile_args[1]}"
  "$venv_py" "$here/scripts/deploy/publish_examples.py" --examples "$here/examples" )
