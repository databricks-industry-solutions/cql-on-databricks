"""DEPLOY-WORKSPACE-INSTALLER — the release and the repository files the deploy reads, carried inside this wheel.

``installer/build.sh`` copies them into ``payload/``: ``build/release/`` (`DEPLOY-RELEASE-ARTIFACTS`), ``databricks.yml``,
the deploy's own scripts, the Apps' deploy descriptors and sources, the shipped sources and ``examples/``, each at its
path in the repository. So the deploy's steps run from here as they run from a checkout, and the wheel installs one
release, the one it was built with. Nothing is fetched but the three Maven jars the release pins.
"""
from __future__ import annotations

import importlib
import importlib.metadata
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

PAYLOAD = Path(__file__).resolve().parent / "payload"


class PayloadError(RuntimeError):
    """The wheel carries no usable release; the message says how to get one."""


#: The newest release's installer (DEPLOY-WORKSPACE-INSTALLER).
_LATEST = ("https://github.com/databricks-industry-solutions/cql-on-databricks/releases/latest/download/"
           "cql-databricks-installer.tar.gz")


def root(path: Path | None = None) -> Path:
    """The payload's root: ``path`` when given (a test, a checkout), else the one in this package."""
    found = path or PAYLOAD
    if not (found / "databricks.yml").is_file() or not (found / "build/release/manifest.json").is_file():
        raise PayloadError(f"{found} holds no release: this installer was built without one. Build it with "
                           f"installer/build.sh, or install a published one with %pip install {_LATEST}")
    return found


def version(payload: Path) -> str:
    """The release's version, which is this installer's."""
    import json
    return json.loads((payload / "build/release/manifest.json").read_text())["version"]


def workdir(payload: Path, release_version: str) -> Path:
    """A fresh copy of the payload on local disk, where staging may write. The staging scripts call the deploy's
    Python as ``.venv/bin/python``, so that names this notebook's."""
    base = Path("/local_disk0/tmp") if os.access("/local_disk0/tmp", os.W_OK) else Path(tempfile.gettempdir())
    work = base / "cql-databricks-installer" / release_version
    if work.exists():
        shutil.rmtree(work)
    shutil.copytree(payload, work, ignore=shutil.ignore_patterns("__pycache__"))
    (work / ".venv/bin").mkdir(parents=True)
    # A script, not a symlink: the notebook's Python is a virtual environment, which Python finds from its own path.
    python = work / ".venv/bin/python"
    python.write_text(f'#!/bin/sh\nexec "{sys.executable}" "$@"\n')
    python.chmod(0o755)
    return work


#: The release's wheels the deploy's own modules import in this notebook: the client and the agent's skills.
WHEELS = ("cql_databricks", "cql_databricks_agent_skills")


def prepare_imports(work: Path, release_version: str) -> None:
    """Make the deploy's modules importable here: its scripts and shipped sources on the path, and the release's client
    and skills wheels installed, without their dependencies (this wheel's own). A client of another version already
    imported in this Python stops the install: restart Python first."""
    wheels = []
    for name in WHEELS:
        found = sorted((work / "build/release/wheels").glob(f"{name}-*-py3-none-any.whl"))
        if len(found) != 1:
            raise PayloadError(f"the release must hold one {name} wheel, not {[p.name for p in found]}")
        wheels.append(found[0])
    def held(distribution: str) -> str | None:
        try:
            return importlib.metadata.version(distribution)
        except importlib.metadata.PackageNotFoundError:
            return None

    if held("cql-databricks") != release_version or held("cql-databricks-agent-skills") is None:
        if "cql_databricks" in sys.modules:
            raise PayloadError(f"this Python already imported the client {held('cql-databricks')}; run "
                               f"dbutils.library.restartPython(), "
                               f"then the install again")
        subprocess.run([sys.executable, "-m", "pip", "install", "--quiet", "--no-deps", "--force-reinstall",
                        *map(str, wheels)], check=True)
    for path in (work / "scripts/deploy/shipped_sources/src", work / "common/src", work / "scripts/release",
                 work / "scripts/deploy"):
        if str(path) not in sys.path:
            sys.path.insert(0, str(path))
    importlib.invalidate_caches()


def load_script(work: Path, relative: str, name: str):
    """A deploy script whose file name is not a module name (``provision-examples.py``), loaded as ``name``."""
    import importlib.util
    spec = importlib.util.spec_from_file_location(name, work / relative)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module
