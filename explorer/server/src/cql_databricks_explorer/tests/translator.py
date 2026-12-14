"""SPEC-NARRATIVE-NOTATION / SPEC-NARRATIVE-CHECK: the REAL translator, for tests that need its ELM.

The notation lives or dies by what cqframework's `cql-to-elm` keeps of a tag, so these tests compile with the
compiler's own `CqlToElmCli`, from the installed Compiler Service (`./gradlew :compiler:server:installDist`).
No workspace and no network: one local JVM run per folder, about three seconds.

Without the installed service the tests that need it are SKIPPED, with the command that installs it as the
reason, which `pytest -rs` prints.
"""
from __future__ import annotations

import json
import shutil
import subprocess
import tempfile
from pathlib import Path
from typing import Any

import pytest


def repo_root() -> Path:
    """Anchored on a marker, not a parent count."""
    for candidate in Path(__file__).resolve().parents:
        if (candidate / "settings.gradle").is_file():
            return candidate
    raise RuntimeError("repository root not found")


LIB = repo_root() / "compiler" / "server" / "build" / "install" / "compiler-app" / "lib"
EXAMPLES = repo_root() / "examples" / "measures"

requires_translator = pytest.mark.skipif(
    not LIB.is_dir() or shutil.which("java") is None,
    reason="needs the installed Compiler Service and java: ./gradlew :compiler:server:installDist")


def translate_folder(folder: Path) -> dict[str, dict[str, Any]]:
    """Every `.cql` in `folder` as ELM JSON, by library name. Fails if any library does not translate."""
    with tempfile.TemporaryDirectory() as out:
        run = subprocess.run(
            ["java", "-cp", f"{LIB}/*", "com.databricks.cql.translate.CqlToElmCli", str(folder), out],
            capture_output=True, text=True, timeout=300)
        elms = {p.stem: json.loads(p.read_text(encoding="utf-8")) for p in Path(out).glob("*.json")}
    wanted = {p.stem for p in folder.glob("*.cql")}
    missing = wanted - set(elms)
    assert not missing, f"did not translate: {sorted(missing)}\n{run.stderr[-4000:]}"
    return {(e.get("library") or {}).get("identifier", {}).get("id", stem): e for stem, e in elms.items()}


def translate_sources(sources: dict[str, str], *, with_fhir_helpers: bool = True) -> dict[str, dict[str, Any]]:
    """Translate CQL given as text, `{file stem: cql}`, beside the example FHIRHelpers when asked."""
    with tempfile.TemporaryDirectory() as folder:
        root = Path(folder)
        for stem, cql in sources.items():
            (root / f"{stem}.cql").write_text(cql, encoding="utf-8")
        if with_fhir_helpers:
            shutil.copy(EXAMPLES / "FHIRHelpers.cql", root / "FHIRHelpers.cql")
        return translate_folder(root)
