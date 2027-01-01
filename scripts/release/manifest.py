"""DEPLOY-RELEASE-ARTIFACTS — the release layout's manifest: write it after a build, and check it before a deploy.

A release is one folder, ``build/release/``, that the deploy reads and nothing else:

- ``wheels/``: one wheel per package an App runs (``WHEELS``), each at the release's version (``SVC-PACKAGING``). The
  compiler App's wheel carries every jar it runs on, and the Explorer's carries its web SPA;
- ``manifest.json``: the format, the version, where it was built from, the compiler version the App reports, and every
  file's sha256.

The Java runtime is not in the release: the compiler App installs it from pip (``SVC-PACKAGING``).

Stdlib only, so plain python3 runs it.

    python3 scripts/release/manifest.py write <root> --version <v> --source <s> --compiler-version <c>
    python3 scripts/release/manifest.py verify <root> [--version <v>]
    python3 scripts/release/manifest.py get <root> <field>
"""
from __future__ import annotations

import argparse
import hashlib
import json
import sys
from pathlib import Path

#: 2: the Apps run from wheels alone, and the release carries every jar.
FORMAT = 2
MANIFEST = "manifest.json"
ROOT = Path(__file__).resolve().parents[2]
#: The layout's top-level folders, each of which a release must hold.
FOLDERS = ("wheels",)
#: The wheels a release holds, by their file-name form: every package an App runs (SVC-PACKAGING).
WHEELS = ("cql_databricks", "cql_databricks_common", "cql_databricks_explorer", "cql_databricks_agent_service",
          "cql_databricks_agent_skills", "cql_databricks_agent_server", "cql_databricks_compiler_app")


class ReleaseError(Exception):
    """A release folder that the deploy must not use; the message says why."""


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def _files(root: Path) -> dict[str, str]:
    return {p.relative_to(root).as_posix(): sha256(p) for p in sorted(root.rglob("*"))
            if p.is_file() and p.name != MANIFEST}


def write(root: Path, *, version: str, source: str, compiler_version: str) -> dict:
    """Write ``manifest.json`` over everything under ``root``."""
    missing = [f for f in FOLDERS if not (root / f).is_dir()]
    if missing:
        raise ReleaseError(f"{root} has no {', '.join(missing)}; the build did not finish")
    body = {"format": FORMAT, "version": version, "source": source, "compiler_version": compiler_version,
            "files": _files(root)}
    (root / MANIFEST).write_text(json.dumps(body, indent=2, sort_keys=True) + "\n")
    return body


def read(root: Path) -> dict:
    path = root / MANIFEST
    if not path.is_file():
        raise ReleaseError(f"{path} is missing: build the release (scripts/release/build.sh) or fetch it")
    body = json.loads(path.read_text())
    if body.get("format") != FORMAT:
        raise ReleaseError(f"{path} is format {body.get('format')!r}; this checkout reads format {FORMAT}")
    return body


def verify(root: Path, *, version: str | None = None) -> dict:
    """DEPLOY-RELEASE-ARTIFACTS — the manifest, when every file is present, unchanged and listed, and the version is
    ``version`` when one is given. Raises :class:`ReleaseError` naming the first problems otherwise."""
    body = read(root)
    if version is not None and body["version"] != version:
        raise ReleaseError(f"the release in {root} is version {body['version']}, and this checkout is {version}: "
                           "a release only deploys with the scripts it was built from")
    held, listed = _files(root), body.get("files") or {}
    problems = [f"missing {p}" for p in sorted(set(listed) - set(held))]
    problems += [f"changed {p}" for p in sorted(set(listed) & set(held)) if listed[p] != held[p]]
    problems += [f"not in the manifest: {p}" for p in sorted(set(held) - set(listed))]
    if problems:
        raise ReleaseError(f"the release in {root} does not match its manifest: " + "; ".join(problems[:10]))
    return body


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    sub = parser.add_subparsers(dest="command", required=True)
    w = sub.add_parser("write")
    w.add_argument("root", type=Path)
    w.add_argument("--version", required=True)
    w.add_argument("--source", required=True)
    w.add_argument("--compiler-version", required=True)
    v = sub.add_parser("verify")
    v.add_argument("root", type=Path)
    v.add_argument("--version")
    g = sub.add_parser("get")
    g.add_argument("root", type=Path)
    g.add_argument("field", choices=("version", "source", "compiler_version"))
    args = parser.parse_args(argv)
    try:
        if args.command == "write":
            body = write(args.root, version=args.version, source=args.source,
                         compiler_version=args.compiler_version)
            print(f"==> release {body['version']}: {len(body['files'])} files (DEPLOY-RELEASE-ARTIFACTS)")
        elif args.command == "verify":
            body = verify(args.root, version=args.version)
            print(f"==> release {body['version']} from {body['source']}: every file matches its manifest")
        else:
            print(read(args.root)[args.field])
    except ReleaseError as e:
        print(f"!!! {e}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
