"""SVC-DEPLOY-BUNDLE, SVC-PACKAGING — every App's staged payload path agrees across the bundle and the deploy.

An App's `source_code_path` in `databricks.yml` is a gitignored folder that a staging script fills. Four places name
it: the App's `source_code_path`, the bundle's `sync.include` (without which the payload never uploads), the
placeholder `deploy.sh` makes so `bundle validate` runs before staging, and the staging script that writes it. A path
that moves in one and not the others validates locally and then fails the deploy, so this pins all four.
"""
from __future__ import annotations

import re
from pathlib import Path

import yaml

_ROOT = Path(__file__).resolve().parents[3]


def _staged_paths(script: str) -> set[str]:
    """The paths under the repository that a staging script assigns: `name="$here/..."`, and `name="$base/..."` where
    `base` is one of those."""
    text = (_ROOT / "scripts" / "deploy" / script).read_text()
    paths = {}
    for name, base, rest in re.findall(r'^(\w+)="\$(\w+)/([^"]+)"', text, flags=re.M):
        if base == "here":
            paths[name] = rest
        elif base in paths:
            paths[name] = f"{paths[base]}/{rest}"
    return set(paths.values())


def _payloads() -> dict[str, str]:
    bundle = yaml.safe_load((_ROOT / "databricks.yml").read_text())
    return {key: app["source_code_path"].removeprefix("./") for key, app in bundle["resources"]["apps"].items()}


def test_every_app_payload_is_uploaded_prepared_and_staged():
    bundle = yaml.safe_load((_ROOT / "databricks.yml").read_text())
    included = set(bundle["sync"]["include"])
    deploy = (_ROOT / "scripts" / "deploy" / "deploy.sh").read_text()
    staged = _staged_paths("stage-app.sh") | _staged_paths("stage-compiler.sh")
    for key, path in _payloads().items():
        assert f"{path}/**" in included, f"{key}: {path} is not in sync.include"
        assert f'"$here/{path}"' in deploy, f"{key}: deploy.sh makes no placeholder for {path}"
        assert path in staged, f"{key}: no staging script writes {path}"


def test_the_explorer_app_payload_is_the_explorers_server():
    """APP-EXPLORER-HOST — the Explorer App, `cql_databricks_explorer`, deploys from the Explorer's server."""
    assert _payloads()["cql_databricks_explorer"] == "explorer/server/build/app"
