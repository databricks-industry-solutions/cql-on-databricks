"""DEPLOY-RELEASE-ARTIFACTS — fetch a published release into ``build/release/``, and check every byte of it.

A release on GitHub is one archive, ``cql-on-databricks-<version>.tar.gz``, holding the release folder as
``release/``, and ``SHA256SUMS`` beside it. This downloads both, checks the archive against ``SHA256SUMS``, unpacks it,
and checks every file against the manifest and the version against the tag (``manifest.verify``). Any mismatch stops
it, and the folder is left as it was.

The download honors ``HTTPS_PROXY``. ``CQL_DATABRICKS_RELEASE_URL`` points it at a mirror that keeps GitHub's layout,
``<base>/<tag>/<file>``. Stdlib only.

    python3 scripts/release/fetch.py v0.4.0 [--dest build/release]
"""
from __future__ import annotations

import argparse
import os
import shutil
import sys
import tarfile
import tempfile
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from manifest import ROOT, ReleaseError, sha256, verify  # noqa: E402

#: The public repository's release downloads; CQL_DATABRICKS_RELEASE_URL replaces it.
RELEASES = "https://github.com/databricks-industry-solutions/cql-on-databricks/releases/download"


def archive_name(version: str) -> str:
    return f"cql-on-databricks-{version}.tar.gz"


def version_of(tag: str) -> str:
    if not tag.startswith("v") or len(tag) < 2:
        raise ReleaseError(f"a release tag is v<version>, such as v0.4.0; got {tag!r}")
    return tag[1:]


def expected_sum(sums: str, name: str) -> str:
    for line in sums.splitlines():
        parts = line.split()
        if len(parts) == 2 and parts[1].lstrip("*") == name:
            return parts[0]
    raise ReleaseError(f"SHA256SUMS lists no {name}")


def fetch(tag: str, dest: Path, *, base: str | None = None) -> dict:
    """Download, check and unpack the release ``tag`` into ``dest``. Returns its manifest."""
    version = version_of(tag)
    base = (base or os.environ.get("CQL_DATABRICKS_RELEASE_URL") or RELEASES).rstrip("/")
    name = archive_name(version)
    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)
        for file in (name, "SHA256SUMS"):
            url = f"{base}/{tag}/{file}"
            try:
                urllib.request.urlretrieve(url, work / file)
            except Exception as e:  # noqa: BLE001 — any failed download stops the deploy, naming the URL
                raise ReleaseError(f"could not download {url}: {e}. Behind a proxy, set HTTPS_PROXY; to use a "
                                   "mirror, set CQL_DATABRICKS_RELEASE_URL") from e
        want, got = expected_sum((work / "SHA256SUMS").read_text(), name), sha256(work / name)
        if want != got:
            raise ReleaseError(f"{name} has sha256 {got}, and SHA256SUMS says {want}: the download is not the release")
        unpacked = work / "unpacked"
        with tarfile.open(work / name) as archive:
            archive.extractall(unpacked, filter="data")
        body = verify(unpacked / "release", version=version)
        if dest.exists():
            shutil.rmtree(dest)
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.move(str(unpacked / "release"), dest)
    return body


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("tag")
    parser.add_argument("--dest", type=Path, default=ROOT / "build" / "release")
    args = parser.parse_args(argv)
    try:
        body = fetch(args.tag, args.dest)
    except ReleaseError as e:
        print(f"!!! {e}", file=sys.stderr)
        return 1
    print(f"==> fetched release {body['version']} into {args.dest}; every file matches its manifest")
    return 0


if __name__ == "__main__":
    sys.exit(main())
