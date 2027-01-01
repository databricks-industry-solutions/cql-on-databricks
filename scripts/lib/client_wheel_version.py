"""SVC-WHEEL-VERSION — the version a build of a checkout that is not a release tag stamps on every wheel it builds.

`<pyproject version>+src<content hash>`: the release number from compiler/client/pyproject.toml, plus a PEP 440
local label hashed from every source that goes into an App's wheels, the compiler App's jars and the Explorer's web
SPA included. A Databricks App keeps its venv across deployments, and pip skips a wheel whose version is already
installed, so a wheel whose contents changed under the same version is never installed. The hash makes "contents
changed" and "version changed" the same thing, for committed and uncommitted changes alike, with no manual bump.

Stdlib only, so plain python3 runs it without a venv. Usage: python3 client_wheel_version.py <repository root>
"""
from __future__ import annotations

import hashlib
import re
import sys
from pathlib import Path

#: The folders an App's wheels are built from: the Python packages, the compiler's JVM sources and the web SPA's.
SOURCES = ("compiler", "common", "explorer", "agent", "gradle")
#: The build files at the root of the repository that the JVM and web builds read.
ROOT_FILES = ("build.gradle", "settings.gradle", "gradle.properties", "package.json", "package-lock.json")
#: Build, dependency and cache output. None of it is a source.
_SKIP_DIRS = {"__pycache__", "build", "dist", ".pytest_cache", "node_modules", ".gradle"}


def _release(root: Path) -> str:
    pyproject = root / "compiler/client/pyproject.toml"
    match = re.search(r'^version\s*=\s*"([^"]+)"', pyproject.read_text(), re.MULTILINE)
    if not match:
        raise SystemExit(f"!!! no version in {pyproject} (SVC-WHEEL-VERSION)")
    return match.group(1)


def _content_files(root: Path) -> list[Path]:
    files = [root / name for name in ROOT_FILES if (root / name).is_file()]
    for source in SOURCES:
        for path in sorted((root / source).rglob("*")):
            rel = path.relative_to(root).parts
            if not path.is_file() or path.suffix == ".pyc":
                continue
            if any(part in _SKIP_DIRS or part.endswith(".egg-info") for part in rel):
                continue
            files.append(path)
    return files


def content_hash(root: Path) -> str:
    """12 hex digits over each source's relative path and bytes, in a fixed order."""
    digest = hashlib.sha256()
    for path in _content_files(root):
        digest.update(path.relative_to(root).as_posix().encode() + b"\0")
        digest.update(path.read_bytes() + b"\0")
    return digest.hexdigest()[:12]


def wheel_version(root: Path) -> str:
    # `src` keeps the label alphanumeric: PEP 440 strips leading zeros from an all-digit label, and the
    # normalized wheel filename would then differ from the version requirements.txt names.
    return f"{_release(root)}+src{content_hash(root)}"


if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit("usage: client_wheel_version.py <repository root>")
    print(wheel_version(Path(sys.argv[1])))
