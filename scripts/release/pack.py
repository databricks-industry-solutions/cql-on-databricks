"""DEPLOY-RELEASE-ARTIFACTS — pack a built release into the files its GitHub Release carries.

Writes into ``dist``: the release folder as one archive, ``cql-on-databricks-<version>.tar.gz``, holding it as
``release/``; the installer, ``cql-databricks-installer.tar.gz`` (DEPLOY-WORKSPACE-INSTALLER); and ``SHA256SUMS`` over
both, in the format ``fetch.py`` reads. Python's tarfile writes the archive on every platform, so no macOS metadata
(``._`` files) gets in, which a deploy's manifest check would refuse. ``scripts/release/publish.sh`` runs this.
Stdlib only.

    python3 scripts/release/pack.py build/release build/installer/cql-databricks-installer.tar.gz build/dist 0.4.0
"""
from __future__ import annotations

import shutil
import sys
import tarfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from fetch import archive_name  # noqa: E402
from manifest import ReleaseError, sha256, verify  # noqa: E402

INSTALLER = "cql-databricks-installer.tar.gz"


def pack(release: Path, installer: Path, dist: Path, version: str) -> list[Path]:
    verify(release, version=version)
    if not installer.is_file():
        raise ReleaseError(f"no installer at {installer}: installer/build.sh makes it")
    if dist.exists():
        shutil.rmtree(dist)
    dist.mkdir(parents=True)
    archive = dist / archive_name(version)
    with tarfile.open(archive, "w:gz") as tar:
        tar.add(release, arcname="release")
    copied = dist / INSTALLER
    shutil.copyfile(installer, copied)
    sums = dist / "SHA256SUMS"
    sums.write_text("".join(f"{sha256(p)}  {p.name}\n" for p in (archive, copied)))
    return [archive, copied, sums]


def main(argv: list[str] | None = None) -> int:
    args = sys.argv[1:] if argv is None else argv
    if len(args) != 4:
        print("usage: pack.py <release dir> <installer archive> <dist dir> <version>", file=sys.stderr)
        return 2
    try:
        files = pack(Path(args[0]), Path(args[1]), Path(args[2]), args[3])
    except ReleaseError as e:
        print(f"!!! {e}", file=sys.stderr)
        return 1
    for f in files:
        print(f"==> {f}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
