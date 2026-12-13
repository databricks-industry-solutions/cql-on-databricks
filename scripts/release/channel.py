"""DEPLOY-RELEASE-ARTIFACTS — say where a release tag publishes: ``release`` or ``prerelease``.

A tag ``v<version>`` whose version is a PEP 440 pre-release or development release (``v0.4.0rc1``, ``v0.4.0.dev1``)
publishes a GitHub pre-release, which ``releases/latest/`` skips. Any other PEP 440 version publishes a GitHub
Release, whose installer ``releases/latest/download/cql-databricks-installer.tar.gz`` then names
(DEPLOY-WORKSPACE-INSTALLER). A tag whose version is not PEP 440 is refused, because no Python package can carry it.
The release workflow, ``.github/workflows/release.yml``, runs this with the repository venv's Python.

    .venv/bin/python scripts/release/channel.py v0.4.0rc1   # prints: prerelease
"""
from __future__ import annotations

import sys
from pathlib import Path

from packaging.version import InvalidVersion, Version

sys.path.insert(0, str(Path(__file__).resolve().parent))
from fetch import version_of  # noqa: E402
from manifest import ReleaseError  # noqa: E402


def channel(tag: str) -> str:
    version = version_of(tag)
    try:
        parsed = Version(version)
    except InvalidVersion:
        raise ReleaseError(f"a release tag's version must be a PEP 440 version, such as 0.4.0 or 0.4.0rc1; got {version!r}")
    if str(parsed) != version:
        raise ReleaseError(f"write the tag's version in its normal PEP 440 form, {str(parsed)!r}; got {version!r}")
    return "prerelease" if parsed.is_prerelease else "release"


def main(argv: list[str] | None = None) -> int:
    args = sys.argv[1:] if argv is None else argv
    if len(args) != 1:
        print("usage: channel.py v<version>", file=sys.stderr)
        return 2
    try:
        print(channel(args[0]))
    except ReleaseError as e:
        print(f"!!! {e}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
