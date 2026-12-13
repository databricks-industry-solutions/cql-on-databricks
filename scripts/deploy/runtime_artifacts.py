"""SVC-PACKAGING, SVC-RUNTIME-UDF, DEPLOY-RELEASE-ARTIFACTS — fill the runtime Volume from the release: the compiler
App's three oversized public jars in ``maven/``, the runtime function jars in ``udf/``, and the release's wheels in
``wheels/``, with every wheel no longer in the release removed (the notebooks install by glob, so one build per
package).

Everything comes from the checked release; the three Maven jars are fetched and pinned by ``maven_jars.py``. Nothing is
built. The laptop deploy (``deploy-runtime-artifacts.sh``) and the workspace installer (`DEPLOY-WORKSPACE-INSTALLER`)
run this one step, after the Volume exists and before the Apps start.

    DATABRICKS_CONFIG_PROFILE=<profile> python scripts/deploy/runtime_artifacts.py --release build/release \\
        --volume /Volumes/<c>/<s>/<v> --cache compiler/server/build/runtime-artifacts --version <client version>
"""
from __future__ import annotations

import argparse
import io
import sys
from pathlib import Path

_HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(_HERE.parent / "release"))
sys.path.insert(0, str(_HERE))
from manifest import ReleaseError, read, verify  # noqa: E402


def _upload(workspace, local: Path, remote: str, log) -> None:
    # A seekable buffer, so the SDK retries a rate-limited request (429) instead of failing the deploy.
    workspace.files.upload(remote, io.BytesIO(local.read_bytes()), overwrite=True)
    log(f"    uploaded {remote.split('/', 5)[-1]}")


def _jar(release: Path, kind: str) -> Path:
    found = sorted((release / "runtime").glob(f"cql-databricks-runtime-{kind}-*.jar"))
    if len(found) != 1:
        raise ReleaseError(f"the release must hold one runtime {kind} jar, not {[p.name for p in found]}")
    return found[0]


def populate(workspace, *, release: Path, volume: str, cache: Path, version: str, log=print) -> None:
    """Every upload, in order. A failure stops it: an App started without its jars fails at boot."""
    import maven_jars

    verify(release)
    if not (release / "wheels" / f"cql_databricks-{version}-py3-none-any.whl").is_file():
        raise ReleaseError(f"the release holds no cql_databricks-{version} wheel; the version and the release disagree "
                           f"(SVC-WHEEL-VERSION)")
    log("==> [a] the compiler App's three oversized public jars -> volume maven/ (SVC-PACKAGING)")
    jars, _ = maven_jars.fetch(read(release)["maven"], cache / "maven", maven_jars.repository(workspace))
    workspace.files.create_directory(f"{volume}/maven")
    for jar in jars:
        _upload(workspace, jar, f"{volume}/maven/{jar.name}", log)
    log("==> [b] the runtime jars -> volume udf/ (the java_dependencies of the cql_* UC functions, SVC-RUNTIME-UDF)")
    workspace.files.create_directory(f"{volume}/udf")
    for kind in ("udf", "uc"):
        jar = _jar(release, kind)
        _upload(workspace, jar, f"{volume}/udf/{jar.name}", log)
    log("==> [c] the release's wheels -> volume wheels/ (SVC-PACKAGING, SVC-EXAMPLE-NOTEBOOKS)")
    workspace.files.create_directory(f"{volume}/wheels")
    wheels = sorted((release / "wheels").glob("*.whl"))
    names = {w.name for w in wheels}
    for entry in workspace.files.list_directory_contents(f"{volume}/wheels"):
        if entry.name and entry.name.endswith(".whl") and entry.name not in names:
            log(f"    removing wheels/{entry.name}")
            workspace.files.delete(f"{volume}/wheels/{entry.name}")
    for wheel in wheels:
        _upload(workspace, wheel, f"{volume}/wheels/{wheel.name}", log)
    log(f"==> done. Volume populated from release {version}.")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--release", type=Path, required=True)
    parser.add_argument("--volume", required=True)
    parser.add_argument("--cache", type=Path, required=True)
    parser.add_argument("--version", required=True)
    args = parser.parse_args(argv)
    from databricks.sdk import WorkspaceClient
    try:
        populate(WorkspaceClient(), release=args.release, volume=args.volume, cache=args.cache, version=args.version)
    except ReleaseError as error:
        print(f"!!! {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
