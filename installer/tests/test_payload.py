"""DEPLOY-WORKSPACE-INSTALLER, DEPLOY-RELEASE-ARTIFACTS — the wheel carries every file the deploy's steps read, and
nothing that is not a release. No live workspace."""
from __future__ import annotations

import re
import sys
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "installer/src"))
from cql_databricks_installer import bundle, payload  # noqa: E402


def _payload_paths() -> list[str]:
    body = (ROOT / "installer/build.sh").read_text()
    listed = body.split("PAYLOAD=(", 1)[1].split(")", 1)[0]
    return [line.strip() for line in listed.splitlines() if line.strip() and not line.strip().startswith("#")]


def _covered(path: str, listed: list[str]) -> bool:
    return any(path == p or path.startswith(p.rstrip("/") + "/") for p in listed)


def test_every_path_the_staging_scripts_read_is_carried():
    listed = _payload_paths()
    for script in ("scripts/deploy/stage-app.sh", "scripts/deploy/stage-compiler.sh"):
        for rel in re.findall(r'\$here/([A-Za-z0-9_./-]+)', (ROOT / script).read_text()):
            rel = rel.rstrip("/")
            if "/build/app" in rel or rel.startswith("build/release") or rel.endswith("/build") or \
                    rel.startswith(".venv/"):
                continue  # what staging writes, the release itself, or the notebook's Python (payload.workdir)
            # A folder a script names to read below it (``svc="$here/compiler/server"``) counts when a path under it is
            # carried; its reads below are checked where they are named.
            parent = any(p.startswith(rel + "/") for p in listed)
            assert _covered(rel, listed) or parent, f"{script} reads {rel}, which the wheel does not carry"


def test_every_file_the_bundle_points_at_is_carried():
    listed = _payload_paths()
    declared = bundle.load(ROOT)
    for task in declared["resources"]["jobs"]["cql_databricks_maintenance"]["tasks"]:
        assert _covered(task["spark_python_task"]["python_file"].removeprefix("./"), listed)
    for name in ("build/release", "examples", "databricks.yml", "scripts/deploy/shipped_sources",
                 "scripts/deploy/provision-examples.py", "scripts/deploy/first_run.py"):
        assert _covered(name, listed), name


def test_a_wheel_built_without_a_release_says_how_to_get_one(tmp_path):
    with pytest.raises(payload.PayloadError, match="holds no release"):
        payload.root(tmp_path)
