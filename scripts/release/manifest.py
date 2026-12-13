"""DEPLOY-RELEASE-ARTIFACTS — the release layout's manifest: write it after a build, and check it before a deploy.

A release is one folder, ``build/release/``, that the deploy reads and nothing else:

- ``compiler-app/``: the compiler App's installed tree, without the three oversized public jars;
- ``runtime/``: the runtime UDF jar and the runtime UC jar;
- ``wheels/``: the client wheel and the agent's wheels;
- ``ui-dist/``: the UI App's built shell SPA, with every UI it lists;
- ``manifest.json``: the format, the version, where it was built from, the compiler version the App reports, every
  file's sha256, and each public Maven jar the deploy fetches itself, with its coordinates and sha256.

Third-party binaries are never in the release: the three Maven jars are pinned here by sha256 and fetched at deploy
time (``scripts/deploy/maven_jars.py``), and the JRE comes from pip (``SVC-PACKAGING``).

Stdlib only, so plain python3 runs it.

    python3 scripts/release/manifest.py write <root> --version <v> --source <s> --compiler-version <c> \\
        --maven-dir <installDist lib>
    python3 scripts/release/manifest.py verify <root> [--version <v>]
    python3 scripts/release/manifest.py get <root> <field>
"""
from __future__ import annotations

import argparse
import hashlib
import importlib.util
import json
import sys
from pathlib import Path

FORMAT = 1
MANIFEST = "manifest.json"
ROOT = Path(__file__).resolve().parents[2]
#: The layout's top-level folders, each of which a release must hold.
FOLDERS = ("compiler-app", "runtime", "wheels", "ui-dist")


class ReleaseError(Exception):
    """A release folder that the deploy must not use; the message says why."""


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def maven_jars() -> list[tuple[str, str, str]]:
    """The public Maven jars the compiler App reads from the runtime Volume, from their one definition in
    ``bootstrap.py`` (``SVC-PACKAGING``): ``(group path, artifact, version)``."""
    spec = importlib.util.spec_from_file_location("bootstrap", ROOT / "compiler/server/deploy/bootstrap.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return list(module.MAVEN_JARS)


def _files(root: Path) -> dict[str, str]:
    return {p.relative_to(root).as_posix(): sha256(p) for p in sorted(root.rglob("*"))
            if p.is_file() and p.name != MANIFEST}


def write(root: Path, *, version: str, source: str, compiler_version: str, maven_dir: Path) -> dict:
    """Write ``manifest.json`` over everything under ``root``. The Maven jars' sha256 come from the build's own
    resolved copies, which Gradle's dependency verification checked."""
    missing = [f for f in FOLDERS if not (root / f).is_dir()]
    if missing:
        raise ReleaseError(f"{root} has no {', '.join(missing)}; the build did not finish")
    external = []
    for group_path, artifact, jar_version in maven_jars():
        jar = maven_dir / f"{artifact}-{jar_version}.jar"
        if not jar.is_file():
            raise ReleaseError(f"{jar} is missing: bootstrap.py MAVEN_JARS and the Gradle dependencies disagree")
        external.append({"path": f"maven/{jar.name}", "group_path": group_path, "artifact": artifact,
                         "version": jar_version, "sha256": sha256(jar)})
    body = {"format": FORMAT, "version": version, "source": source, "compiler_version": compiler_version,
            "files": _files(root), "maven": external}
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
    w.add_argument("--maven-dir", type=Path, required=True)
    v = sub.add_parser("verify")
    v.add_argument("root", type=Path)
    v.add_argument("--version")
    g = sub.add_parser("get")
    g.add_argument("root", type=Path)
    g.add_argument("field", choices=("version", "source", "compiler_version", "maven"))
    args = parser.parse_args(argv)
    try:
        if args.command == "write":
            body = write(args.root, version=args.version, source=args.source,
                         compiler_version=args.compiler_version, maven_dir=args.maven_dir)
            print(f"==> release {body['version']}: {len(body['files'])} files (DEPLOY-RELEASE-ARTIFACTS)")
        elif args.command == "verify":
            body = verify(args.root, version=args.version)
            print(f"==> release {body['version']} from {body['source']}: every file matches its manifest")
        else:
            value = read(args.root)[args.field]
            print(json.dumps(value) if isinstance(value, list) else value)
    except ReleaseError as e:
        print(f"!!! {e}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
